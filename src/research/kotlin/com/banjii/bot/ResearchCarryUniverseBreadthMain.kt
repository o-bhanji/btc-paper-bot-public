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
import kotlin.random.Random

/**
 * Does a **wider candidate pool** improve the top three?
 *
 * Pre-registration: `plans/carry-universe-breadth-v1.md`.
 *
 * Distinct from the earlier slot sweep, which varied how many positions run at once and measured
 * dilution. This holds slots at three and varies how many instruments the ranking may choose from —
 * the question a venue with 277 perpetuals raises against one with 98.
 *
 * Usage: ./gradlew runResearchCarryUniverseBreadth
 */
fun main() {
    val inputPath = System.getenv("FUNDING_FILE")?.ifBlank { null } ?: UB_INPUT

    println("=== CARRY UNIVERSE BREADTH ===")
    println("Pre-registration: plans/carry-universe-breadth-v1.md")
    println("Deployed rule unchanged, ${UB_RULE.maxPositions} slots throughout. Only the pool size varies.")
    println()

    val history = FundingHistoryFile.load(File(inputPath))
    val international = CoinbaseInternationalPublicClient()
    val catalogue = runCatching { international.perpetualInstruments() }.getOrElse { emptyList() }
    val weights = runCatching { international.collateralWeights() }.getOrElse { emptyMap() }
    val spot = runCatching { CoinbaseExchangePublicClient().spotBaseCurrencies() }.getOrElse { emptySet() }
    if (history.isEmpty() || catalogue.isEmpty() || spot.isEmpty()) {
        println("  BLOCKED: run runResearchFundingHistoryTableDump first, or the venue is unreadable.")
        return
    }

    val trading = catalogue.filterNot { it.isDelisted }.map { it.symbol.removeSuffix(UB_PERP) }.toSet()
    val hedgeable = history.filterKeys { it.removeSuffix(UB_PERP).let { a -> a in trading && a in spot } }
    val names = hedgeable.keys.sorted()
    println("  ${hedgeable.size} hedgeable instruments — the pool the largest arm draws from")
    println()

    val results =
        UB_SIZES.map { size ->
            val draws = if (size >= names.size) 1 else UB_DRAWS
            val runs =
                (0 until draws).map { draw ->
                    val picked =
                        if (size >= names.size) names else names.shuffled(Random(UB_SEED + draw)).take(size)
                    runPool(hedgeable.filterKeys { it in picked.toSet() }, weights)
                }
            val label = "N=%3d".format(minOf(size, names.size))
            val takers = runs.map { it.netTaker }
            val makers = runs.map { it.netMaker }
            val tops = runs.map { it.topShare }
            val line = "  %-8s draws %d   taker %+7.2f%% [%+.2f .. %+.2f]   maker %+7.2f%%   top coin %.0f%%"
            println(
                line.format(
                    label,
                    draws,
                    takers.average() * UB_PCT,
                    takers.min() * UB_PCT,
                    takers.max() * UB_PCT,
                    makers.average() * UB_PCT,
                    tops.average() * UB_PCT,
                ),
            )
            UbPoint(minOf(size, names.size), takers.average(), makers.average(), tops.average())
        }
    println()
    verdictOn(results)
}

private class UbPoint(
    val size: Int,
    val netTaker: Double,
    val netMaker: Double,
    val topShare: Double,
)

private class UbRun(
    val netTaker: Double,
    val netMaker: Double,
    val topShare: Double,
)

/** The deployed rule over one pool. Identical to the fixed-hold study's reactive arm. */
@Suppress("LongMethod")
private fun runPool(
    universe: Map<String, FundingHistory>,
    weights: Map<String, Double>,
): UbRun {
    if (universe.isEmpty()) return UbRun(0.0, 0.0, 0.0)
    val levels =
        universe.mapValues { (_, series) -> series.times.zip(CarryRuleSimulator.trailingAnnualised(series)).toMap() }
    val rates = universe.mapValues { (_, series) -> series.times.zip(series.rates).toMap() }
    val marks = universe.mapValues { (_, s) -> s.times.zip(s.marks).toMap() }
    val timeline = universe.values.flatMap { it.times }.distinct().sorted()

    val open = mutableMapOf<String, Double>()
    val perCoin = mutableMapOf<String, Double>()
    val adverse = mutableMapOf<String, Double>()
    val entryMark = mutableMapOf<String, Double>()
    var collected = 0.0
    var trips = 0

    timeline.forEach { time ->
        open.keys.toList().forEach { instrument ->
            val level = levels[instrument]?.get(time)
            val mark = marks[instrument]?.get(time)
            val entry = entryMark[instrument]
            if (mark != null && entry != null && entry > 0.0) {
                val move = (mark - entry) / entry
                val asset = instrument.removeSuffix(UB_PERP)
                if (move > (adverse[asset] ?: 0.0)) adverse[asset] = move
            }
            if (level == null || verdict(level, CarryIntent.HOLDING, UB_RULE) == SignalVerdict.EXIT) {
                collected += open.remove(instrument) ?: 0.0
                entryMark.remove(instrument)
                trips++
            } else {
                val paid = rates[instrument]?.get(time) ?: 0.0
                open[instrument] = (open[instrument] ?: 0.0) + paid
                perCoin[instrument] = (perCoin[instrument] ?: 0.0) + paid
            }
        }
        universe.keys.filterNot { it in open }
            .mapNotNull { instrument -> levels[instrument]?.get(time)?.let { instrument to it } }
            .filter { (_, level) -> verdict(level, null, UB_RULE, open.size) == SignalVerdict.ENTER }
            .sortedByDescending { it.second }
            .take(UB_RULE.maxPositions - open.size)
            .forEach { (instrument, _) ->
                open[instrument] = 0.0
                marks[instrument]?.get(time)?.let { entryMark[instrument] = it }
            }
    }

    val years = (timeline.size / UB_ANNUAL_HOURS).coerceAtLeast(UB_MIN_YEARS)
    val grossAll = perCoin.values.sum()
    // Only positive contributors weight the divisor: a negative share would let the weighted average fall
    // below 1.0, which capitalDivisor cannot return. The sibling studies have this defect; this one does not.
    val positive = perCoin.filterValues { it > 0.0 }
    val positiveTotal = positive.values.sum()
    val divisor =
        if (positiveTotal <= 0.0) {
            1.0
        } else {
            positive.entries.sumOf { (instrument, share) ->
                val asset = instrument.removeSuffix(UB_PERP)
                val w = weights[asset] ?: 0.0
                SpotHedgeCapital.capitalDivisor(w, (adverse[asset] ?: 0.0) * UB_MAE_SAFETY) * (share / positiveTotal)
            }
        }
    val netTaker = (collected - trips * UB_TAKER) / UB_RULE.maxPositions / years / divisor
    val netMaker = (collected - trips * UB_MAKER) / UB_RULE.maxPositions / years / divisor
    val top = perCoin.maxByOrNull { it.value }?.value ?: 0.0
    return UbRun(netTaker, netMaker, if (grossAll > 0.0) top / grossAll else 0.0)
}

private fun verdictOn(points: List<UbPoint>) {
    println("  ================ PRE-REGISTERED CRITERIA ================")
    val small = points.first { it.size == UB_SIZES[1] }
    val full = points.last()
    val monotonic = points.zipWithNext().all { (a, b) -> b.netTaker >= a.netTaker }
    val lift = if (small.netTaker != 0.0) full.netTaker / small.netTaker - 1.0 else Double.NaN
    val c1 = monotonic
    val c2 = full.netTaker >= small.netTaker * (1.0 + UB_REQUIRED_LIFT)
    val c3 = full.netMaker >= small.netMaker * (1.0 + UB_REQUIRED_LIFT)
    val c4 = full.topShare <= small.topShare + UB_MAX_CONCENTRATION_DRIFT

    println("    1  net rises monotonically ....... %s".format(mkb(c1)))
    println(
        "    2  N=%d beats N=%d by >= %.0f%% ...... %+.1f%%  %s"
            .format(full.size, small.size, UB_REQUIRED_LIFT * UB_PCT, lift * UB_PCT, mkb(c2)),
    )
    println(
        "    3  holds at maker cost ........... %+.2f%% vs %+.2f%%  %s"
            .format(full.netMaker * UB_PCT, small.netMaker * UB_PCT, mkb(c3)),
    )
    println(
        "    4  concentration not worse ........ %.0f%% vs %.0f%%  %s"
            .format(full.topShare * UB_PCT, small.topShare * UB_PCT, mkb(c4)),
    )
    println()
    println(
        if (c1 && c2 && c3 && c4) {
            "    RESULT: H1 SUPPORTED — a wider candidate pool improves the top three."
        } else {
            "    RESULT: H1 REJECTED — instrument count does not buy selection quality."
        },
    )
}

private fun mkb(pass: Boolean) = if (pass) "PASS" else "FAIL"

private const val UB_INPUT = "build/research/funding-history.jsonl"
private const val UB_PERP = "-PERP"
private const val UB_ANNUAL_HOURS = 8_760.0
private const val UB_MIN_YEARS = 1.0 / 365
private const val UB_PCT = 100.0
private const val UB_MAE_SAFETY = 1.5
private const val UB_REQUIRED_LIFT = 0.30
private const val UB_MAX_CONCENTRATION_DRIFT = 0.10
private const val UB_SEED = 20_260_820
private const val UB_DRAWS = 5
private val UB_SIZES = listOf(10, 25, 50, 999)
private const val UB_TAKER = 2 * 0.0016 + 2 * 0.00030
private const val UB_MAKER = 2 * 0.0007 + 2 * 0.00015

private val UB_RULE =
    CarryConfig(
        enabled = true,
        live = false,
        entryAnnualised = 0.30,
        exitAnnualised = 0.0,
        positionUsd = 50.0,
        maxPositions = 3,
        dustUsd = 2.0,
    )
