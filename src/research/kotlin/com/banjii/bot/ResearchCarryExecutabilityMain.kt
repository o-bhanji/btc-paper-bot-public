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
 * At what account size does the carry advantage stop existing?
 *
 * Pre-registration: `plans/carry-executability-v1.md`.
 *
 * v3 rejected H0 and I then refused its magnitude, because the archive records funding rates and cannot
 * record whether anyone could have taken the other side. Every figure in the series so far is a
 * percentage of an unstated base, which is silent about size — and size is the actual question.
 *
 * Here liquidity enters the model. A position may take at most [EX_PARTICIPATION] of an instrument's
 * daily traded notional; the unfilled remainder of a slot earns nothing and still consumes the account.
 * That is the whole mechanism: a thin market does not lower the funding rate, it lowers how much of the
 * rate you own.
 *
 * Usage: ./gradlew runResearchCarryExecutability
 */
fun main() {
    val inputPath = System.getenv("FUNDING_FILE")?.ifBlank { null } ?: EX_INPUT

    println("=== CARRY — EXECUTABILITY AND CAPACITY ===")
    println("Pre-registration: plans/carry-executability-v1.md")
    println("Anchor: account \$${EX_ACCOUNT.toInt()}, participation ${fmtPct(EX_PARTICIPATION)} of daily notional")
    println()

    val history = FundingHistoryFile.load(File(inputPath))
    val client = CoinbaseInternationalPublicClient()
    val weights = runCatching { client.collateralWeights() }.getOrElse { emptyMap() }
    val instruments = runCatching { client.perpetualInstruments() }.getOrElse { emptyList() }
    if (history.isEmpty() || weights.isEmpty() || instruments.isEmpty()) {
        println("  BLOCKED: missing funding history, collateral weights, or instrument records.")
        return
    }

    val observed = observedDailyNotional(client, instruments.map { it.symbol })
    val liquidity = liquidityOf(instruments, observed)
    calibration(instruments, observed)

    val archiveEnd = history.values.mapNotNull { it.times.lastOrNull() }.maxOrNull()
    val all = history.filterKeys { liquidity.containsKey(it) }
    val eligible = all.filterKeys { (weights[it.removeSuffix(EX_PERP)] ?: 0.0) > 0.0 }
    println("  ${all.size} instruments priced for liquidity, ${eligible.size} collateral-eligible")
    println("  (${history.size - all.size} archived instruments dropped: no liquidity measure of any kind)")
    println()

    val ctx = ExContext(weights, liquidity, archiveEnd)
    val withFilter = arm("WITH FILTER (deployed)", eligible, ctx, EX_ACCOUNT, EX_PARTICIPATION)
    println()
    val without = arm("WITHOUT FILTER", all, ctx, EX_ACCOUNT, EX_PARTICIPATION)
    println()
    val observedOnly = all.filterKeys { observed.containsKey(it) }
    val observedEligible = observedOnly.filterKeys { (weights[it.removeSuffix(EX_PERP)] ?: 0.0) > 0.0 }
    criteria(
        withFilter = withFilter,
        without = without,
        observedFiltered = arm("", observedEligible, ctx, EX_ACCOUNT, EX_PARTICIPATION, quiet = true),
        observedWithout = arm("", observedOnly, ctx, EX_ACCOUNT, EX_PARTICIPATION, quiet = true),
        observedCount = observedOnly.size,
    )
    println()
    capacityCurve(eligible, all, ctx)
    println()
    participationSweep(eligible, all, ctx)
}

// ---------------------------------------------------------------------------------------------
// Liquidity
// ---------------------------------------------------------------------------------------------

/** Median daily traded notional per instrument, from the ~91 days the venue retains. */
private fun observedDailyNotional(
    client: CoinbaseInternationalPublicClient,
    symbols: List<String>,
): Map<String, Double> {
    val rows = runCatching { client.dailyVolumes(symbols) }.getOrElse { emptyList() }
    return rows.groupBy { it.instrument }
        .mapValues { (_, days) -> days.map { it.notional }.sorted()[days.size / 2] }
        .filterValues { it > 0.0 }
}

/**
 * Observed median where the venue still retains a daily series, otherwise `avg_30day_notional / 30`.
 *
 * The fallback is what makes the dead contracts visible at all: 111 of 113 delisted perps carry an
 * `avg_30day_notional` even though none of them has a daily series any more, and those contracts hold
 * most of the unfiltered arm's gross funding. Excluding them would put survivorship straight back in.
 */
private fun liquidityOf(
    instruments: List<CoinbaseInternationalPublicClient.Instrument>,
    observed: Map<String, Double>,
): Map<String, Double> =
    instruments.mapNotNull { instrument ->
        val daily =
            observed[instrument.symbol]
                ?: instrument.avgThirtyDayNotional?.takeIf { it > 0.0 }?.div(EX_DAYS_IN_30)
        daily?.let { instrument.symbol to it }
    }.toMap()

/** Whether the proxy can stand in for the observation, measured where both exist rather than assumed. */
private fun calibration(
    instruments: List<CoinbaseInternationalPublicClient.Instrument>,
    observed: Map<String, Double>,
) {
    val ratios =
        instruments.mapNotNull { instrument ->
            val seen = observed[instrument.symbol] ?: return@mapNotNull null
            val proxy =
                instrument.avgThirtyDayNotional?.takeIf { it > 0.0 }?.div(EX_DAYS_IN_30)
                    ?: return@mapNotNull null
            proxy / seen
        }.sorted()
    if (ratios.isEmpty()) return
    val at = { quantile: Double -> ratios[((ratios.size - 1) * quantile).toInt()] }
    val line =
        "  PROXY CALIBRATION (avg_30day_notional/30 over observed median), n=%d: " +
            "p10 %.2fx  median %.2fx  p90 %.2fx"
    println(line.format(ratios.size, at(EX_DECILE_LOW), at(EX_DECILE_MID), at(EX_DECILE_HIGH)))
    println("      above 1.00x the proxy flatters the instrument; the criterion-4 variant drops it entirely")
    println()
}

// ---------------------------------------------------------------------------------------------
// Replay
// ---------------------------------------------------------------------------------------------

private class ExContext(
    val weights: Map<String, Double>,
    val liquidity: Map<String, Double>,
    val archiveEnd: Instant?,
)

private class ExArm(
    val netTaker: Double,
    val netConservative: Double,
    val dollarsPerYear: Double,
    val medianFill: Double,
    val trips: Int,
    val cappedTrips: Int,
)

private class ExHold(
    val entryMark: Double,
    val notional: Double,
    val fill: Double,
    var earned: Double,
)

@Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList", "NestedBlockDepth")
private fun arm(
    label: String,
    universe: Map<String, FundingHistory>,
    ctx: ExContext,
    account: Double,
    participation: Double,
    quiet: Boolean = false,
): ExArm {
    if (universe.isEmpty()) return ExArm(0.0, 0.0, 0.0, 0.0, 0, 0)

    val levels = universe.mapValues { (_, s) -> s.times.zip(CarryRuleSimulator.trailingAnnualised(s)).toMap() }
    val rates = universe.mapValues { (_, s) -> s.times.zip(s.rates).toMap() }
    val marks = universe.mapValues { (_, s) -> s.times.zip(s.marks).toMap() }
    val ends = universe.mapValues { (_, s) -> s.times.lastOrNull() }
    val timeline = universe.values.flatMap { it.times }.distinct().sorted()

    val slot = account / EX_RULE.maxPositions
    val open = mutableMapOf<String, ExHold>()
    val fills = mutableListOf<Double>()
    var earned = 0.0
    var tripCostUnits = 0.0
    var riskCostDollars = 0.0
    var trips = 0
    var capped = 0

    timeline.forEach { time ->
        open.keys.toList().forEach { instrument ->
            val hold = open.getValue(instrument)
            val weight = ctx.weights[instrument.removeSuffix(EX_PERP)] ?: 0.0
            val mark = marks[instrument]?.get(time)
            val move = if (mark != null && hold.entryMark > 0.0) (mark - hold.entryMark) / hold.entryMark else 0.0

            val peak = 1.0 + move
            val available = 1.0 - (1.0 - weight) * peak + EX_BUFFER
            if (move > 0.0 && available < SpotHedgeCapital.DEFAULT_MAINTENANCE_MARGIN * peak) {
                earned += hold.earned
                riskCostDollars += EX_LIQ_PENALTY * hold.notional
                tripCostUnits += hold.notional
                open.remove(instrument)
                trips++
                return@forEach
            }
            if (ends[instrument] == time && ctx.archiveEnd != null && time < ctx.archiveEnd) {
                earned += hold.earned
                riskCostDollars += EX_DELIST_COST * hold.notional
                tripCostUnits += hold.notional
                open.remove(instrument)
                trips++
                return@forEach
            }
            val level = levels[instrument]?.get(time)
            if (level == null || verdict(level, CarryIntent.HOLDING, EX_RULE) == SignalVerdict.EXIT) {
                earned += hold.earned
                tripCostUnits += hold.notional
                open.remove(instrument)
                trips++
            } else {
                hold.earned += (rates[instrument]?.get(time) ?: 0.0) * hold.notional
            }
        }
        universe.keys.filterNot { it in open }
            .mapNotNull { instrument -> levels[instrument]?.get(time)?.let { instrument to it } }
            .filter { (_, level) -> verdict(level, null, EX_RULE, open.size) == SignalVerdict.ENTER }
            .sortedByDescending { it.second }
            .take(EX_RULE.maxPositions - open.size)
            .forEach { (instrument, _) ->
                val mark = marks[instrument]?.get(time) ?: return@forEach
                val weight = ctx.weights[instrument.removeSuffix(EX_PERP)] ?: 0.0
                val slotNotional = slot / SpotHedgeCapital.capitalDivisor(weight, EX_BUFFER)
                val ceiling = participation * (ctx.liquidity[instrument] ?: 0.0)
                val notional = minOf(slotNotional, ceiling)
                if (notional <= 0.0) return@forEach
                val fill = notional / slotNotional
                if (ceiling < slotNotional) capped++
                fills += fill
                open[instrument] = ExHold(mark, notional, fill, 0.0)
            }
    }

    val years = (timeline.size / EX_ANNUAL_HOURS).coerceAtLeast(EX_MIN_YEARS)
    val netDollars = earned - tripCostUnits * EX_ROUND_TRIP - riskCostDollars
    val consDollars = earned - tripCostUnits * EX_ROUND_TRIP_PENALISED - riskCostDollars
    val medianFill = if (fills.isEmpty()) 0.0 else fills.sorted()[fills.size / 2]

    if (!quiet) {
        val l1 = "      %d trips, %d of them size-capped by the market (%.0f%%)"
        val l2 = "      median fill .......... %.1f%% of what the slot could carry"
        val l3 = "      NET ON ACCOUNT ....... %+.2f%%/yr taker   %+.2f%%/yr conservative"
        val l4 = "      DOLLARS .............. %+,.2f/yr on a \$%,.0f account"
        val cappedShare = if (trips > 0) capped.toDouble() / trips * PCT_E else 0.0
        println("  $label — ${universe.size} instruments")
        println(l1.format(trips, capped, cappedShare))
        println(l2.format(medianFill * PCT_E))
        println(l3.format(netDollars / account / years * PCT_E, consDollars / account / years * PCT_E))
        println(l4.format(netDollars / years, account))
    }
    return ExArm(
        netTaker = netDollars / account / years,
        netConservative = consDollars / account / years,
        dollarsPerYear = netDollars / years,
        medianFill = medianFill,
        trips = trips,
        cappedTrips = capped,
    )
}

/** How much more the candidate earns per dollar of account, or NaN when the base earns nothing. */
private fun lift(
    base: ExArm,
    candidate: ExArm,
): Double = if (base.netTaker > 0.0) candidate.netTaker / base.netTaker - 1.0 else Double.NaN

/** Clears the pre-registered 30% bar, and is genuinely ahead rather than merely less negative. */
private val beatsBy = { base: ExArm, candidate: ExArm ->
    candidate.netTaker > base.netTaker && candidate.netTaker >= base.netTaker * (1.0 + EX_REQUIRED_LIFT)
}

// ---------------------------------------------------------------------------------------------
// Readout
// ---------------------------------------------------------------------------------------------

private fun criteria(
    withFilter: ExArm,
    without: ExArm,
    observedFiltered: ExArm,
    observedWithout: ExArm,
    observedCount: Int,
) {
    println("  ================ PRE-REGISTERED CRITERIA ================")
    val tick = { pass: Boolean -> if (pass) "PASS" else "FAIL" }
    val pctOrNa = { v: Double -> if (v.isNaN()) "n/a (filtered <= 0)" else "%+.1f%%".format(v * PCT_E) }

    val c1 = beatsBy(withFilter, without)
    val c2 = without.netConservative > 0.0
    val c3 = without.medianFill >= EX_REQUIRED_FILL
    val c4 = beatsBy(observedFiltered, observedWithout)

    val l1 = "    1  lift >= 30%% ............... %s   %s"
    val l2 = "    2  conservative positive ..... %+.2f%%/yr   %s"
    val l3 = "    3  median fill >= 50%% ........ %.1f%%   %s"
    val l4 = "    4  holds on observed only .... %s (n=%d)   %s"
    println(l1.format(pctOrNa(lift(withFilter, without)), tick(c1)))
    println(l2.format(without.netConservative * PCT_E, tick(c2)))
    println(l3.format(without.medianFill * PCT_E, tick(c3)))
    println(l4.format(pctOrNa(lift(observedFiltered, observedWithout)), observedCount, tick(c4)))
    println()
    val yes = "    RESULT: H0 REJECTED — the advantage survives at an account size worth operating."
    val no = "    RESULT: H0 STANDS — the advantage does not survive being sized."
    println(if (listOf(c1, c2, c3, c4).all { it }) yes else no)
}

/** Where the edge goes as the account grows and the same thin markets have to absorb more. */
private fun capacityCurve(
    eligible: Map<String, FundingHistory>,
    all: Map<String, FundingHistory>,
    ctx: ExContext,
) {
    println("  CAPACITY CURVE at ${fmtPct(EX_PARTICIPATION)} participation (reported, not a criterion)")
    val header = "      %-12s %-24s %-30s %s"
    println(header.format("account", "with filter", "without filter", "fill"))
    var ceiling: Double? = null
    EX_ACCOUNTS.forEach { account ->
        val a = arm("", eligible, ctx, account, EX_PARTICIPATION, quiet = true)
        val b = arm("", all, ctx, account, EX_PARTICIPATION, quiet = true)
        if (ceiling == null && b.netTaker < EX_USABLE_FLOOR) ceiling = account
        val row = "      %-12s %+9.2f%%/yr %11s  %+9.2f%%/yr %17s  %.0f%%"
        println(
            row.format(
                "$%,.0f".format(account),
                a.netTaker * PCT_E,
                "%+,.0f/yr".format(a.dollarsPerYear),
                b.netTaker * PCT_E,
                "%+,.0f/yr".format(b.dollarsPerYear),
                b.medianFill * PCT_E,
            ),
        )
    }
    println()
    val floor = fmtPct(EX_USABLE_FLOOR)
    val verdict =
        ceiling?.let {
            val size = "$%,.0f".format(it)
            "      The wider universe falls below $floor/yr once the account reaches $size."
        } ?: "      The wider universe stays above $floor/yr at every account size swept."
    println(verdict)
}

/** The participation rate is a heuristic, so it is swept rather than defended. */
private fun participationSweep(
    eligible: Map<String, FundingHistory>,
    all: Map<String, FundingHistory>,
    ctx: ExContext,
) {
    println("  PARTICIPATION SWEEP at the \$${EX_ACCOUNT.toInt()} anchor (reported, not a criterion)")
    println("      %-14s %-20s %-20s %s".format("take", "with filter", "without filter", "fill"))
    EX_PARTICIPATIONS.forEach { participation ->
        val a = arm("", eligible, ctx, EX_ACCOUNT, participation, quiet = true)
        val b = arm("", all, ctx, EX_ACCOUNT, participation, quiet = true)
        val row = "      %-14s %+9.2f%%/yr      %+9.2f%%/yr      %.0f%%"
        println(row.format(fmtPct(participation), a.netTaker * PCT_E, b.netTaker * PCT_E, b.medianFill * PCT_E))
    }
}

private fun fmtPct(v: Double) = "%.1f%%".format(v * PCT_E)

private const val EX_INPUT = "build/research/funding-history.jsonl"
private const val EX_PERP = "-PERP"
private const val EX_ANNUAL_HOURS = 8_760.0
private const val EX_MIN_YEARS = 1.0 / 365
private const val PCT_E = 100.0
private const val EX_DAYS_IN_30 = 30.0

/** Fixed account-size scenario for the research comparison. */
private const val EX_ACCOUNT = 10_000.0

/** Primary take: one percent of a day's traded notional. Swept because it cannot be derived. */
private const val EX_PARTICIPATION = 0.01

private const val EX_REQUIRED_LIFT = 0.30
private const val EX_REQUIRED_FILL = 0.50
private const val EX_USABLE_FLOOR = 0.05
private const val EX_BUFFER = 0.50
private const val EX_LIQ_PENALTY = 0.01
private const val EX_DELIST_COST = 0.001

/** Deciles reported for the proxy calibration. */
private const val EX_DECILE_LOW = 0.10
private const val EX_DECILE_MID = 0.50
private const val EX_DECILE_HIGH = 0.90

private const val EX_ACCOUNT_TOY = 1_000.0
private const val EX_ACCOUNT_LARGE = 100_000.0
private const val EX_ACCOUNT_INSTITUTIONAL = 1_000_000.0
private val EX_ACCOUNTS = listOf(EX_ACCOUNT_TOY, EX_ACCOUNT, EX_ACCOUNT_LARGE, EX_ACCOUNT_INSTITUTIONAL)

/** A tenth of the primary take, half of it, five times it, and a level nobody could actually work. */
private const val EX_TAKE_TENTH = 0.001
private const val EX_TAKE_HALF = 0.005
private const val EX_TAKE_FIVEFOLD = 0.05
private const val EX_TAKE_IMPLAUSIBLE = 0.25
private val EX_PARTICIPATIONS =
    listOf(EX_TAKE_TENTH, EX_TAKE_HALF, EX_PARTICIPATION, EX_TAKE_FIVEFOLD, EX_TAKE_IMPLAUSIBLE)

private const val EX_ROUND_TRIP = 2 * 0.0016 + 2 * 0.00030
private const val EX_ROUND_TRIP_PENALISED = EX_ROUND_TRIP + 0.005

private val EX_RULE =
    CarryConfig(
        enabled = true,
        live = false,
        entryAnnualised = 0.30,
        exitAnnualised = 0.0,
        positionUsd = 50.0,
        maxPositions = 3,
        dustUsd = 2.0,
    )
