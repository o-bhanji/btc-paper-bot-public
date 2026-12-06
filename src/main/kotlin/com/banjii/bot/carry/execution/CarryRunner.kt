package com.banjii.bot.carry.execution

import com.banjii.bot.carry.CarryAction
import com.banjii.bot.carry.CarryDecision
import com.banjii.bot.carry.CarryIntent
import com.banjii.bot.carry.CarryPhase
import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.carry.persistence.CarryPositionRecord
import com.banjii.bot.carry.persistence.CarryPositionRepository
import com.banjii.bot.logging.BotLogger
import java.time.Duration
import java.time.Instant

/** What one invocation did, returned so the Lambda's result string is a summary rather than a guess. */
data class CarryRunSummary(
    val coins: Int,
    val opened: List<String>,
    val closed: List<String>,
    val held: List<String>,
    val unmanaged: List<String>,
    /**
     * Legs the venue refused or never answered, as `ASSET ACTION`.
     *
     * Reported because a failed leg and a successful one otherwise leave identical book state — that is
     * the whole point of re-deriving phase from the venue — so a transfer failing every hour for three
     * days would read as a healthy `held=3` and show up nowhere but an ERROR line.
     */
    val failedLegs: List<String> = emptyList(),
) {
    fun describe(): String =
        "coins=$coins opened=${opened.size} closed=${closed.size} " +
            "held=${held.size} unmanaged=${unmanaged.size} failed=${failedLegs.size}" +
            failedLegs.takeIf { it.isNotEmpty() }?.joinToString(prefix = " [", postfix = "]").orEmpty()

    companion object {
        val EMPTY = CarryRunSummary(0, emptyList(), emptyList(), emptyList(), emptyList())
    }
}

/**
 * Everything the runner reads about the world, as functions rather than clients.
 *
 * Grouped because they are one concern — the outside — and because the partial and contradictory venue
 * states worth testing are exactly the ones a real venue will not reproduce on demand.
 */
class CarryVenueFeeds(
    /** Trailing-72h funding, annualised, for every coin the strategy may hold. Empty means stand down. */
    val fundingLevels: () -> Map<String, Double>,
    val venueHoldings: (Collection<String>) -> Map<String, CarryVenueHolding>,
    /**
     * Units below which a residue counts as flat, per coin.
     *
     * A seam rather than a value because [CarryConfig.dustUsd] is cash and the phase test is in units.
     * [CarryDustThreshold] does the conversion when a price source exists; the default treats every
     * residue as a live holding, which is the safe direction while nothing is being sold.
     */
    val dustUnits: (String) -> Double = { 0.0 },
)

/**
 * One invocation of the funding-carry strategy: read funding, read the venue, decide, act.
 *
 * Step 5 of `plans/funding-carry-automation-v1.md` — **the deployment that runs for weeks** — with the
 * live path of `plans/carry-live-execution-v1.md` layered on. With no [executor] it places no orders and
 * [CarryConfig.live] is refused rather than honoured, which is still the default.
 *
 * **Paper and live keep different books, deliberately.**
 *
 * A dry run fast-forwards and says so: with no orders sent there is nothing for a transfer to be pending
 * on, so a paper entry completes all four steps within the invocation and stores intent `HOLDING`
 * directly. The intermediate phases are not skipped in the logic — they cannot arise, because the only
 * thing that produces one is a real fill. Every simulated step is named in the log so the record does not
 * read as though four venue calls succeeded.
 *
 * A live position is read from the venue every cycle and its stored intent records only which direction
 * it is travelling. Intent is promoted to `HOLDING` when the venue reports `HEDGED`, and the row is
 * deleted when it reports `FLAT` — never on attempt. That is what makes a crashed or half-filled sequence
 * recoverable: the next invocation resumes from what happened rather than from what this process believed.
 *
 * The venue is read every invocation and reconciled against the book either way. During the dry run that
 * is the whole point of reading it: the account should be flat, and anything else is either a leftover or
 * evidence that the reader is wrong — both worth knowing before real money moves.
 */
class CarryRunner(
    private val config: CarryConfig,
    private val repository: CarryPositionRepository,
    private val feeds: CarryVenueFeeds,
    private val clock: () -> Instant = Instant::now,
    /**
     * Performs the legs when [CarryConfig.live] is set. Null keeps the dry run, which is the default and
     * the only shape this class had until step 7.
     *
     * Live and paper differ in more than whether an order is sent. A paper position has no venue
     * footprint, so its phase is inferred from stored intent; a live one is read from the venue every
     * cycle and the stored intent only records which direction it is travelling.
     */
    private val executor: CarryExecutor? = null,
) {
    fun run(): CarryRunSummary {
        BotLogger.info("$PREFIX config ${config.describe()}")
        if (config.live && executor == null) {
            // Fail closed. The flag is set but nothing was wired to honour it, and quietly dry-running
            // would misreport the account as trading.
            BotLogger.error("$PREFIX ${CarryConfig.LIVE}=true but no executor was supplied; refusing to run")
            return CarryRunSummary.EMPTY
        }

        val levels =
            runCatching(feeds.fundingLevels).getOrElse { failure ->
                BotLogger.error("$PREFIX funding read failed (${failure.message}); standing down this cycle")
                return CarryRunSummary.EMPTY
            }
        if (levels.isEmpty()) {
            BotLogger.error("$PREFIX no funding levels; venue catalogue unreadable, standing down this cycle")
            return CarryRunSummary.EMPTY
        }
        val stored = repository.loadAll()
        val holdings =
            runCatching { feeds.venueHoldings(levels.keys) }.getOrElse { failure ->
                BotLogger.error("$PREFIX venue read failed (${failure.message}); standing down this cycle")
                return CarryRunSummary.EMPTY
            }
        reconcile(holdings, stored)

        // Collected rather than held as instance state: a runner is built per invocation, but a failure
        // list that outlived one would be indistinguishable from a live one that never cleared.
        val failures = mutableListOf<String>()
        val existing = existingPositions(stored, levels, holdings, failures)
        // A slot released this cycle is available this cycle, not next. Counting from the snapshot
        // instead would leave the book one position short of the cap for an hour after every exit.
        // An exit is not the only way a slot comes free: a row dropped for tracking nothing releases
        // one too, and the row is already gone by the time the entries below are considered.
        val openCount = stored.size - existing.count { it.action.isClosing || it.releasesSlot() }
        val unmanaged = unmanaged(holdings, stored)
        val decisions =
            existing + newEntries(stored.keys + unmanaged, levels, openCount, holdings, failures)
        decisions.forEach { BotLogger.info("$DRY_RUN ${it.describe()}") }

        val summary =
            CarryRunSummary(
                coins = levels.size,
                opened = decisions.filter { it.action.isOpening }.map { it.asset },
                closed = decisions.filter { it.action.isClosing }.map { it.asset },
                held =
                    decisions.filter { it.intent == CarryIntent.HOLDING && it.action == CarryAction.NONE }
                        .map { it.asset },
                unmanaged = unmanaged,
                failedLegs = failures,
            )
        BotLogger.info("$PREFIX ${summary.describe()}")
        return summary
    }

    /**
     * Coins already on the book, evaluated before any entry so a position that exits this cycle frees
     * its slot for a better payer immediately rather than an hour later.
     */
    private fun existingPositions(
        stored: Map<String, CarryPositionRecord>,
        levels: Map<String, Double>,
        holdings: Map<String, CarryVenueHolding>,
        failures: MutableList<String>,
    ): List<CarryDecision> {
        var openCount = stored.size
        return stored.keys.sorted().mapNotNull { asset ->
            val record = stored.getValue(asset)
            val funding = levels[asset]
            if (funding == null) {
                // Unknown is not zero. Unwinding a healthy position because one request failed would
                // turn a transient venue error into a realised cost.
                BotLogger.error("$PREFIX $asset funding unreadable; holding position unchanged")
                return@mapNotNull null
            }
            val phase = phaseOf(asset, record, holdings)
            val decision = decide(asset, phase, record.intent, funding, config, openCount)
            if (decision.action.isClosing) openCount--
            perform(decision, holdings, failures)
            apply(decision, record, funding, phase)
            decision
        }
    }

    /**
     * True when [applyLive] dropped this row: the venue holds nothing and there is nothing left to do.
     *
     * Live only. A paper position has no venue footprint and its row is removed on the closing decision
     * alone, so applying this there would double-count the same released slot.
     */
    private fun CarryDecision.releasesSlot(): Boolean {
        return executor != null && phase == CarryPhase.FLAT && action == CarryAction.NONE
    }

    /**
     * Where the position actually is.
     *
     * Live reads it from the venue, which is the whole reason the sequence survives a crash: the next
     * invocation resumes from what happened rather than from what this process believed. A paper
     * position has no venue footprint, so reading one would report `FLAT` for every coin and the book
     * would reopen the same position every hour — hence the simulated fallback.
     */
    private fun phaseOf(
        asset: String,
        record: CarryPositionRecord,
        holdings: Map<String, CarryVenueHolding>,
    ): CarryPhase =
        if (executor == null) {
            simulatedPhase(record.intent)
        } else {
            holdings[asset]?.phase(feeds.dustUnits(asset)) ?: CarryPhase.FLAT
        }

    /** Sends the leg when live. A no-op in a dry run, which is what makes the two paths share a spine. */
    private fun perform(
        decision: CarryDecision,
        holdings: Map<String, CarryVenueHolding>,
        failures: MutableList<String>,
    ) {
        val runner = executor ?: return
        val holding = holdings[decision.asset] ?: CarryVenueHolding(decision.asset, 0.0, 0.0, 0.0, 0.0)
        val result = runner.execute(decision, holding)
        // Recorded, not acted on. The next cycle re-observes the venue and decides again regardless;
        // this only makes a repeatedly failing leg visible in the summary rather than in ERROR alone.
        if (!result.performed) failures += "${result.asset} ${result.action}"
    }

    /**
     * Coins with no position, richest funding first.
     *
     * The order is the cap's tie-break: when more coins qualify than [CarryConfig.maxPositions] allows,
     * the slots go to the highest payers rather than to whichever sorted first alphabetically.
     *
     * [excluded] holds every coin already on the book **and** every coin the venue is holding without
     * one. Opening over a stray holding would leave the book claiming a position it did not create and
     * cannot describe, which is the one thing the reconciliation is there to make visible.
     */
    private fun newEntries(
        excluded: Set<String>,
        levels: Map<String, Double>,
        startingOpenCount: Int,
        holdings: Map<String, CarryVenueHolding>,
        failures: MutableList<String>,
    ): List<CarryDecision> {
        var openCount = startingOpenCount
        return levels.filterKeys { it !in excluded }
            .entries
            .sortedByDescending { it.value }
            .mapNotNull { (asset, funding) ->
                val decision = decide(asset, CarryPhase.FLAT, null, funding, config, openCount)
                if (decision.action == CarryAction.NONE) return@mapNotNull null
                openCount++
                perform(decision, holdings, failures)
                apply(decision, record = null, funding = funding, phase = CarryPhase.FLAT)
                decision
            }
    }

    /**
     * Records the outcome as if every step succeeded, which in a dry run it did — nothing was attempted.
     *
     * A paper position therefore never rests in a partial phase, so the book holds only `HOLDING` rows.
     * That is what makes [simulatedPhase] total over what this runner can actually store.
     */
    private fun apply(
        decision: CarryDecision,
        record: CarryPositionRecord?,
        funding: Double,
        phase: CarryPhase,
    ) {
        if (executor != null) return applyLive(decision, record, funding, phase)
        when {
            decision.action.isOpening -> {
                BotLogger.info(
                    "$DRY_RUN ${decision.asset} assumed: buy spot, transfer in, short perp — position open",
                )
                repository.save(
                    CarryPositionRecord(
                        asset = decision.asset,
                        intent = CarryIntent.HOLDING,
                        transferredUnits = null,
                        entrySignalAnnualised = record?.entrySignalAnnualised ?: funding,
                        openedAt = record?.openedAt ?: clock(),
                        updatedAt = clock(),
                    ),
                )
            }
            decision.action.isClosing -> {
                val held = record?.openedAt?.let { "${Duration.between(it, clock()).toHours()}h" } ?: "unknown"
                BotLogger.info(
                    "$DRY_RUN ${decision.asset} assumed: close perp, transfer out, sell spot — " +
                        "position closed after $held",
                )
                repository.delete(decision.asset)
            }
            else -> Unit
        }
    }

    /**
     * Records where a **live** position actually is, which is not the same as what was just attempted.
     *
     * The venue decides, not this process. Intent is promoted to `HOLDING` only once the venue reports
     * `HEDGED`, and the row is deleted only once it reports `FLAT` — so a leg that failed, filled
     * partially, or whose response was lost simply leaves the position where it was, and the next cycle
     * re-observes and continues. Writing the end state on attempt is exactly the optimism that makes a
     * crashed sequence unrecoverable.
     */
    private fun applyLive(
        decision: CarryDecision,
        record: CarryPositionRecord?,
        funding: Double,
        phase: CarryPhase,
    ) {
        val intent =
            when {
                // Nothing at the venue and nothing left to do — whether the position unwound cleanly,
                // an entry was abandoned before it ever bought, or a holding vanished underneath us.
                // The row describes no position, and leaving it would hold one of the slots for ever:
                // the cap counts stored rows, not venue holdings. Safe only because a failed venue read
                // now stands the cycle down instead of reporting a phantom FLAT.
                phase == CarryPhase.FLAT && decision.action == CarryAction.NONE -> null
                // Leaving, or still leaving. This is checked **before** the hedged promotion below: a
                // position that is still hedged but has just been told to unwind is closing, not
                // holding, and ordering these the other way silently cancels every exit.
                decision.action.isClosing || decision.intent == CarryIntent.CLOSING -> CarryIntent.CLOSING
                // Arrived. Nothing further to open, so the position starts earning.
                phase == CarryPhase.HEDGED -> CarryIntent.HOLDING
                decision.action.isOpening || decision.action == CarryAction.OPEN_AWAIT_COLLATERAL ->
                    CarryIntent.OPENING
                else -> record?.intent ?: return
            }
        if (intent == null) {
            val why =
                if (decision.intent == CarryIntent.CLOSING) "position closed" else "nothing was ever opened"
            BotLogger.info("$LIVE ${decision.asset} flat at the venue — $why, removing the row")
            repository.delete(decision.asset)
            return
        }
        repository.save(
            CarryPositionRecord(
                asset = decision.asset,
                intent = intent,
                transferredUnits = record?.transferredUnits,
                entrySignalAnnualised = record?.entrySignalAnnualised ?: funding,
                openedAt = record?.openedAt ?: clock(),
                updatedAt = clock(),
            ),
        )
    }

    /**
     * The phase a paper position is in, derived from intent alone.
     *
     * Real phase comes from the venue, but a paper position has no venue footprint — reading one would
     * report `FLAT` for every coin and the book would reopen the same position every hour. `OPENING` and
     * `CLOSING` cannot be stored by this runner and are mapped defensively, to whichever phase makes the
     * engine finish the sequence rather than stall.
     */
    private fun simulatedPhase(intent: CarryIntent): CarryPhase =
        when (intent) {
            CarryIntent.OPENING -> CarryPhase.FLAT
            CarryIntent.HOLDING, CarryIntent.CLOSING -> CarryPhase.HEDGED
        }

    /** Coins the venue is holding that the book has no record of. */
    private fun unmanaged(
        holdings: Map<String, CarryVenueHolding>,
        stored: Map<String, CarryPositionRecord>,
    ): List<String> =
        holdings.values.filter { it.phase(feeds.dustUnits(it.asset)) != CarryPhase.FLAT }
            .map { it.asset }
            .filterNot { it in stored }
            .sorted()

    /**
     * Logs what the venue holds against what the book expects.
     *
     * Nothing acts on this during the dry run — it is the evidence for acceptance criterion 4, "no
     * unexplained state transitions", and the check that the reader parses INTX correctly before that
     * parsing becomes load-bearing.
     */
    private fun reconcile(
        holdings: Map<String, CarryVenueHolding>,
        stored: Map<String, CarryPositionRecord>,
    ) {
        val present = holdings.values.filter { it.phase(feeds.dustUnits(it.asset)) != CarryPhase.FLAT }
        if (present.isEmpty() && stored.isEmpty()) {
            BotLogger.info("$PREFIX venue flat, book empty")
            return
        }
        present.sortedBy { it.asset }.forEach { holding ->
            BotLogger.info(
                "$PREFIX VENUE %s %s book=%s spot=%.6f intx=%.6f short=%.6f".format(
                    holding.asset,
                    holding.phase(feeds.dustUnits(holding.asset)),
                    stored[holding.asset]?.intent?.name ?: UNMANAGED,
                    holding.spotUnits,
                    holding.collateralUnits,
                    holding.shortUnits,
                ),
            )
        }
        // Expected during the dry run — every position is on paper — and a real disagreement once live.
        stored.keys.sorted().filterNot { asset -> present.any { it.asset == asset } }
            .forEach { BotLogger.info("$PREFIX BOOK $it on the book with no venue holding") }
    }

    private companion object {
        const val LIVE = "CARRY_LIVE:"
        const val PREFIX = "CARRY:"
        const val DRY_RUN = "CARRY_DRY_RUN"
        const val UNMANAGED = "UNMANAGED"
    }
}
