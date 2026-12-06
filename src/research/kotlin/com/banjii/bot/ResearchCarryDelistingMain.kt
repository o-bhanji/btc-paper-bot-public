package com.banjii.bot

import com.banjii.bot.carry.CarryIntent
import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.carry.signal.SignalVerdict
import com.banjii.bot.carry.signal.verdict
import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import com.banjii.bot.research.CarryRuleSimulator
import com.banjii.bot.research.FundingHistory
import com.banjii.bot.research.FundingHistoryFile
import com.banjii.bot.research.SpotHedgeCapital
import java.io.File
import java.time.Instant

/**
 * Does the collateral-filter advantage survive the coins that died?
 *
 * Pre-registration: `plans/carry-collateral-filter-v3-delisting.md`.
 *
 * v1 and v2 built both universes from the **live** instrument catalogue, which has delisted contracts
 * removed, so both arms were survivor sets and v2's forced-unwind model never fired. That matters
 * because prior work measured 68.5% of the rule's gross funding coming from perps later delisted — so a
 * study that excludes dead contracts may be measuring the wrong thing in both directions.
 *
 * Here the archive is used **whole**. A series ending before the archive's last timestamp is a delisting:
 * the perp is force-closed, accrued funding is kept, and an unwind cost is charged. That cost is swept
 * rather than assumed, and the readout reports the level at which the advantage would break.
 *
 * Usage: ./gradlew runResearchCarryDelisting
 */
fun main() {
    val inputPath = System.getenv("FUNDING_FILE")?.ifBlank { null } ?: DL_INPUT

    println("=== CARRY FILTER — DELISTING INCLUDED ===")
    println("Pre-registration: plans/carry-collateral-filter-v3-delisting.md")
    println("Buffer +${(DL_BUFFER * PCT).toInt()}%; primary delisting cost ${fmt(DL_COST_PRIMARY)}")
    println()

    val history = FundingHistoryFile.load(File(inputPath))
    val weights =
        runCatching { CoinbaseInternationalPublicClient().collateralWeights() }.getOrElse { emptyMap() }
    if (history.isEmpty() || weights.isEmpty()) {
        println("  BLOCKED: missing funding history or collateral weights.")
        return
    }

    val archiveEnd = history.values.mapNotNull { it.times.lastOrNull() }.maxOrNull()
    // The whole archive, dead contracts included. Hedgeability cannot be reconstructed for a coin whose
    // perp died, so it is assumed — declared in the pre-registration as the study's weakest point.
    val all = history
    val eligible = all.filterKeys { (weights[it.removeSuffix(DL_PERP)] ?: 0.0) > 0.0 }
    val dead = all.count { (_, s) -> s.times.lastOrNull()?.let { archiveEnd != null && it < archiveEnd } == true }

    println("  ${all.size} instruments, $dead ended before the archive did, ${eligible.size} collateral-eligible")
    println()

    val withFilter = arm("WITH FILTER (deployed)", eligible, weights, DL_COST_PRIMARY, archiveEnd)
    println()
    val without = arm("WITHOUT FILTER", all, weights, DL_COST_PRIMARY, archiveEnd)
    println()
    criteria(withFilter, without)
    println()
    sweep(eligible, all, weights, archiveEnd)
    println()
    hedgeableOnly(history, weights, archiveEnd)
}

/**
 * POST-HOC, declared as such: the pre-registered universe assumed every archived perp was tradeable.
 *
 * It is not a safe assumption. The headline run is dominated by contracts paying rates that no reachable
 * market sustains — KAIO averaged 1990%/yr for 81 days — and a carry that rich staying open that long is
 * evidence it could not be executed, not evidence of an opportunity. Restricting to instruments whose
 * coin still has a spot market keeps the dead perps, which is the point of this study, while dropping
 * those with no plausible hedge at all.
 *
 * Reported separately and never used to judge the criteria, because it was chosen after seeing results.
 */
private fun hedgeableOnly(
    history: Map<String, FundingHistory>,
    weights: Map<String, Double>,
    archiveEnd: Instant?,
) {
    val spot =
        runCatching { com.banjii.bot.exchange.coinbase.CoinbaseExchangePublicClient().spotBaseCurrencies() }
            .getOrElse { emptySet() }
    if (spot.isEmpty()) {
        println("  POST-HOC: spot bases unreadable, variant skipped.")
        return
    }
    val universe = history.filterKeys { it.removeSuffix(DL_PERP) in spot }
    val eligible = universe.filterKeys { (weights[it.removeSuffix(DL_PERP)] ?: 0.0) > 0.0 }
    println("  POST-HOC VARIANT — dead perps kept, but only where the coin still trades on spot")
    println("      ${universe.size} instruments (of ${history.size}), ${eligible.size} collateral-eligible")
    val a = arm("", eligible, weights, DL_COST_PRIMARY, archiveEnd, quiet = true)
    val b = arm("", universe, weights, DL_COST_PRIMARY, archiveEnd, quiet = true)
    val row = "      %-16s %+9.2f%%/yr taker   %3d delistings"
    println(row.format("with filter", a.netTaker * PCT, a.delistings))
    println(row.format("without filter", b.netTaker * PCT, b.delistings))
}

private class DlArm(
    val netTaker: Double,
    val netConservative: Double,
    val trips: Int,
    val liquidations: Int,
    val delistings: Int,
    val quarters: Map<Int, Double>,
    val topShare: Double,
    val topCoin: String,
)

private class DlHold(
    val entryMark: Double,
    var funding: Double,
)

@Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList")
private fun arm(
    label: String,
    universe: Map<String, FundingHistory>,
    weights: Map<String, Double>,
    delistCost: Double,
    archiveEnd: Instant?,
    quiet: Boolean = false,
): DlArm {
    if (universe.isEmpty()) return DlArm(0.0, 0.0, 0, 0, 0, emptyMap(), 0.0, "-")

    val levels = universe.mapValues { (_, s) -> s.times.zip(CarryRuleSimulator.trailingAnnualised(s)).toMap() }
    val rates = universe.mapValues { (_, s) -> s.times.zip(s.rates).toMap() }
    val marks = universe.mapValues { (_, s) -> s.times.zip(s.marks).toMap() }
    val ends = universe.mapValues { (_, s) -> s.times.lastOrNull() }
    val timeline = universe.values.flatMap { it.times }.distinct().sorted()

    val open = mutableMapOf<String, DlHold>()
    val perCoin = mutableMapOf<String, Double>()
    val perQuarter = mutableMapOf<Int, Double>()
    var collected = 0.0
    var costs = 0.0
    var trips = 0
    var liquidations = 0
    var delistings = 0

    timeline.forEachIndexed { index, time ->
        val quarter = index * QUARTERS_D / timeline.size
        open.keys.toList().forEach { instrument ->
            val hold = open.getValue(instrument)
            val weight = weights[instrument.removeSuffix(DL_PERP)] ?: 0.0
            val mark = marks[instrument]?.get(time)
            val move = if (mark != null && hold.entryMark > 0.0) (mark - hold.entryMark) / hold.entryMark else 0.0

            if (move > 0.0 && breached(weight, move)) {
                collected += hold.funding
                costs += LIQ_PENALTY
                open.remove(instrument)
                liquidations++
                trips++
                return@forEach
            }
            // The contract dying under an open position: force-closed, funding kept, unwind charged.
            if (ends[instrument] == time && archiveEnd != null && time < archiveEnd) {
                collected += hold.funding
                costs += delistCost
                open.remove(instrument)
                delistings++
                trips++
                return@forEach
            }
            val level = levels[instrument]?.get(time)
            if (level == null || verdict(level, CarryIntent.HOLDING, DL_RULE) == SignalVerdict.EXIT) {
                collected += hold.funding
                open.remove(instrument)
                trips++
            } else {
                val paid = rates[instrument]?.get(time) ?: 0.0
                hold.funding += paid
                perCoin[instrument] = (perCoin[instrument] ?: 0.0) + paid
                perQuarter[quarter] = (perQuarter[quarter] ?: 0.0) + paid
            }
        }
        universe.keys.filterNot { it in open }
            .mapNotNull { instrument -> levels[instrument]?.get(time)?.let { instrument to it } }
            .filter { (_, level) -> verdict(level, null, DL_RULE, open.size) == SignalVerdict.ENTER }
            .sortedByDescending { it.second }
            .take(DL_RULE.maxPositions - open.size)
            .forEach { (instrument, _) ->
                marks[instrument]?.get(time)?.let { open[instrument] = DlHold(it, 0.0) }
            }
    }

    val years = (timeline.size / ANNUAL_HOURS_D).coerceAtLeast(MIN_YEARS_D)
    val grossAll = perCoin.values.sum()
    val divisor =
        if (grossAll <= 0.0) {
            SpotHedgeCapital.capitalDivisor(0.0, DL_BUFFER)
        } else {
            perCoin.entries.sumOf { (inst, share) ->
                val w = weights[inst.removeSuffix(DL_PERP)] ?: 0.0
                SpotHedgeCapital.capitalDivisor(w, DL_BUFFER) * (share / grossAll)
            }
        }
    val netTaker = (collected - trips * ROUND_TRIP_D - costs) / DL_RULE.maxPositions / years / divisor
    val netCons = (collected - trips * ROUND_TRIP_PENALISED_D - costs) / DL_RULE.maxPositions / years / divisor
    val top = perCoin.maxByOrNull { it.value }
    val topShare = if (grossAll > 0.0) (top?.value ?: 0.0) / grossAll else 0.0

    if (!quiet) {
        val l1 = "      %d trips, %d liquidations, %d forced unwinds at delisting"
        val l2 = "      gross funding ........ %+.2f%%   risk costs %.2f%%"
        val l3 = "      NET ON CAPITAL ....... %+.2f%%/yr taker   %+.2f%%/yr conservative"
        val l4 = "      top contributor ...... %s at %.1f%% of gross  (divisor %.3f)"
        println("  $label — ${universe.size} instruments")
        println(l1.format(trips, liquidations, delistings))
        println(l2.format(collected * PCT, costs * PCT))
        println(l3.format(netTaker * PCT, netCons * PCT))
        println(l4.format(top?.key ?: "-", topShare * PCT, divisor))
    }
    return DlArm(netTaker, netCons, trips, liquidations, delistings, perQuarter.toMap(), topShare, top?.key ?: "-")
}

private fun breached(
    weight: Double,
    move: Double,
): Boolean {
    val peak = 1.0 + move
    val available = 1.0 - (1.0 - weight) * peak + DL_BUFFER
    return available < SpotHedgeCapital.DEFAULT_MAINTENANCE_MARGIN * peak
}

private fun criteria(
    withFilter: DlArm,
    without: DlArm,
) {
    println("  ================ PRE-REGISTERED CRITERIA ================")
    val lift = if (withFilter.netTaker != 0.0) without.netTaker / withFilter.netTaker - 1.0 else Double.NaN
    val c1 = without.netTaker >= withFilter.netTaker * (1.0 + REQUIRED_LIFT_D)
    val won = (0 until QUARTERS_D).count { (without.quarters[it] ?: 0.0) > (withFilter.quarters[it] ?: 0.0) }
    val c2 = won >= REQUIRED_QUARTERS_D
    val c3 = without.topShare <= MAX_TOP_D
    val c4 = without.netConservative >= withFilter.netConservative * (1.0 + REQUIRED_LIFT_D)
    val l1 = "    1  lift >= 30%% .............. %+.1f%%   %s"
    val l2 = "    2  wins >= 3 of 4 quarters ... %d        %s"
    val l3 = "    3  top coin <= 40%% .......... %.1f%% (%s)  %s"
    val l4 = "    4  conservative cost ........ %+.2f%% vs %+.2f%%  %s"
    println(l1.format(lift * PCT, tick(c1)))
    println(l2.format(won, tick(c2)))
    println(l3.format(without.topShare * PCT, without.topCoin, tick(c3)))
    println(l4.format(without.netConservative * PCT, withFilter.netConservative * PCT, tick(c4)))
    println()
    val pass = c1 && c2 && c3 && c4
    val yes = "    RESULT: H0 REJECTED — the advantage survives the coins that died."
    val no = "    RESULT: H0 STANDS — the advantage was an artefact of excluding dead contracts."
    println(if (pass) yes else no)
}

/** How punitive a delisting has to be before the advantage falls below the bar. */
private fun sweep(
    eligible: Map<String, FundingHistory>,
    all: Map<String, FundingHistory>,
    weights: Map<String, Double>,
    archiveEnd: Instant?,
) {
    println("  DELISTING COST SWEEP (reported, not a criterion)")
    println("      %-12s %-22s %-22s %s".format("cost/event", "with filter", "without filter", "lift"))
    var breakeven: Double? = null
    DL_COST_LEVELS.forEach { cost ->
        val a = arm("", eligible, weights, cost, archiveEnd, quiet = true)
        val b = arm("", all, weights, cost, archiveEnd, quiet = true)
        // A ratio is meaningless once the denominator turns negative, and the filtered arm does turn
        // negative under punitive costs. Compare on the absolute gap instead, which stays interpretable.
        val lift = if (a.netTaker > 0.0) b.netTaker / a.netTaker - 1.0 else Double.NaN
        val stillAhead = b.netTaker > a.netTaker && (a.netTaker <= 0.0 || lift >= REQUIRED_LIFT_D)
        if (breakeven == null && !stillAhead) breakeven = cost
        val row = "      %-12s %+9.2f%%/yr        %+9.2f%%/yr        %s"
        val liftText = if (lift.isNaN()) "n/a (filtered <= 0)" else "%+.0f%%".format(lift * PCT)
        println(row.format(fmt(cost), a.netTaker * PCT, b.netTaker * PCT, liftText))
    }
    println()
    val verdict =
        breakeven?.let { "      Advantage falls below the 30% bar once a delisting costs ${fmt(it)}." }
            ?: "      Advantage holds at every level swept, up to ${fmt(DL_COST_LEVELS.last())} per delisting."
    println(verdict)
}

private fun tick(pass: Boolean) = if (pass) "PASS" else "FAIL"

private fun fmt(v: Double) = "%.1f%%".format(v * PCT)

private const val DL_INPUT = "build/research/funding-history.jsonl"
private const val DL_PERP = "-PERP"
private const val ANNUAL_HOURS_D = 8_760.0
private const val MIN_YEARS_D = 1.0 / 365
private const val PCT = 100.0
private const val QUARTERS_D = 4
private const val REQUIRED_LIFT_D = 0.30
private const val REQUIRED_QUARTERS_D = 3
private const val MAX_TOP_D = 0.40
private const val DL_BUFFER = 0.50
private const val LIQ_PENALTY = 0.01

/** Measured previously: ~0.1% to unwind, with 63% of contracts exiting cleanly before the end. */
private const val DL_COST_PRIMARY = 0.001

/** Up to total loss of the position, which is what an unsellable spot leg would mean. */
private val DL_COST_LEVELS = listOf(0.001, 0.01, 0.05, 0.10, 0.25, 0.50, 1.00)

private const val ROUND_TRIP_D = 2 * 0.0016 + 2 * 0.00030
private const val ROUND_TRIP_PENALISED_D = ROUND_TRIP_D + 0.005

private val DL_RULE =
    CarryConfig(
        enabled = true,
        live = false,
        entryAnnualised = 0.30,
        exitAnnualised = 0.0,
        positionUsd = 50.0,
        maxPositions = 3,
        dustUsd = 2.0,
    )
