package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import com.banjii.bot.research.fundingCarryLeg
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.sqrt

/**
 * Tests whether funding carry, harvested cross-sectionally, survives the price drift against it.
 *
 * Every parameter below was fixed in `plans/funding-carry-cross-section-v1.md` **before** the data
 * finished downloading. The pass criteria are in that document; this file only produces the numbers.
 * Overriding a pre-committed constant via the environment prints a banner, because a quietly swept
 * parameter is how a null result becomes a false positive.
 *
 * Usage:
 *   ./gradlew runResearchFundingCarry
 */
fun main() {
    val inputPath = System.getenv("FUNDING_FILE")?.ifBlank { null } ?: DEFAULT_INPUT
    val settings = Settings.fromEnvironment()

    println("=== FUNDING CARRY CROSS-SECTION ===")
    println("Pre-registration: plans/funding-carry-cross-section-v1.md")
    settings.printDeviations()
    println()

    val series = loadSeries(File(inputPath))
    if (series.isEmpty()) {
        println("  No data at $inputPath — run runResearchFundingHistoryBackfill first.")
        return
    }
    println("  ${series.size} instruments loaded, ${series.values.sumOf { it.points.size }} points")

    val volumeFile = File(System.getenv("VOLUME_FILE")?.ifBlank { null } ?: DEFAULT_VOLUME_FILE)
    if (!volumeFile.exists()) {
        println("  WARNING: no $volumeFile — every rebalance falls back to the look-ahead universe.")
    }
    val screen = LiquidityScreen.load(volumeFile, settings.liquidTop)
    println()

    val rebalances = runBacktest(series, screen, settings)
    if (rebalances.isEmpty()) {
        println("  No rebalances produced — check history depth and the liquid set.")
        return
    }

    val train = rebalances.filter { it.at < settings.splitAt }
    val holdout = rebalances.filter { it.at >= settings.splitAt }
    reportPeriod("TRAIN   ", train)
    reportPeriod("HOLDOUT ", holdout)
    println()
    reportSegments(rebalances)
    println()
    reportTurnover(rebalances, settings)
    println()
    reportDecomposition(rebalances, train, holdout)
    println()
    reportConcentration(holdout)
    println()
    reportVolatility(holdout)
    println()
    reportVerdict(train, holdout)
}

// ---------------------------------------------------------------------------------------------
// Settings
// ---------------------------------------------------------------------------------------------

private class Settings(
    val legsPerSide: Int,
    val holdHours: Long,
    val liquidTop: Int,
    val splitAt: Instant,
) {
    val legCount get() = legsPerSide * 2

    fun printDeviations() {
        val deviations =
            buildList {
                if (legsPerSide != DEFAULT_LEGS_PER_SIDE) add("legsPerSide=$legsPerSide (registered $DEFAULT_LEGS_PER_SIDE)")
                if (holdHours != DEFAULT_HOLD_HOURS) add("holdHours=$holdHours (registered $DEFAULT_HOLD_HOURS)")
                if (liquidTop != DEFAULT_LIQUID_TOP) add("liquidTop=$liquidTop (registered $DEFAULT_LIQUID_TOP)")
            }
        if (deviations.isEmpty()) {
            println("  Running the pre-committed configuration.")
        } else {
            println("  *** DEVIATES FROM PRE-REGISTRATION — exploratory only, cannot decide pass/fail ***")
            deviations.forEach { println("      $it") }
        }
    }

    companion object {
        fun fromEnvironment() =
            Settings(
                legsPerSide = System.getenv("LEGS_PER_SIDE")?.toIntOrNull() ?: DEFAULT_LEGS_PER_SIDE,
                holdHours = System.getenv("HOLD_HOURS")?.toLongOrNull() ?: DEFAULT_HOLD_HOURS,
                liquidTop = System.getenv("LIQUID_TOP")?.toIntOrNull() ?: DEFAULT_LIQUID_TOP,
                splitAt = Instant.parse(DEFAULT_SPLIT_AT),
            )
    }
}

// ---------------------------------------------------------------------------------------------
// Data loading
// ---------------------------------------------------------------------------------------------

private data class Point(val fundingRate: Double, val markPrice: Double)

private class Series(val points: Map<Instant, Point>, val firstTime: Instant, val lastTime: Instant)

private fun loadSeries(file: File): Map<String, Series> {
    if (!file.exists()) return emptyMap()
    val raw = HashMap<String, HashMap<Instant, Point>>()
    file.forEachLine { line ->
        if (line.isBlank()) return@forEachLine
        val instrument = line.field("instrument") ?: return@forEachLine
        val eventTime = line.field("eventTime")?.let(Instant::parse) ?: return@forEachLine
        val funding = line.number("fundingRate") ?: return@forEachLine
        val mark = line.number("markPrice") ?: return@forEachLine
        raw.getOrPut(instrument) { HashMap() }[eventTime] = Point(funding, mark)
    }
    return raw.mapValues { (_, points) ->
        Series(points, points.keys.min(), points.keys.max())
    }
}

/** The rows are written by our own backfill with no nesting or escaping, so a full parser buys nothing. */
private fun String.field(name: String): String? {
    val marker = "\"$name\":\""
    val start = indexOf(marker).takeIf { it >= 0 }?.plus(marker.length) ?: return null
    val end = indexOf('"', start).takeIf { it >= 0 } ?: return null
    return substring(start, end)
}

private fun String.number(name: String): Double? {
    val marker = "\"$name\":"
    val start = indexOf(marker).takeIf { it >= 0 }?.plus(marker.length) ?: return null
    val end = indexOfFirst(start) { it == ',' || it == '}' }.takeIf { it >= 0 } ?: return null
    return substring(start, end).trim().toDoubleOrNull()
}

private inline fun String.indexOfFirst(
    from: Int,
    predicate: (Char) -> Boolean,
): Int {
    for (index in from until length) if (predicate(this[index])) return index
    return -1
}

/** Which liquidity rule chose the universe for a given rebalance. See Amendment 1 in the plan. */
private enum class Segment { CLEAN, LONG_SPAN }

/**
 * Picks the tradeable universe at a point in time.
 *
 * Where daily traded notional exists — the venue retains about 91 days — the universe is the top [top]
 * by trailing median notional using **strictly earlier** days, which is look-ahead-free. Before that
 * it falls back to the venue's current 30-day notional, which is the declared look-ahead, and the
 * rebalance is tagged so the two never get averaged together.
 */
private class LiquidityScreen(
    private val byDay: Map<Instant, Map<String, Double>>,
    private val staticSet: Set<String>,
    private val top: Int,
) {
    fun at(time: Instant): Pair<Set<String>, Segment> {
        val today = time.truncatedTo(ChronoUnit.DAYS)
        val window = (1L..LIQUIDITY_WINDOW_DAYS).mapNotNull { byDay[today.minus(it, ChronoUnit.DAYS)] }
        if (window.size < MIN_LIQUIDITY_DAYS) return staticSet to Segment.LONG_SPAN

        val observations = HashMap<String, MutableList<Double>>()
        window.forEach { day ->
            day.forEach { (instrument, notional) -> observations.getOrPut(instrument) { mutableListOf() } += notional }
        }
        val ranked =
            observations.filterValues { it.size >= MIN_LIQUIDITY_DAYS }
                .mapValues { (_, values) -> values.sorted()[values.size / 2] }
                .entries.sortedByDescending { it.value }
                .take(top)
                .map { it.key }
                .toSet()
        return if (ranked.size < top) staticSet to Segment.LONG_SPAN else ranked to Segment.CLEAN
    }

    companion object {
        fun load(
            volumeFile: File,
            top: Int,
        ): LiquidityScreen {
            val byDay = HashMap<Instant, HashMap<String, Double>>()
            if (volumeFile.exists()) {
                volumeFile.forEachLine { line ->
                    if (line.isBlank()) return@forEachLine
                    val instrument = line.field("instrument") ?: return@forEachLine
                    val day = line.field("day")?.let(Instant::parse) ?: return@forEachLine
                    val notional = line.number("notional") ?: return@forEachLine
                    byDay.getOrPut(day) { HashMap() }[instrument] = notional
                }
            }
            return LiquidityScreen(byDay, staticUniverse(top), top)
        }

        /** The fallback, from the venue's own rolling 30-day notional. Public — no credentials needed. */
        private fun staticUniverse(top: Int): Set<String> =
            runCatching { CoinbaseInternationalPublicClient().perpetualInstruments() }
                .getOrElse { emptyList() }
                .mapNotNull { instrument -> instrument.avgThirtyDayNotional?.let { instrument.symbol to it } }
                .sortedByDescending { it.second }
                .take(top)
                .map { it.first }
                .toSet()
    }
}

// ---------------------------------------------------------------------------------------------
// Backtest
// ---------------------------------------------------------------------------------------------

private data class Leg(
    val instrument: String,
    val isShort: Boolean,
    val carry: Double,
    val price: Double,
    val realisedVolatility: Double,
)

private class Rebalance(
    val at: Instant,
    val legs: List<Leg>,
    /** Legs opened or closed at this rebalance. The fee argument lives or dies on this number. */
    val transactions: Int,
    val legCount: Int,
    val segment: Segment,
) {
    val carry get() = legs.sumOf { it.carry } / legCount
    val price get() = legs.sumOf { it.price } / legCount
    val gross get() = carry + price

    /** Fraction of the basket re-traded: 1.0 would mean churning every position every day. */
    val turnover get() = transactions.toDouble() / legCount

    fun feeAt(rate: Double) = rate * turnover

    fun netAt(rate: Double) = gross - feeAt(rate)

    val fee get() = feeAt(MEASURED_FEE_PER_TRANSACTION)
    val net get() = netAt(MEASURED_FEE_PER_TRANSACTION)
}

private fun runBacktest(
    series: Map<String, Series>,
    screen: LiquidityScreen,
    settings: Settings,
): List<Rebalance> {
    if (series.isEmpty()) return emptyList()
    val start = series.values.minOf { it.firstTime }.plus(MIN_HISTORY_DAYS, ChronoUnit.DAYS)
    val end = series.values.maxOf { it.lastTime }
    val rebalances = mutableListOf<Rebalance>()
    var previous = emptyMap<String, Boolean>()

    var at = start
    while (at.plus(settings.holdHours, ChronoUnit.HOURS) <= end) {
        val (universe, segment) = screen.at(at)
        val ranked =
            series.filterKeys { it in universe }
                .mapNotNull { (instrument, candidate) -> candidate.signalAt(at)?.let { instrument to it } }
                .sortedBy { it.second }

        if (ranked.size < settings.legCount) {
            at = at.plus(settings.holdHours, ChronoUnit.HOURS)
            continue
        }

        val longs = ranked.take(settings.legsPerSide).map { it.first }
        val shorts = ranked.takeLast(settings.legsPerSide).map { it.first }
        val basket = longs.associateWith { false } + shorts.associateWith { true }
        val legs =
            basket.mapNotNull { (instrument, isShort) ->
                series.getValue(instrument).legAt(instrument, at, isShort, settings)
            }
        if (legs.size < settings.legCount) {
            at = at.plus(settings.holdHours, ChronoUnit.HOURS)
            continue
        }

        rebalances += Rebalance(at, legs, turnoverTransactions(previous, basket), settings.legCount, segment)
        previous = basket
        at = at.plus(settings.holdHours, ChronoUnit.HOURS)
    }
    return rebalances
}

/**
 * Trailing mean funding, requiring every hourly point in the window and enough history behind it.
 *
 * The signal window is a separate constant from the hold even though both are 24h: they answer
 * different questions, and collapsing them would silently couple the two if either ever moves.
 */
private fun Series.signalAt(at: Instant): Double? {
    if (firstTime > at.minus(MIN_HISTORY_DAYS, ChronoUnit.DAYS)) return null
    var total = 0.0
    for (hour in 0 until SIGNAL_HOURS) {
        val point = points[at.minus(hour, ChronoUnit.HOURS)] ?: return null
        total += point.fundingRate
    }
    return total / SIGNAL_HOURS
}

/**
 * One leg's realised carry, price move and realised volatility over the hold.
 *
 * The carry/price signs come from [fundingCarryLeg], which is unit-tested; this function only walks
 * the window and hands it the totals.
 */
private fun Series.legAt(
    instrument: String,
    at: Instant,
    isShort: Boolean,
    settings: Settings,
): Leg? {
    val entry = points[at] ?: return null
    val exit = points[at.plus(settings.holdHours, ChronoUnit.HOURS)] ?: return null

    var fundingSum = 0.0
    val hourlyReturns = mutableListOf<Double>()
    var previousMark = entry.markPrice
    for (hour in 1..settings.holdHours) {
        val point = points[at.plus(hour, ChronoUnit.HOURS)] ?: return null
        fundingSum += point.fundingRate
        if (previousMark > 0.0) hourlyReturns += point.markPrice / previousMark - 1.0
        previousMark = point.markPrice
    }

    val computed =
        fundingCarryLeg(
            instrument = instrument,
            isShort = isShort,
            fundingSum = fundingSum,
            entryMark = entry.markPrice,
            exitMark = exit.markPrice,
        ) ?: return null
    return Leg(
        instrument = computed.instrument,
        isShort = computed.isShort,
        carry = computed.carry,
        price = computed.price,
        realisedVolatility = hourlyReturns.standardDeviation(),
    )
}

/**
 * Legs actually re-traded at this rebalance.
 *
 * A position already held on the same side is not touched, so it costs nothing. This is the crux of
 * the "churning the whole book daily" objection: whether it is true is an empirical property of how
 * persistent funding rankings are, and it is measured here rather than assumed.
 */
private fun turnoverTransactions(
    previous: Map<String, Boolean>,
    basket: Map<String, Boolean>,
): Int {
    val closed = previous.count { (instrument, isShort) -> basket[instrument] != isShort }
    val opened = basket.count { (instrument, isShort) -> previous[instrument] != isShort }
    return closed + opened
}

// ---------------------------------------------------------------------------------------------
// Reporting
// ---------------------------------------------------------------------------------------------

private fun reportPeriod(
    label: String,
    rebalances: List<Rebalance>,
) {
    if (rebalances.isEmpty()) {
        println("  $label no observations")
        return
    }
    val net = rebalances.map { it.net }
    println(
        "  %s n=%3d  net/rebalance %+.4f%%  t=%+.2f  cumulative %+.2f%%".format(
            label,
            net.size,
            net.average() * PERCENT,
            net.tStatistic(),
            net.sum() * PERCENT,
        ),
    )
}

/**
 * The look-ahead-free segment against the biased one.
 *
 * Reported separately and never averaged: if they disagree, the look-ahead was producing the result
 * and the long span is discarded. The clean segment sits inside the holdout, so it is a bias check on
 * the same period rather than independent evidence.
 */
private fun reportSegments(rebalances: List<Rebalance>) {
    println("  LIQUIDITY SEGMENTS")
    Segment.entries.forEach { segment ->
        val rows = rebalances.filter { it.segment == segment }
        if (rows.isEmpty()) {
            println("    %-10s no rebalances".format(segment.name))
            return@forEach
        }
        val net = rows.map { it.net }
        val label = if (segment == Segment.CLEAN) "point-in-time volume" else "current 30d notional (look-ahead)"
        println(
            "    %-10s n=%3d  net %+.4f%%  t=%+.2f  %s -> %s  [%s]".format(
                segment.name,
                net.size,
                net.average() * PERCENT,
                net.tStatistic(),
                rows.first().at.toString().take(REBALANCE_DATE_CHARS),
                rows.last().at.toString().take(REBALANCE_DATE_CHARS),
                label,
            ),
        )
    }
}

private fun reportDecomposition(
    all: List<Rebalance>,
    train: List<Rebalance>,
    holdout: List<Rebalance>,
) {
    println("  DECOMPOSITION (percent per 24h rebalance)")
    println("    %-10s %10s %10s %10s %10s".format("period", "carry", "price", "fees", "net"))
    listOf("full" to all, "train" to train, "holdout" to holdout).forEach { (label, rows) ->
        if (rows.isEmpty()) return@forEach
        println(
            "    %-10s %+9.4f%% %+9.4f%% %+9.4f%% %+9.4f%%".format(
                label,
                rows.map { it.carry }.average() * PERCENT,
                rows.map { it.price }.average() * PERCENT,
                -rows.map { it.fee }.average() * PERCENT,
                rows.map { it.net }.average() * PERCENT,
            ),
        )
    }
}

/**
 * Turnover and fee sensitivity.
 *
 * The standard objection to a 24h-rotating basket is that it churns the entire book every day and dies
 * of fees — at 100% turnover that is 0.06% daily, roughly 22% a year at our measured rate. Whether it
 * actually churns depends on how persistent funding rankings are, which is measured, not assumed.
 */
private fun reportTurnover(
    rebalances: List<Rebalance>,
    settings: Settings,
) {
    if (rebalances.isEmpty()) return
    val turnover = rebalances.map { it.turnover }
    val rebalancesPerYear = ANNUAL_HOURS / settings.holdHours
    println("  TURNOVER AND FEE SENSITIVITY")
    println(
        "    basket re-traded per rebalance: %.1f%% (%.1f of %d legs)".format(
            turnover.average() * PERCENT,
            turnover.average() * settings.legCount,
            settings.legCount,
        ),
    )
    println("    %-34s %12s %12s".format("fee assumption", "net/rebal", "annualised"))
    listOf(
        "measured, 399 real fills 0.0299%" to MEASURED_FEE_PER_TRANSACTION,
        "plan's original estimate 0.045%" to REGISTERED_FEE_PER_TRANSACTION,
        "pessimistic 0.06%" to PESSIMISTIC_FEE_PER_TRANSACTION,
    ).forEach { (label, rate) ->
        val net = rebalances.map { it.netAt(rate) }
        println(
            "    %-34s %+11.4f%% %+11.2f%%".format(
                label,
                net.average() * PERCENT,
                net.average() * rebalancesPerYear * PERCENT,
            ),
        )
    }
}

private fun reportConcentration(holdout: List<Rebalance>) {
    if (holdout.isEmpty()) return
    val contribution =
        holdout.flatMap { it.legs }.groupBy { it.instrument }
            .mapValues { (_, legs) -> legs.sumOf { it.carry + it.price } }
    val largest = contribution.maxByOrNull { it.value } ?: return
    val withoutLargest =
        holdout.mapNotNull { rebalance ->
            val kept = rebalance.legs.filter { it.instrument != largest.key }
            if (kept.isEmpty()) null else kept.sumOf { it.carry + it.price } / kept.size - rebalance.fee
        }
    println("  CONCENTRATION (holdout)")
    println("    largest contributor: ${largest.key} (${"%+.2f%%".format(largest.value * PERCENT)} total)")
    println(
        "    net excluding it: %+.4f%% per rebalance, t=%+.2f".format(
            withoutLargest.average() * PERCENT,
            withoutLargest.tStatistic(),
        ),
    )
    val appearances = holdout.flatMap { it.legs }.groupingBy { it.instrument }.eachCount()
    val headline = appearances.entries.sortedByDescending { it.value }.take(TOP_INSTRUMENTS)
    println("    most frequent legs: " + headline.joinToString { "${it.key}=${it.value}" })
}

private fun reportVolatility(holdout: List<Rebalance>) {
    if (holdout.isEmpty()) return
    val legs = holdout.flatMap { it.legs }
    val shorts = legs.filter { it.isShort }.map { it.realisedVolatility }
    val longs = legs.filterNot { it.isShort }.map { it.realisedVolatility }
    println("  VOLATILITY OF THE SELECTED NAMES (hourly, holdout)")
    println("    high funders (short leg): %.4f%%".format(shorts.average() * PERCENT))
    println("    low funders  (long leg):  %.4f%%".format(longs.average() * PERCENT))
    println("    Carry that lives only in the violent names does not survive position sizing.")
}

private fun reportVerdict(
    train: List<Rebalance>,
    holdout: List<Rebalance>,
) {
    if (train.isEmpty() || holdout.isEmpty()) {
        println("  VERDICT: insufficient observations in one period.")
        return
    }
    val holdoutNet = holdout.map { it.net }
    val positive = holdoutNet.average() > 0.0
    val significant = holdoutNet.tStatistic() > MIN_T_STATISTIC
    val signsAgree = train.map { it.net }.average() > 0.0 == positive
    println("  VERDICT AGAINST THE PRE-REGISTERED CRITERIA")
    println("    1. holdout mean positive .......... ${positive.mark()}")
    println("    2. holdout t > 2.0 ................ ${significant.mark()}")
    println("    3. train and holdout signs agree .. ${signsAgree.mark()}")
    println("    4. survives dropping the top name . see CONCENTRATION above")
    println()
    println(
        if (positive && significant && signsAgree) {
            "    Criteria 1-3 pass. Confirm 4, then a point-in-time liquidity re-run is required " +
                "before any capital moves."
        } else {
            "    FAILED. Per the plan: no re-cut, no sub-period search, no directionally-encouraging."
        },
    )
}

private fun Boolean.mark() = if (this) "PASS" else "FAIL"

private fun List<Double>.standardDeviation(): Double {
    if (size < 2) return 0.0
    val mean = average()
    return sqrt(sumOf { (it - mean) * (it - mean) } / (size - 1))
}

private fun List<Double>.tStatistic(): Double {
    val deviation = standardDeviation()
    if (deviation <= 0.0) return 0.0
    return average() / (deviation / sqrt(size.toDouble()))
}

private const val DEFAULT_INPUT = "build/research/funding-history.jsonl"
private const val DEFAULT_LEGS_PER_SIDE = 5
private const val DEFAULT_HOLD_HOURS = 24L
private const val DEFAULT_LIQUID_TOP = 25

/** Account-specific historical notes omitted from the public source. */
private const val MEASURED_FEE_PER_TRANSACTION = 0.0002989

/** The plan's original book estimate, and a common third-party assumption, kept for sensitivity. */
private const val REGISTERED_FEE_PER_TRANSACTION = 0.00045
private const val PESSIMISTIC_FEE_PER_TRANSACTION = 0.0006
private const val DEFAULT_SPLIT_AT = "2026-04-15T00:00:00Z"
private const val SIGNAL_HOURS = 24L
private const val MIN_HISTORY_DAYS = 30L
private const val ANNUAL_HOURS = 8_760.0
private const val REBALANCE_DATE_CHARS = 10
private const val LIQUIDITY_WINDOW_DAYS = 7L
private const val MIN_LIQUIDITY_DAYS = 4
private const val DEFAULT_VOLUME_FILE = "build/research/daily-volume.jsonl"
private const val MIN_T_STATISTIC = 2.0
private const val PERCENT = 100.0
private const val TOP_INSTRUMENTS = 6
