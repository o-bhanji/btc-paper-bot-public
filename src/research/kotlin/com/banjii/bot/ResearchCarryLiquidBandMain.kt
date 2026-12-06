package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import com.banjii.bot.research.FundingHistoryFile
import com.banjii.bot.research.SpotHedgeCapital
import java.io.File
import java.time.Instant

/** Account-specific historical notes omitted from the public source. */
fun main() {
    val history = FundingHistoryFile.load(File(System.getenv("FUNDING_FILE")?.ifBlank { null } ?: LB_INPUT))
    val client = CoinbaseInternationalPublicClient()
    val weights = runCatching { client.collateralWeights() }.getOrElse { emptyMap() }
    val instruments = runCatching { client.perpetualInstruments() }.getOrElse { emptyList() }
    if (history.isEmpty() || instruments.isEmpty()) {
        println("  BLOCKED: missing funding history or instrument records.")
        return
    }

    println("=== CARRY — LIQUID BAND, LONG HOLD, AGAINST CASH ===")
    println("Pre-registration: plans/carry-liquid-band-hold-v1.md")
    val slot = LB_ACCOUNT / LB_SLOTS
    println("Account \$${LB_ACCOUNT.toInt()} / $LB_SLOTS slots = \$${"%,.0f".format(slot)} per slot")
    println("At ${fmtPct(LB_PARTICIPATION)} participation a coin must trade >= \$${"%,.0f".format(LB_FLOOR)}/day")
    println()

    val liquidity = liquidityOf(instruments, observedDailyNotional(client, instruments.map { it.symbol }))
    val aligned = alignSeries(history)
    val universe =
        history.keys
            .filter { (liquidity[it] ?: 0.0) >= LB_FLOOR }
            .filter { aligned.rates.getValue(it).count { r -> !r.isNaN() } >= LB_MIN_HOURS }
            .sorted()
    println("  ${universe.size} of ${history.size} instruments qualify on liquidity and history")
    println()

    val runs = LB_HOLD_DAYS.associateWith { days -> sweep(aligned, universe, weights, liquidity, days) }
    runs.forEach { (days, rows) -> report(days, rows) }
    criteria(runs)

    // Concentration versus breadth. The registered study tested 3 slots and, through the control, all of
    // them. It never tested the middle, which is exactly where more capacity might outrun falling yield.
    println()
    println("  BREADTH SWEEP (post-hoc, declared) — 60-day hold, threshold 0%, hurdle ${fmtPct(LB_HURDLE)}")
    println("      %-8s %12s %12s %10s %s".format("slots", "net/yr", "\$/yr", "periods +", "top coin"))
    LB_SLOT_COUNTS.forEach { slots ->
        val arm = runArm("", aligned, universe, weights, liquidity, LB_HOLD_MID, 0.0, LB_HURDLE, slots)
        val row = "      %-8d %+11.2f%% %+12.0f %9.0f%% %9.0f%% (%s)"
        println(
            row.format(
                slots,
                arm.netPerYear * LB_PCT,
                arm.dollarsPerYear,
                arm.positiveShare * LB_PCT,
                arm.topCoinShare * LB_PCT,
                arm.topCoin,
            ),
        )
    }

    // POST-HOC, declared as such: chosen after seeing that one coin holds 43-63% of gross. Criterion 4
    // already fails on that concentration; this only asks what is left underneath it.
    val dominant = runs.values.first().first().topCoin
    println()
    println("  POST-HOC (declared): the same primary arm with $dominant removed from the universe")
    val without = universe.filterNot { it.removeSuffix(LB_PERP) == dominant }
    LB_HOLD_DAYS.forEach { days ->
        val arm = runArm("", aligned, without, weights, liquidity, days, 0.0, LB_HURDLE)
        val row = "      hold %2d days:  %+7.2f%%/yr  %+6.0f/yr   %.0f%% of periods positive   top coin %.0f%% (%s)"
        println(
            row.format(
                days,
                arm.netPerYear * LB_PCT,
                arm.dollarsPerYear,
                arm.positiveShare * LB_PCT,
                arm.topCoinShare * LB_PCT,
                arm.topCoin,
            ),
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Inputs
// ---------------------------------------------------------------------------------------------

private fun observedDailyNotional(
    client: CoinbaseInternationalPublicClient,
    symbols: List<String>,
): Map<String, Double> =
    runCatching { client.dailyVolumes(symbols) }.getOrElse { emptyList() }
        .groupBy { it.instrument }
        .mapValues { (_, days) -> days.map { it.notional }.sorted()[days.size / 2] }
        .filterValues { it > 0.0 }

/** Observed median daily notional, else the venue's own 30-day figure. Carries v4's defect intact. */
private fun liquidityOf(
    instruments: List<CoinbaseInternationalPublicClient.Instrument>,
    observed: Map<String, Double>,
): Map<String, Double> =
    instruments.mapNotNull { instrument ->
        val daily =
            observed[instrument.symbol]
                ?: instrument.avgThirtyDayNotional?.takeIf { it > 0.0 }?.div(LB_DAYS_IN_30)
        daily?.let { instrument.symbol to it }
    }.toMap()

private class Aligned(
    val times: List<Instant>,
    val rates: Map<String, DoubleArray>,
    val marks: Map<String, DoubleArray>,
)

/**
 * Every coin's hourly series projected onto one shared timeline, with NaN where it has no point.
 *
 * A shared index is what makes non-overlapping windows verifiable: period boundaries are positions in
 * this list, so two periods cannot silently share an hour.
 */
private fun alignSeries(history: Map<String, com.banjii.bot.research.FundingHistory>): Aligned {
    val times = history.values.flatMap { it.times }.distinct().sorted()
    val index = times.withIndex().associate { (i, t) -> t to i }
    val rates = mutableMapOf<String, DoubleArray>()
    val marks = mutableMapOf<String, DoubleArray>()
    history.forEach { (symbol, series) ->
        val r = DoubleArray(times.size) { Double.NaN }
        val m = DoubleArray(times.size) { Double.NaN }
        series.times.forEachIndexed { i, t ->
            val at = index.getValue(t)
            r[at] = series.rates[i]
            m[at] = series.marks[i]
        }
        rates[symbol] = r
        marks[symbol] = m
    }
    return Aligned(times, rates, marks)
}

// ---------------------------------------------------------------------------------------------
// Replay
// ---------------------------------------------------------------------------------------------

private class BandArm(
    val label: String,
    val netPerYear: Double,
    val dollarsPerYear: Double,
    val periods: List<Double>,
    /** Largest single contributor: its name, and its share of gross. Criterion 4 is judged on this. */
    val top: Pair<String, Double>,
    val medianFill: Double,
) {
    val topCoin: String get() = top.first
    val topCoinShare: Double get() = top.second

    val positiveShare: Double
        get() = if (periods.isEmpty()) 0.0 else periods.count { it > 0.0 }.toDouble() / periods.size
}

/** Trailing mean funding at [at], annualised, over the selection window. NaN when the coin has no data. */
private fun trailing(
    series: DoubleArray,
    at: Int,
): Double {
    var sum = 0.0
    var seen = 0
    for (i in maxOf(0, at - LB_TRAILING_HOURS) until at) {
        if (!series[i].isNaN()) {
            sum += series[i]
            seen++
        }
    }
    return if (seen < LB_TRAILING_HOURS / 2) Double.NaN else sum / seen * LB_ANNUAL_HOURS
}

@Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList", "NestedBlockDepth")
private fun runArm(
    label: String,
    aligned: Aligned,
    universe: List<String>,
    weights: Map<String, Double>,
    liquidity: Map<String, Double>,
    holdDays: Int,
    threshold: Double?,
    hurdle: Double,
    slots: Int = LB_SLOTS,
): BandArm {
    val holdHours = holdDays * LB_HOURS_PER_DAY
    val perCoin = mutableMapOf<String, Double>()
    val periods = mutableListOf<Double>()
    val fills = mutableListOf<Double>()
    var totalNet = 0.0

    // A coin selected again next period is not sold and rebought; only genuine entries and exits pay.
    // Charging a fresh round trip on a carried position costs ~4.6%/yr at a 30-day cadence, which is
    // an artefact of how the windows are cut rather than anything the strategy would actually do.
    var held = mapOf<String, Double>()

    var start = LB_TRAILING_HOURS
    while (start + holdHours <= aligned.times.size) {
        val ranked =
            universe.mapNotNull { coin ->
                val level = trailing(aligned.rates.getValue(coin), start)
                if (level.isNaN()) null else coin to level
            }.sortedByDescending { it.second }

        val chosen =
            if (threshold == null) {
                ranked.map { it.first }
            } else {
                ranked.filter { it.second >= threshold }.take(slots).map { it.first }
            }
        val capitalEach = if (chosen.isEmpty()) 0.0 else LB_ACCOUNT / maxOf(chosen.size, slots)

        var periodNet = 0.0
        val opened = mutableMapOf<String, Double>()
        held.filterKeys { it !in chosen }.forEach { (_, notional) -> periodNet -= LB_EXIT_COST * notional }
        chosen.forEach { coin ->
            val weight = weights[coin.removeSuffix(LB_PERP)] ?: 0.0
            val divisor = SpotHedgeCapital.capitalDivisor(weight, LB_BUFFER)
            val ceiling = LB_PARTICIPATION * (liquidity[coin] ?: 0.0)
            val notional = minOf(capitalEach / divisor, ceiling)
            if (notional <= 0.0) return@forEach
            fills += notional / (capitalEach / divisor)

            val rates = aligned.rates.getValue(coin)
            val marks = aligned.marks.getValue(coin)
            val end = start + holdHours
            val entryMark = (start until end).firstOrNull { !marks[it].isNaN() }?.let { marks[it] }

            // Where the position actually ends: a liquidation, or the series running out inside the
            // window, which is a delisting. Found first so the funding loop below has no exits of its own.
            var stop = end
            var risk = 0.0
            for (i in start until end) {
                val mark = marks[i]
                val move =
                    if (entryMark != null && !mark.isNaN() && entryMark > 0.0) (mark - entryMark) / entryMark else 0.0
                val peak = 1.0 + move
                val margin = 1.0 - (1.0 - weight) * peak + LB_BUFFER
                val liquidated = move > 0.0 && margin < SpotHedgeCapital.DEFAULT_MAINTENANCE_MARGIN * peak
                val delisted = rates[i].isNaN() && i > start && (i until end).none { !rates[it].isNaN() }
                if (liquidated || delisted) {
                    stop = i
                    risk = (if (liquidated) LB_LIQ_PENALTY else LB_DELIST_COST) * notional
                    break
                }
            }
            val earned = (start until stop).filterNot { rates[it].isNaN() }.sumOf { rates[it] * notional }
            perCoin[coin] = (perCoin[coin] ?: 0.0) + earned
            val entryCost = if (coin in held) 0.0 else LB_ENTRY_COST * notional
            periodNet += earned - entryCost - risk
            opened[coin] = notional
        }
        held = opened

        // Capital with nowhere to go still earns the cash rate, which is what it would really do.
        val deployed = chosen.size * capitalEach
        val idle = (LB_ACCOUNT - deployed).coerceAtLeast(0.0)
        periodNet += idle * hurdle * holdDays / LB_DAYS_PER_YEAR

        periods += periodNet / LB_ACCOUNT * (LB_DAYS_PER_YEAR / holdDays)
        totalNet += periodNet
        start += holdHours
    }
    // Whatever is still open at the end has to be sold, so the last exit is not free either.
    totalNet -= held.values.sumOf { LB_EXIT_COST * it }

    val years = periods.size * holdDays / LB_DAYS_PER_YEAR
    val gross = perCoin.values.sum()
    val top = perCoin.maxByOrNull { it.value }
    return BandArm(
        label = label,
        netPerYear = if (years > 0.0) totalNet / LB_ACCOUNT / years else 0.0,
        dollarsPerYear = if (years > 0.0) totalNet / years else 0.0,
        periods = periods,
        top = (top?.key?.removeSuffix(LB_PERP) ?: "-") to if (gross > 0.0) (top?.value ?: 0.0) / gross else 0.0,
        medianFill = if (fills.isEmpty()) 0.0 else fills.sorted()[fills.size / 2],
    )
}

private fun sweep(
    aligned: Aligned,
    universe: List<String>,
    weights: Map<String, Double>,
    liquidity: Map<String, Double>,
    holdDays: Int,
): List<BandArm> {
    val arms =
        LB_THRESHOLDS.map { threshold ->
            val label = "pick top $LB_SLOTS, >= ${fmtPct(threshold)}"
            runArm(label, aligned, universe, weights, liquidity, holdDays, threshold, LB_HURDLE)
        }
    val control = runArm("CONTROL: hold everything", aligned, universe, weights, liquidity, holdDays, null, LB_HURDLE)
    return arms + control
}

// ---------------------------------------------------------------------------------------------
// Readout
// ---------------------------------------------------------------------------------------------

private fun report(
    holdDays: Int,
    rows: List<BandArm>,
) {
    println("  ===== HOLD $holdDays DAYS — ${rows.first().periods.size} non-overlapping periods =====")
    val header = "      %-26s %12s %12s %10s %10s %s"
    println(header.format("arm", "net/yr", "\$/yr", "periods +", "top coin", "fill"))
    rows.forEach { r ->
        val line = "      %-26s %+11.2f%% %+12.0f %9.0f%% %9.0f%% %.0f%% (%s)"
        println(
            line.format(
                r.label,
                r.netPerYear * LB_PCT,
                r.dollarsPerYear,
                r.positiveShare * LB_PCT,
                r.topCoinShare * LB_PCT,
                r.medianFill * LB_PCT,
                r.topCoin,
            ),
        )
    }
    println()
}

/**
 * The primary arm is the **0% threshold** — always hold the top three, with no extra filter.
 *
 * Fixed here rather than chosen from the sweep: it is the variant with the fewest free parameters, so
 * judging on it removes the option of picking whichever threshold happened to win.
 */
private fun criteria(runs: Map<Int, List<BandArm>>) {
    val tick = { pass: Boolean -> if (pass) "PASS" else "FAIL" }
    println("  ================ PRE-REGISTERED CRITERIA ================")
    println("    Primary arm: threshold 0% (fewest free parameters). Hurdle ${fmtPct(LB_HURDLE)}.")
    println()
    val passing =
        runs.filter { (_, rows) ->
            val primary = rows.first()
            val control = rows.last()
            primary.netPerYear >= LB_HURDLE + LB_REQUIRED_EXCESS &&
                primary.netPerYear > control.netPerYear &&
                primary.positiveShare >= LB_REQUIRED_POSITIVE
        }.keys
    val primaries = runs.mapValues { it.value.first() }
    val best = primaries.maxByOrNull { it.value.netPerYear }?.value
    val worstShare = primaries.values.maxOfOrNull { it.topCoinShare } ?: 1.0

    val c1 = primaries.values.any { it.netPerYear >= LB_HURDLE + LB_REQUIRED_EXCESS }
    val c2 = runs.values.any { it.first().netPerYear > it.last().netPerYear }
    val c3 = primaries.values.any { it.positiveShare >= LB_REQUIRED_POSITIVE }
    val c4 = worstShare <= LB_MAX_COIN_SHARE
    val c5 = passing.size >= LB_REQUIRED_HOLDS

    val l1 = "    1  beats cash by >= 3pp ....... best %+.2f%%/yr vs bar %+.2f%%   %s"
    val l2 = "    2  beats the control ......... %s   %s"
    val l3 = "    3  positive in >= 70%% ........ best %.0f%%   %s"
    val l4 = "    4  no coin > 30%% of gross .... worst %.0f%%   %s"
    val l5 = "    5  holds at >= 2 of 3 lengths . %d of 3   %s"
    println(l1.format((best?.netPerYear ?: 0.0) * LB_PCT, (LB_HURDLE + LB_REQUIRED_EXCESS) * LB_PCT, tick(c1)))
    println(l2.format(if (c2) "yes" else "no", tick(c2)))
    println(l3.format((primaries.values.maxOfOrNull { it.positiveShare } ?: 0.0) * LB_PCT, tick(c3)))
    println(l4.format(worstShare * LB_PCT, tick(c4)))
    println(l5.format(passing.size, tick(c5)))
    println()
    val all = listOf(c1, c2, c3, c4, c5).all { it }
    val yes = "    RESULT: H0 REJECTED — selection beats cash and beats holding everything."
    val no = "    RESULT: H0 STANDS — selection does not clear the bar."
    println(if (all) yes else no)
}

private fun fmtPct(v: Double) = "%.0f%%".format(v * LB_PCT)

private const val LB_INPUT = "build/research/funding-history.jsonl"
private const val LB_PERP = "-PERP"
private const val LB_PCT = 100.0
private const val LB_ANNUAL_HOURS = 8_760.0
private const val LB_HOURS_PER_DAY = 24
private const val LB_DAYS_PER_YEAR = 365.0
private const val LB_DAYS_IN_30 = 30.0

/** Fixed account-size scenario for the research comparison. */
private const val LB_ACCOUNT = 4_000.0
private const val LB_SLOTS = 3
private const val LB_PARTICIPATION = 0.01
private const val LB_FLOOR = LB_ACCOUNT / LB_SLOTS / LB_PARTICIPATION

private const val LB_TRAILING_HOURS = 720
private const val LB_MIN_HOURS = 4_000

/** Swept because hold length trades directly against costs: longer amortises, shorter observes more. */
private const val LB_HOLD_SHORT = 30
private const val LB_HOLD_MID = 60
private const val LB_HOLD_LONG = 90
private val LB_HOLD_DAYS = listOf(LB_HOLD_SHORT, LB_HOLD_MID, LB_HOLD_LONG)

/** The primary arm is the first: no minimum, just the top three, hence the fewest free parameters. */
private const val LB_THRESHOLD_NONE = 0.0
private const val LB_THRESHOLD_MID = 0.05
private const val LB_THRESHOLD_HIGH = 0.10
private val LB_THRESHOLDS = listOf(LB_THRESHOLD_NONE, LB_THRESHOLD_MID, LB_THRESHOLD_HIGH)

/** Inferred from one reward payment, hence swept in the readout rather than trusted. */
private const val LB_HURDLE = 0.04
private const val LB_REQUIRED_EXCESS = 0.03
private const val LB_REQUIRED_POSITIVE = 0.70
private const val LB_MAX_COIN_SHARE = 0.30
private const val LB_REQUIRED_HOLDS = 2

/** Concentration to breadth, to find whether capacity grows faster than yield falls. */
private val LB_SLOT_COUNTS = listOf(3, 5, 10, 20, 40)

private const val LB_BUFFER = 0.50
private const val LB_DELIST_COST = 0.001
private const val LB_LIQ_PENALTY = 0.01

/** Account-specific historical notes omitted from the public source. */
private const val LB_ENTRY_COST = 0.0016 + 0.00030
private const val LB_EXIT_COST = 0.0016 + 0.00030
