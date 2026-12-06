package com.banjii.bot

import com.banjii.bot.carry.CarryIntent
import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.carry.signal.SignalVerdict
import com.banjii.bot.carry.signal.verdict
import com.banjii.bot.exchange.coinbase.CoinbaseExchangePublicClient
import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import com.banjii.bot.research.CarryRuleSimulator
import com.banjii.bot.research.FundingHistory
import com.banjii.bot.research.FundingHistoryFile
import com.banjii.bot.research.SpotHedgeCapital
import java.io.File

/**
 * Does holding for a **fixed** period beat exiting when the funding decays?
 *
 * Pre-registration: `plans/carry-fixed-hold-v1.md`. Read it before the numbers.
 *
 * Every completed trip costs 0.38% round trip, which at a 30% entry threshold is 4.6 days of yield. The
 * deployed rule exits when trailing funding reaches zero and has no notion of that floor, so a position
 * that decays after two days closes having never paid for itself — and pays again on the next entry.
 *
 * Entry is identical in every arm. Only the exit differs, so any difference is attributable to trip
 * count rather than to selection.
 *
 * Usage: ./gradlew runResearchCarryFixedHold
 */
fun main() {
    val inputPath = System.getenv("FUNDING_FILE")?.ifBlank { null } ?: FH_INPUT

    println("=== CARRY FIXED HOLD vs REACTIVE EXIT ===")
    println("Pre-registration: plans/carry-fixed-hold-v1.md")
    println("Entry identical in all arms: trailing-72h >= 30%, ${FH_RULE.maxPositions} slots. Exit differs.")
    println(
        "Round trip: %.3f%% taker (judged), %.3f%% maker (sensitivity), %.3f%% conservative"
            .format(FH_TAKER * FH_PCT, FH_MAKER * FH_PCT, FH_CONS_COST * FH_PCT),
    )
    println()

    val history = FundingHistoryFile.load(File(inputPath))
    val international = CoinbaseInternationalPublicClient()
    val catalogue = runCatching { international.perpetualInstruments() }.getOrElse { emptyList() }
    val weights = runCatching { international.collateralWeights() }.getOrElse { emptyMap() }
    val spot = runCatching { CoinbaseExchangePublicClient().spotBaseCurrencies() }.getOrElse { emptySet() }

    val blocker =
        when {
            history.isEmpty() -> "No data at $inputPath — run runResearchFundingHistoryTableDump first."
            catalogue.isEmpty() -> "Instrument catalogue unreadable."
            weights.isEmpty() -> "Collateral weights unreadable."
            spot.isEmpty() -> "Spot bases unreadable — cannot tell which perps are hedgeable."
            else -> null
        }
    if (blocker != null) {
        println("  BLOCKED: $blocker")
        return
    }

    val trading = catalogue.filterNot { it.isDelisted }.map { it.symbol.removeSuffix(FH_PERP) }.toSet()
    val universe = history.filterKeys { it.removeSuffix(FH_PERP).let { a -> a in trading && a in spot } }
    println("  ${history.size} instruments in file, ${universe.size} hedgeable — the same universe in every arm")
    println()

    val reactive = runArm("REACTIVE (deployed)", universe, weights, null)
    println()
    val fixed = FH_HOLDS.map { hours -> runArm("FIXED %dd".format(hours / FH_HOURS_PER_DAY), universe, weights, hours) }
    println()
    verdictOn(reactive, fixed)
}

/** One arm's outcome, kept whole so the criteria are judged on the object that printed. */
private class HoldArm(
    val label: String,
    val holdHours: Int?,
    val netTaker: Double,
    val netMaker: Double,
    val netConservative: Double,
    val gross: Double,
    val trips: Int,
    val quarters: Map<Int, Double>,
    val topCoinShare: Double,
    val topCoin: String,
)

/**
 * Replays one exit rule over the whole cross-section.
 *
 * [holdHours] null means the deployed reactive exit; a value means close exactly that many hours after
 * entry whatever the rate has done, including if it has gone negative and the position is paying.
 */
@Suppress("LongMethod", "CyclomaticComplexMethod")
private fun runArm(
    label: String,
    universe: Map<String, FundingHistory>,
    weights: Map<String, Double>,
    holdHours: Int?,
): HoldArm {
    val levels =
        universe.mapValues { (_, series) -> series.times.zip(CarryRuleSimulator.trailingAnnualised(series)).toMap() }
    val rates = universe.mapValues { (_, series) -> series.times.zip(series.rates).toMap() }
    val marks = universe.mapValues { (_, s) -> s.times.zip(s.marks).toMap() }
    val timeline = universe.values.flatMap { it.times }.distinct().sorted()

    val open = mutableMapOf<String, Double>()
    val heldFor = mutableMapOf<String, Int>()
    val perCoin = mutableMapOf<String, Double>()
    val perQuarter = mutableMapOf<Int, Double>()
    val adverse = mutableMapOf<String, Double>()
    val entryMark = mutableMapOf<String, Double>()
    var collected = 0.0
    var trips = 0
    var slotHours = 0

    timeline.forEachIndexed { index, time ->
        val quarter = index * FH_QUARTERS / timeline.size
        open.keys.toList().forEach { instrument ->
            val level = levels[instrument]?.get(time)
            val mark = marks[instrument]?.get(time)
            val entry = entryMark[instrument]
            if (mark != null && entry != null && entry > 0.0) {
                val move = (mark - entry) / entry
                val asset = instrument.removeSuffix(FH_PERP)
                if (move > (adverse[asset] ?: 0.0)) adverse[asset] = move
            }
            val elapsed = (heldFor[instrument] ?: 0) + 1
            heldFor[instrument] = elapsed
            val done =
                if (holdHours != null) {
                    // A fixed hold closes on the clock. No data means no exit price either, so it closes.
                    elapsed >= holdHours || level == null
                } else {
                    level == null || verdict(level, CarryIntent.HOLDING, FH_RULE) == SignalVerdict.EXIT
                }
            if (done) {
                collected += open.remove(instrument) ?: 0.0
                entryMark.remove(instrument)
                heldFor.remove(instrument)
                trips++
            } else {
                // Signed: a fixed hold that sits through negative funding pays, and must be charged for it.
                val paid = rates[instrument]?.get(time) ?: 0.0
                open[instrument] = (open[instrument] ?: 0.0) + paid
                perCoin[instrument] = (perCoin[instrument] ?: 0.0) + paid
                perQuarter[quarter] = (perQuarter[quarter] ?: 0.0) + paid
                slotHours++
            }
        }
        universe.keys.filterNot { it in open }
            .mapNotNull { instrument -> levels[instrument]?.get(time)?.let { instrument to it } }
            .filter { (_, level) -> verdict(level, null, FH_RULE, open.size) == SignalVerdict.ENTER }
            .sortedByDescending { it.second }
            .take(FH_RULE.maxPositions - open.size)
            .forEach { (instrument, _) ->
                open[instrument] = 0.0
                heldFor[instrument] = 0
                marks[instrument]?.get(time)?.let { entryMark[instrument] = it }
            }
    }

    val years = (timeline.size / FH_ANNUAL_HOURS).coerceAtLeast(FH_MIN_YEARS)
    val grossAll = perCoin.values.sum()
    val divisor =
        if (grossAll <= 0.0) {
            1.0
        } else {
            perCoin.entries.sumOf { (instrument, share) ->
                val asset = instrument.removeSuffix(FH_PERP)
                val w = weights[asset] ?: 0.0
                SpotHedgeCapital.capitalDivisor(w, (adverse[asset] ?: 0.0) * FH_MAE_SAFETY) * (share / grossAll)
            }
        }
    // Post-migration sensitivity: if no coin counts as collateral, every position carries its own cash
    // buffer. Not a doubling — the buffer only has to survive the worst adverse move actually seen.
    val strandedDivisor =
        if (grossAll <= 0.0) {
            1.0
        } else {
            perCoin.entries.sumOf { (instrument, share) ->
                val asset = instrument.removeSuffix(FH_PERP)
                SpotHedgeCapital.capitalDivisor(0.0, (adverse[asset] ?: 0.0) * FH_MAE_SAFETY) * (share / grossAll)
            }
        }
    val netStranded = (collected - trips * FH_TAKER) / FH_RULE.maxPositions / years / strandedDivisor
    val netTaker = (collected - trips * FH_TAKER) / FH_RULE.maxPositions / years / divisor
    val netCons = (collected - trips * FH_CONS_COST) / FH_RULE.maxPositions / years / divisor
    val netMaker = (collected - trips * FH_MAKER) / FH_RULE.maxPositions / years / divisor
    val top = perCoin.maxByOrNull { it.value }
    val topShare = if (grossAll > 0.0) (top?.value ?: 0.0) / grossAll else 0.0

    // The number that decides the study: how long the rule actually holds, versus what it was assumed to.
    val meanHoldDays = if (trips > 0) slotHours.toDouble() / trips / FH_HOURS_PER_DAY else 0.0
    val line =
        "  %-20s trips %4d  hold %5.1fd  gross %+7.2f%%  taker %+7.2f%%  maker %+7.2f%%  div %.2f  no-collat %+7.2f%% (div %.2f)"
    println(
        line.format(
            label,
            trips,
            meanHoldDays,
            collected * FH_PCT,
            netTaker * FH_PCT,
            netMaker * FH_PCT,
            divisor,
            netStranded * FH_PCT,
            strandedDivisor,
        ),
    )
    return HoldArm(
        label, holdHours, netTaker, netMaker, netCons, collected, trips, perQuarter.toMap(), topShare, top?.key ?: "-",
    )
}

private fun verdictOn(
    reactive: HoldArm,
    fixed: List<HoldArm>,
) {
    val best = fixed.maxByOrNull { it.netTaker } ?: return
    val ordered = fixed.sortedBy { it.holdHours ?: 0 }
    val at = ordered.indexOfFirst { it.holdHours == best.holdHours }
    val neighbours = listOfNotNull(ordered.getOrNull(at - 1), ordered.getOrNull(at + 1))

    println("  ================ PRE-REGISTERED CRITERIA ================")
    println("  Best fixed arm: ${best.label}")
    val lift = if (reactive.netTaker != 0.0) best.netTaker / reactive.netTaker - 1.0 else Double.NaN
    val c1 = best.netTaker >= reactive.netTaker * (1.0 + FH_REQUIRED_LIFT)
    val quartersWon = (0 until FH_QUARTERS).count { (best.quarters[it] ?: 0.0) > (reactive.quarters[it] ?: 0.0) }
    val c2 = quartersWon >= FH_REQUIRED_QUARTERS
    val c3 = best.topCoinShare <= FH_MAX_TOP_SHARE
    val c4 = best.netConservative >= reactive.netConservative * (1.0 + FH_REQUIRED_LIFT)
    val c5 = neighbours.isNotEmpty() && neighbours.all { it.netTaker > reactive.netTaker }

    println(
        "    1  lift >= %.0f%% ................. %+.1f%%  %s"
            .format(FH_REQUIRED_LIFT * FH_PCT, lift * FH_PCT, mk(c1)),
    )
    println(
        "    2  wins >= %d of %d quarters ....... %d       %s"
            .format(FH_REQUIRED_QUARTERS, FH_QUARTERS, quartersWon, mk(c2)),
    )
    println(
        "    3  top coin <= %.0f%% of gross ..... %.1f%% (%s)  %s"
            .format(FH_MAX_TOP_SHARE * FH_PCT, best.topCoinShare * FH_PCT, best.topCoin.removeSuffix(FH_PERP), mk(c3)),
    )
    println(
        "    4  holds at conservative cost ..... %+.2f%% vs %+.2f%%  %s"
            .format(best.netConservative * FH_PCT, reactive.netConservative * FH_PCT, mk(c4)),
    )
    println(
        "    5  neighbours also beat reactive .. %s  %s"
            .format(neighbours.joinToString { "%s %+.2f%%".format(it.label, it.netTaker * FH_PCT) }, mk(c5)),
    )
    println()
    val passed = c1 && c2 && c3 && c4 && c5
    println(
        if (passed) {
            "    RESULT: H1 SUPPORTED — a fixed hold beats the reactive exit."
        } else {
            "    RESULT: H1 REJECTED — the reactive exit is not shown to be the constraint."
        },
    )
}

private fun mk(pass: Boolean) = if (pass) "PASS" else "FAIL"

private const val FH_INPUT = "build/research/funding-history.jsonl"
private const val FH_PERP = "-PERP"
private const val FH_ANNUAL_HOURS = 8_760.0
private const val FH_MIN_YEARS = 1.0 / 365
private const val FH_PCT = 100.0
private const val FH_MAE_SAFETY = 1.5
private const val FH_QUARTERS = 4
private const val FH_HOURS_PER_DAY = 24
private const val FH_REQUIRED_LIFT = 0.30
private const val FH_REQUIRED_QUARTERS = 3
private const val FH_MAX_TOP_SHARE = 0.40

/** 3, 7, 10, 14, 21 and 30 days. Six looks — criterion 5 exists because of that. */
private val FH_HOLDS = listOf(72, 168, 240, 336, 504, 720)

/** Taker round trip at VIP 1: spot 0.16% and perp 0.030%, each paid twice. */
private const val FH_TAKER = 2 * 0.0016 + 2 * 0.00030

/**
 * Maker round trip at VIP 1: spot 0.07% and perp 0.015%, each paid twice.
 *
 * Reported as a **sensitivity, not an arm**. The simulation is identical — only the price of a trip
 * changes — so it adds no look-elsewhere risk and settles no hypothesis. Carry entries are not
 * time-critical (funding autocorrelates at +0.52 over 72h), so resting is plausible here in a way it is
 * not for a stop-out; whether a thin book actually fills a resting order is untested.
 */
private const val FH_MAKER = 2 * 0.0007 + 2 * 0.00015

/** Half a percent of extra spread on the round trip, matching `carry-collateral-filter-v1.md`. */
private const val FH_CONS_COST = FH_TAKER + 0.005

private val FH_RULE =
    CarryConfig(
        enabled = true,
        live = false,
        entryAnnualised = 0.30,
        exitAnnualised = 0.0,
        positionUsd = 50.0,
        maxPositions = 3,
        dustUsd = 2.0,
    )
