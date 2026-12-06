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
 * Does the collateral-filter result survive honest risk modelling?
 *
 * Pre-registration: `plans/carry-collateral-filter-v2-risk.md`.
 *
 * `ResearchCarryCollateralFilterMain` found a +345% lift but sized capital from `worstAdverse` — the
 * largest move that actually happened, applied retroactively. That is look-ahead, and it flatters the
 * arm with the more volatile coins, which is the one the study favoured. It also dropped positions still
 * open when a series ends, which in this archive is what delisting looks like, so delisting was neither
 * charged nor counted.
 *
 * Here the buffer is a **policy fixed in advance** (survive +50%), liquidation is an **outcome** that
 * ends a trip and costs a penalty, and a series that ends under an open position is a **forced unwind**
 * that is charged rather than discarded.
 *
 * Usage: ./gradlew runResearchCarryFilterRisk
 */
fun main() {
    val inputPath = System.getenv("FUNDING_FILE")?.ifBlank { null } ?: RISK_INPUT

    println("=== CARRY FILTER — RISK MODELLED ===")
    println("Pre-registration: plans/carry-collateral-filter-v2-risk.md")
    println("Buffer policy: survive +${(BUFFER_POLICY * PERCENT_R).toInt()}% adverse, declared before running")
    println("Liquidation ends the trip and costs ${pctR(LIQUIDATION_PENALTY)}; delisting unwind costs ${pctR(DELIST_COST)}")
    println()

    val history = FundingHistoryFile.load(File(inputPath))
    val international = CoinbaseInternationalPublicClient()
    val catalogue = runCatching { international.perpetualInstruments() }.getOrElse { emptyList() }
    val weights = runCatching { international.collateralWeights() }.getOrElse { emptyMap() }
    val spot = runCatching { CoinbaseExchangePublicClient().spotBaseCurrencies() }.getOrElse { emptySet() }

    if (history.isEmpty() || catalogue.isEmpty() || weights.isEmpty() || spot.isEmpty()) {
        println("  BLOCKED: missing history, catalogue, weights or spot bases.")
        return
    }

    val trading = catalogue.filterNot { it.isDelisted }.map { it.symbol.removeSuffix(RISK_PERP) }.toSet()
    val hedgeable = history.filterKeys { it.removeSuffix(RISK_PERP).let { a -> a in trading && a in spot } }
    val filtered = hedgeable.filterKeys { (weights[it.removeSuffix(RISK_PERP)] ?: 0.0) > 0.0 }
    val archiveEnd = history.values.mapNotNull { it.times.lastOrNull() }.maxOrNull()

    println("  ${hedgeable.size} hedgeable, ${filtered.size} collateral-eligible, archive ends $archiveEnd")
    println()

    val a = arm("WITH FILTER (deployed)", filtered, weights, BUFFER_POLICY, archiveEnd)
    println()
    val b = arm("WITHOUT FILTER", hedgeable, weights, BUFFER_POLICY, archiveEnd)
    println()
    criteria(a, b)
    println()
    sensitivity(filtered, hedgeable, weights, archiveEnd)
}

private class RiskArm(
    val netTaker: Double,
    val netConservative: Double,
    val gross: Double,
    val trips: Int,
    val liquidations: Int,
    val delistings: Int,
    val quarters: Map<Int, Double>,
    val topShare: Double,
    val topCoin: String,
)

/** State of one open position, carried so liquidation and forced unwind can be decided at each step. */
private class OpenHold(
    val entryMark: Double,
    var funding: Double,
)

@Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
private fun arm(
    label: String,
    universe: Map<String, FundingHistory>,
    weights: Map<String, Double>,
    buffer: Double,
    archiveEnd: java.time.Instant?,
    quiet: Boolean = false,
): RiskArm {
    if (universe.isEmpty()) return RiskArm(0.0, 0.0, 0.0, 0, 0, 0, emptyMap(), 0.0, "-")

    val levels = universe.mapValues { (_, s) -> s.times.zip(CarryRuleSimulator.trailingAnnualised(s)).toMap() }
    val rates = universe.mapValues { (_, s) -> s.times.zip(s.rates).toMap() }
    val marks = universe.mapValues { (_, s) -> s.times.zip(s.marks).toMap() }
    val lastTime = universe.mapValues { (_, s) -> s.times.lastOrNull() }
    val timeline = universe.values.flatMap { it.times }.distinct().sorted()

    val open = mutableMapOf<String, OpenHold>()
    val perCoin = mutableMapOf<String, Double>()
    val perQuarter = mutableMapOf<Int, Double>()
    var collected = 0.0
    var costs = 0.0
    var trips = 0
    var liquidations = 0
    var delistings = 0

    timeline.forEachIndexed { index, time ->
        val quarter = index * QUARTERS_R / timeline.size
        open.keys.toList().forEach { instrument ->
            val hold = open.getValue(instrument)
            val asset = instrument.removeSuffix(RISK_PERP)
            val weight = weights[asset] ?: 0.0
            val mark = marks[instrument]?.get(time)
            val level = levels[instrument]?.get(time)

            // Liquidation first: it pre-empts every other reason a hold might end.
            val move = if (mark != null && hold.entryMark > 0.0) (mark - hold.entryMark) / hold.entryMark else 0.0
            if (move > 0.0 && liquidated(weight, move, buffer)) {
                collected += hold.funding
                costs += LIQUIDATION_PENALTY
                open.remove(instrument)
                liquidations++
                trips++
                return@forEach
            }
            // The series ending under an open position is what delisting looks like in this archive.
            if (lastTime[instrument] == time && archiveEnd != null && time < archiveEnd) {
                collected += hold.funding
                costs += DELIST_COST
                open.remove(instrument)
                delistings++
                trips++
                return@forEach
            }
            if (level == null || verdict(level, CarryIntent.HOLDING, RISK_RULE) == SignalVerdict.EXIT) {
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
            .filter { (_, level) -> verdict(level, null, RISK_RULE, open.size) == SignalVerdict.ENTER }
            .sortedByDescending { it.second }
            .take(RISK_RULE.maxPositions - open.size)
            .forEach { (instrument, _) ->
                val mark = marks[instrument]?.get(time) ?: return@forEach
                open[instrument] = OpenHold(mark, 0.0)
            }
    }

    val years = (timeline.size / ANNUAL_HOURS_R).coerceAtLeast(MIN_YEARS_R)
    val grossAll = perCoin.values.sum()
    // Every position posts the same declared buffer, so the divisor is a policy rather than an estimate.
    val divisor =
        if (grossAll <= 0.0) {
            SpotHedgeCapital.capitalDivisor(0.0, buffer)
        } else {
            perCoin.entries.sumOf { (inst, share) ->
                val w = weights[inst.removeSuffix(RISK_PERP)] ?: 0.0
                SpotHedgeCapital.capitalDivisor(w, buffer) * (share / grossAll)
            }
        }
    val netTaker = (collected - trips * ROUND_TRIP_TAKER_R - costs) / RISK_RULE.maxPositions / years / divisor
    val netCons = (collected - trips * ROUND_TRIP_PENALISED_R - costs) / RISK_RULE.maxPositions / years / divisor
    val top = perCoin.maxByOrNull { it.value }
    val topShare = if (grossAll > 0.0) (top?.value ?: 0.0) / grossAll else 0.0

    if (!quiet) {
        val tripLine = "      %d trips, %d liquidations, %d forced unwinds at delisting"
        val grossLine = "      gross funding ........ %+.2f%%   risk costs %.2f%%"
        val divLine = "      capital divisor ...... %.3f  (buffer policy +%.0f%%)"
        val netLine = "      NET ON CAPITAL ....... %+.2f%%/yr taker   %+.2f%%/yr conservative"
        val topLine = "      top contributor ...... %s at %.1f%% of gross"
        println("  $label — ${universe.size} instruments")
        println(tripLine.format(trips, liquidations, delistings))
        println(grossLine.format(collected * PERCENT_R, costs * PERCENT_R))
        println(divLine.format(divisor, buffer * PERCENT_R))
        println(netLine.format(netTaker * PERCENT_R, netCons * PERCENT_R))
        println(topLine.format(top?.key ?: "-", topShare * PERCENT_R))
    }
    return RiskArm(
        netTaker, netCons, collected, trips, liquidations, delistings, perQuarter.toMap(), topShare, top?.key ?: "-",
    )
}

/** Equity per unit after an adverse move, with the posted buffer, against maintenance margin. */
private fun liquidated(
    weight: Double,
    move: Double,
    buffer: Double,
): Boolean {
    val peak = 1.0 + move
    val available = 1.0 - (1.0 - weight) * peak + buffer
    return available < SpotHedgeCapital.DEFAULT_MAINTENANCE_MARGIN * peak
}

private fun criteria(
    withFilter: RiskArm,
    without: RiskArm,
) {
    println("  ================ PRE-REGISTERED CRITERIA ================")
    val lift = if (withFilter.netTaker != 0.0) without.netTaker / withFilter.netTaker - 1.0 else Double.NaN
    val c1 = without.netTaker >= withFilter.netTaker * (1.0 + REQUIRED_LIFT_R)
    val won = (0 until QUARTERS_R).count { (without.quarters[it] ?: 0.0) > (withFilter.quarters[it] ?: 0.0) }
    val c2 = won >= REQUIRED_QUARTERS_R
    val c3 = without.topShare <= MAX_TOP_SHARE_R
    val c4 = without.netConservative >= withFilter.netConservative * (1.0 + REQUIRED_LIFT_R)
    val l1 = "    1  lift >= 30%% .............. %+.1f%%   %s"
    val l2 = "    2  wins >= 3 of 4 quarters ... %d        %s"
    val l3 = "    3  top coin <= 40%% .......... %.1f%% (%s)  %s"
    val l4 = "    4  holds at conservative cost  %+.2f%% vs %+.2f%%  %s"
    println(l1.format(lift * PERCENT_R, markR(c1)))
    println(l2.format(won, markR(c2)))
    println(l3.format(without.topShare * PERCENT_R, without.topCoin, markR(c3)))
    println(l4.format(without.netConservative * PERCENT_R, withFilter.netConservative * PERCENT_R, markR(c4)))
    println()
    val pass = c1 && c2 && c3 && c4
    val rejected = "    RESULT: H0 REJECTED — the advantage survives honest risk modelling."
    val stands = "    RESULT: H0 STANDS — the v1 advantage does not survive."
    println(if (pass) rejected else stands)
}

private fun sensitivity(
    filtered: Map<String, FundingHistory>,
    hedgeable: Map<String, FundingHistory>,
    weights: Map<String, Double>,
    archiveEnd: java.time.Instant?,
) {
    println("  BUFFER SENSITIVITY (reported, not a criterion)")
    println("      %-10s %-24s %-24s".format("buffer", "with filter", "without filter"))
    BUFFER_LEVELS.forEach { b ->
        val a = arm("", filtered, weights, b, archiveEnd, quiet = true)
        val c = arm("", hedgeable, weights, b, archiveEnd, quiet = true)
        val row = "      +%-9.0f %+8.2f%%/yr %3d liq      %+8.2f%%/yr %3d liq"
        val cells =
            arrayOf<Any>(
                b * PERCENT_R,
                a.netTaker * PERCENT_R,
                a.liquidations,
                c.netTaker * PERCENT_R,
                c.liquidations,
            )
        println(row.format(*cells))
    }
}

private fun markR(pass: Boolean) = if (pass) "PASS" else "FAIL"

private fun pctR(v: Double) = "%.2f%%".format(v * PERCENT_R)

private const val RISK_INPUT = "build/research/funding-history.jsonl"
private const val RISK_PERP = "-PERP"
private const val ANNUAL_HOURS_R = 8_760.0
private const val MIN_YEARS_R = 1.0 / 365
private const val PERCENT_R = 100.0
private const val QUARTERS_R = 4
private const val REQUIRED_LIFT_R = 0.30
private const val REQUIRED_QUARTERS_R = 3
private const val MAX_TOP_SHARE_R = 0.40

/** Declared before running: survive a +50% adverse move. Not tuned, not estimated. */
private const val BUFFER_POLICY = 0.50
private val BUFFER_LEVELS = listOf(0.30, 0.50, 1.00)

/** A liquidation ends the trip early and costs more than an orderly exit. */
private const val LIQUIDATION_PENALTY = 0.01

/** Measured unwind cost when a contract dies under an open position. */
private const val DELIST_COST = 0.001

private const val ROUND_TRIP_TAKER_R = 2 * 0.0016 + 2 * 0.00030
private const val ROUND_TRIP_PENALISED_R = ROUND_TRIP_TAKER_R + 0.005

private val RISK_RULE =
    CarryConfig(
        enabled = true,
        live = false,
        entryAnnualised = 0.30,
        exitAnnualised = 0.0,
        positionUsd = 50.0,
        maxPositions = 3,
        dustUsd = 2.0,
    )
