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
 * What the collateral-eligibility filter costs, measured over the archived year.
 *
 * Pre-registration: `plans/carry-collateral-filter-v1.md`. Read it before the numbers — the criteria and
 * the declared defects were fixed before this ran.
 *
 * `CarryFundingSignal.universe()` keeps only assets with `collateral_weight > 0`, which is 46 of 268, so
 * the coin can margin its own short and the capital divisor stays near 1.0. The cost of that is
 * invisible in live logs: the excluded coins never appear as candidates, so nothing records what was
 * passed over. On 2026-08-16 the five highest sustained payers were all excluded.
 *
 * Both arms run the **same** rule over the **same** timeline with the same 3-slot cap; only the universe
 * differs. Net is per dollar of capital committed, not per dollar of notional — which is the whole
 * question, since the filter buys capital efficiency and pays for it in yield.
 *
 * Usage: ./gradlew runResearchCarryCollateralFilter
 */
fun main() {
    val inputPath = System.getenv("FUNDING_FILE")?.ifBlank { null } ?: FILTER_INPUT

    println("=== CARRY COLLATERAL FILTER ===")
    println("Pre-registration: plans/carry-collateral-filter-v1.md")
    println("Rule: enter >30%, exit <0%, ${FILTER_RULE.maxPositions} slots, 72h window — identical in both arms")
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

    val trading = catalogue.filterNot { it.isDelisted }.map { it.symbol.removeSuffix(FILTER_PERP) }.toSet()
    // Hedgeable at all: a perp that still trades and a spot market to buy the coin in.
    val hedgeable = history.filterKeys { it.removeSuffix(FILTER_PERP).let { a -> a in trading && a in spot } }

    val filtered = hedgeable.filterKeys { (weights[it.removeSuffix(FILTER_PERP)] ?: 0.0) > 0.0 }
    println("  ${history.size} instruments in file, ${hedgeable.size} hedgeable, ${filtered.size} collateral-eligible")
    println("  The gap — ${hedgeable.size - filtered.size} instruments — is what the filter removes.")
    println()

    val withFilter = runArm("WITH FILTER (deployed)", filtered, weights)
    println()
    val without = runArm("WITHOUT FILTER", hedgeable, weights)
    println()
    verdictOn(withFilter, without)
}

/** One arm's outcome, kept whole so the criteria are judged on the same object that printed. */
private class ArmResult(
    val label: String,
    val netTaker: Double,
    val netConservative: Double,
    val gross: Double,
    val trips: Int,
    val quarters: Map<Int, Double>,
    val topCoinShare: Double,
    val topCoin: String,
)

@Suppress("LongMethod")
private fun runArm(
    label: String,
    universe: Map<String, FundingHistory>,
    weights: Map<String, Double>,
): ArmResult {
    println("  $label — ${universe.size} instruments")
    if (universe.isEmpty()) {
        println("      empty universe.")
        return ArmResult(label, 0.0, 0.0, 0.0, 0, emptyMap(), 0.0, "-")
    }

    val levels =
        universe.mapValues { (_, series) -> series.times.zip(CarryRuleSimulator.trailingAnnualised(series)).toMap() }
    val rates = universe.mapValues { (_, series) -> series.times.zip(series.rates).toMap() }
    val timeline = universe.values.flatMap { it.times }.distinct().sorted()

    val open = mutableMapOf<String, Double>()
    val perCoin = mutableMapOf<String, Double>()
    val perQuarter = mutableMapOf<Int, Double>()
    // Worst adverse move seen while holding, per coin: the capital model charges for surviving it.
    val adverse = mutableMapOf<String, Double>()
    val entryMark = mutableMapOf<String, Double>()
    val marks = universe.mapValues { (_, s) -> s.times.zip(s.marks).toMap() }
    var collected = 0.0
    var trips = 0

    timeline.forEachIndexed { index, time ->
        val quarter = index * QUARTERS / timeline.size
        open.keys.toList().forEach { instrument ->
            val level = levels[instrument]?.get(time)
            val mark = marks[instrument]?.get(time)
            val entry = entryMark[instrument]
            if (mark != null && entry != null && entry > 0.0) {
                val move = (mark - entry) / entry
                val asset = instrument.removeSuffix(FILTER_PERP)
                if (move > (adverse[asset] ?: 0.0)) adverse[asset] = move
            }
            if (level == null || verdict(level, CarryIntent.HOLDING, FILTER_RULE) == SignalVerdict.EXIT) {
                collected += open.remove(instrument) ?: 0.0
                entryMark.remove(instrument)
                trips++
            } else {
                val paid = rates[instrument]?.get(time) ?: 0.0
                open[instrument] = (open[instrument] ?: 0.0) + paid
                perCoin[instrument] = (perCoin[instrument] ?: 0.0) + paid
                perQuarter[quarter] = (perQuarter[quarter] ?: 0.0) + paid
            }
        }
        universe.keys.filterNot { it in open }
            .mapNotNull { instrument -> levels[instrument]?.get(time)?.let { instrument to it } }
            .filter { (_, level) -> verdict(level, null, FILTER_RULE, open.size) == SignalVerdict.ENTER }
            .sortedByDescending { it.second }
            .take(FILTER_RULE.maxPositions - open.size)
            .forEach { (instrument, _) ->
                open[instrument] = 0.0
                marks[instrument]?.get(time)?.let { entryMark[instrument] = it }
            }
    }

    val years = (timeline.size / ANNUAL_HOURS_F).coerceAtLeast(MIN_YEARS_F)
    val grossAll = perCoin.values.sum()
    // Capital divisor weighted by each coin's contribution: a book of zero-weight coins carries a cash
    // buffer that a book of 0.85-weight coins does not, and averaging it any other way would hide that.
    val divisor =
        if (grossAll <= 0.0) {
            1.0
        } else {
            perCoin.entries.sumOf { (instrument, share) ->
                val asset = instrument.removeSuffix(FILTER_PERP)
                val w = weights[asset] ?: 0.0
                SpotHedgeCapital.capitalDivisor(w, (adverse[asset] ?: 0.0) * MAE_SAFETY_F) * (share / grossAll)
            }
        }
    val conservativeDivisor =
        perCoin.entries.sumOf { (instrument, share) ->
            val w = weights[instrument.removeSuffix(FILTER_PERP)] ?: 0.0
            val each = if (w > 0.0) CONSERVATIVE_ELIGIBLE else CONSERVATIVE_INELIGIBLE
            each * (share / (grossAll.takeIf { it > 0.0 } ?: 1.0))
        }

    val netTaker = (collected - trips * ROUND_TRIP_TAKER_F) / FILTER_RULE.maxPositions / years / divisor
    val netCons = (collected - trips * ROUND_TRIP_PENALISED) / FILTER_RULE.maxPositions / years / conservativeDivisor
    val top = perCoin.maxByOrNull { it.value }
    val topShare = if (grossAll > 0.0) (top?.value ?: 0.0) / grossAll else 0.0

    println("      %d hourly steps over %.2f years, %d completed trips".format(timeline.size, years, trips))
    println("      gross funding ........ %+.2f%%".format(collected * PERCENT_F))
    println("      capital divisor ...... %.3f  (conservative %.3f)".format(divisor, conservativeDivisor))
    val netLine = "      NET ON CAPITAL ....... %+.2f%%/yr taker   %+.2f%%/yr conservative"
    println(netLine.format(netTaker * PERCENT_F, netCons * PERCENT_F))
    println("      top contributor ...... %s at %.1f%% of gross".format(top?.key ?: "-", topShare * PERCENT_F))
    return ArmResult(label, netTaker, netCons, collected, trips, perQuarter.toMap(), topShare, top?.key ?: "-")
}

private fun verdictOn(
    withFilter: ArmResult,
    without: ArmResult,
) {
    println("  ================ PRE-REGISTERED CRITERIA ================")
    val lift = if (withFilter.netTaker != 0.0) without.netTaker / withFilter.netTaker - 1.0 else Double.NaN
    val c1 = without.netTaker >= withFilter.netTaker * (1.0 + REQUIRED_LIFT)
    val quartersWon = (0 until QUARTERS).count { (without.quarters[it] ?: 0.0) > (withFilter.quarters[it] ?: 0.0) }
    val c2 = quartersWon >= REQUIRED_QUARTERS
    val c3 = without.topCoinShare <= MAX_TOP_SHARE
    val c4 = without.netConservative >= withFilter.netConservative * (1.0 + REQUIRED_LIFT)

    val l1 = "    1  lift >= %.0f%% ............... %+.1f%%  %s"
    val l2 = "    2  wins >= %d of %d quarters ..... %d       %s"
    val l3 = "    3  top coin <= %.0f%% of gross ... %.1f%% (%s)  %s"
    val l4 = "    4  holds at conservative cost ... %+.2f%% vs %+.2f%%  %s"
    println(l1.format(REQUIRED_LIFT * PERCENT_F, lift * PERCENT_F, mark(c1)))
    println(l2.format(REQUIRED_QUARTERS, QUARTERS, quartersWon, mark(c2)))
    println(l3.format(MAX_TOP_SHARE * PERCENT_F, without.topCoinShare * PERCENT_F, without.topCoin, mark(c3)))
    println(l4.format(without.netConservative * PERCENT_F, withFilter.netConservative * PERCENT_F, mark(c4)))
    println()
    val passed = c1 && c2 && c3 && c4
    val rejected = "    RESULT: H0 REJECTED — the filter costs more than it saves."
    val stands = "    RESULT: H0 STANDS — the filter is not shown to be costly. Keep it."
    println(if (passed) rejected else stands)
    println()
    println("    The collateral list is today's applied backwards, which favours the filtered arm.")
    println("    A rejection is therefore stronger than it looks; a non-rejection is partly that bias.")
}

private fun mark(pass: Boolean) = if (pass) "PASS" else "FAIL"

private const val FILTER_INPUT = "build/research/funding-history.jsonl"
private const val FILTER_PERP = "-PERP"
private const val ANNUAL_HOURS_F = 8_760.0
private const val MIN_YEARS_F = 1.0 / 365
private const val PERCENT_F = 100.0
private const val MAE_SAFETY_F = 1.5
private const val QUARTERS = 4
private const val REQUIRED_LIFT = 0.30
private const val REQUIRED_QUARTERS = 3
private const val MAX_TOP_SHARE = 0.40

/** Taker round trip at VIP 1: spot 0.16% and perp 0.030%, each paid twice. */
private const val ROUND_TRIP_TAKER_F = 2 * 0.0016 + 2 * 0.00030

/**
 * Criterion 4's penalty: the excluded coins trade wider, and the archive has no historical spreads to
 * prove otherwise. Measured 2026-08-16 perp spreads ran 0.18-0.69% against FARTCOIN's 0.15%, so half a
 * point of extra round-trip cost is charged to *both* arms rather than modelled per coin — the point is
 * to see whether the lift survives a cost regime that penalises trading at all.
 */
private const val ROUND_TRIP_PENALISED = ROUND_TRIP_TAKER_F + 0.005

/** Conservative capital: 1x leverage on 2026-08-16 required margin equal to the full notional. */
private const val CONSERVATIVE_ELIGIBLE = 1.18
private const val CONSERVATIVE_INELIGIBLE = 2.0

private val FILTER_RULE =
    CarryConfig(
        enabled = true,
        live = false,
        entryAnnualised = 0.30,
        exitAnnualised = 0.0,
        positionUsd = 50.0,
        maxPositions = 3,
        dustUsd = 2.0,
    )
