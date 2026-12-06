package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.model.Candle
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Does volatility at entry predict what the trade does?
 *
 * **Pre-registered 2026-08-13, before the first run.**
 *
 * - **H1:** entry volatility (the live scorer's 5-hour high-low range over close) is associated with
 *   realised net return as a percentage of notional.
 * - **Pass:** |t| >= 2.0 on the full sample **and** the same sign in both halves of history.
 * - **Fail:** anything else. Six findings in this project looked strong in-sample and died out of
 *   sample, so the holdout is the test, not a footnote to it.
 *
 * **Why it is worth asking again.** `EC_VOL_T` ran at 3.0 on ETH, SOL and XRP until 2026-08-12, where
 * the component scored a clean 100 on 96-98% of readings — effectively a constant. The earlier entry
 * study that found "nothing predicts" recorded two V2 components as constant, and this was one of
 * them. A constant cannot show predictive power whether or not the underlying quantity carries any,
 * so that result never actually tested volatility.
 *
 * **What makes this testable today rather than in three months.** The threshold only changes how the
 * measurement is *scored*. The measurement itself is a function of candles, which exist for the whole
 * history. So the threshold-free question — does the raw quantity relate to outcome — can be asked of
 * every historical trade right now. If the raw quantity carries nothing, no threshold can rescue it.
 *
 * Outcomes come from venue fills, never from our own records.
 *
 * Usage: SINCE=2026-01-01T00:00:00Z ./gradlew runResearchEntryVolatility
 */
fun main() {
    val since =
        System.getenv("SINCE")?.ifBlank { null }?.let(Instant::parse)
            ?: Instant.parse("2026-01-01T00:00:00Z")
    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireEnv("COINBASE_API_KEY"),
            rawSecret = requireEnv("COINBASE_API_SECRET"),
        )

    printHeader(since)
    val observations = mutableListOf<Observation>()
    PRODUCTS.forEach { (symbol, productId) ->
        val positions = closedPositions(client, productId, since)
        if (positions.isEmpty()) {
            println("  %-4s no closed positions".format(symbol))
            return@forEach
        }
        val candles =
            runCatching {
                client.fetchCandlesBetween(
                    productId = productId,
                    granularity = "FIFTEEN_MINUTE",
                    startTime = positions.minOf { it.openedAt }.minusSeconds(WARMUP_SECONDS),
                    endTime = positions.maxOf { it.closedAt },
                )
            }.getOrElse {
                println("  %-4s candles FAILED — %s".format(symbol, it.message?.take(FAILURE_CHARS)))
                return@forEach
            }
        val series = volatilitySeries(candles)
        val matched =
            positions.mapNotNull { position ->
                val notional = position.entryPrice * position.quantity
                if (notional <= 0.0) return@mapNotNull null
                volatilityAt(series, position.openedAt)?.let { volatility ->
                    Observation(symbol, position.openedAt, volatility, position.net / notional * PERCENT)
                }
            }
        println(
            "  %-4s %3d positions, %3d matched to a volatility reading"
                .format(symbol, positions.size, matched.size),
        )
        observations += matched
    }

    if (observations.size < MIN_SAMPLE) {
        println()
        println("Only ${observations.size} observations; below the $MIN_SAMPLE needed. No verdict.")
        return
    }

    println()
    report("FULL SAMPLE", observations)
    val ordered = observations.sortedBy { it.at }
    val half = ordered.size / 2
    val first = report("FIRST HALF", ordered.take(half))
    val second = report("SECOND HALF", ordered.drop(half))

    printVerdict(splitDifference(observations), first, second)
}

private fun printVerdict(
    full: Split,
    first: Split,
    second: Split,
) {
    val passes = abs(full.t) >= MIN_T && first.sign == second.sign && first.sign != 0
    println()
    println("=== VERDICT ===")
    println("full-sample |t| = %.2f (needs >= %.1f)".format(abs(full.t), MIN_T))
    println(
        "first half %+.4f%%, second half %+.4f%% — signs %s"
            .format(first.difference, second.difference, if (first.sign == second.sign) "MATCH" else "DIFFER"),
    )
    println(
        if (passes) {
            "PASS — volatility at entry is associated with outcome."
        } else {
            "FAIL — pre-registered criteria not met. Do not act on this."
        },
    )
}

private fun printHeader(since: Instant) {
    println("=== ENTRY VOLATILITY vs OUTCOME ===")
    println("Pre-registered: pass needs |t| >= $MIN_T on the full sample AND matching signs across halves.")
    println("Since: $since")
    println()
}

private fun report(
    label: String,
    observations: List<Observation>,
): Split {
    val split = splitDifference(observations)
    println("--- $label (n=${observations.size}) ---")
    println(
        "  low  volatility  n=%3d  mean vol %5.2f%%  net %+.4f%%"
            .format(split.lowCount, split.lowVolatility, split.lowMean),
    )
    println(
        "  high volatility  n=%3d  mean vol %5.2f%%  net %+.4f%%"
            .format(split.highCount, split.highVolatility, split.highMean),
    )
    println("  difference (low - high) %+.4f%%   t=%+.2f".format(split.difference, split.t))
    return split
}

/** Median split on volatility, and the difference in mean outcome between the halves. */
private fun splitDifference(observations: List<Observation>): Split {
    val ordered = observations.sortedBy { it.volatility }
    val half = ordered.size / 2
    val low = ordered.take(half)
    val high = ordered.drop(half)
    val lowMean = low.map { it.netPercent }.average()
    val highMean = high.map { it.netPercent }.average()
    val difference = lowMean - highMean
    val standardError =
        sqrt(variance(low.map { it.netPercent }) / low.size + variance(high.map { it.netPercent }) / high.size)
    return Split(
        lowCount = low.size,
        highCount = high.size,
        lowVolatility = low.map { it.volatility }.average(),
        highVolatility = high.map { it.volatility }.average(),
        lowMean = lowMean,
        highMean = highMean,
        difference = difference,
        t = if (standardError > 0.0) difference / standardError else 0.0,
    )
}

private fun variance(values: List<Double>): Double {
    if (values.size < 2) return 0.0
    val mean = values.average()
    return values.sumOf { (it - mean) * (it - mean) } / (values.size - 1)
}

private fun closedPositions(
    client: CoinbaseReadOnlyClient,
    productId: String,
    since: Instant,
): List<ClosedPosition> {
    val pages = runCatching { client.fetchAllHistoricalOrdersRaw(productId, since) }.getOrElse { return emptyList() }
    val mapper = jacksonObjectMapper()
    return reconstructPositions(pages.flatMap { parseFills(mapper.readTree(it)["orders"]) }.sortedBy { it.at })
}

/**
 * The live scorer's own formula, recomputed per bar: the high-low range of the trailing
 * [WINDOW_CANDLES] candles over that bar's close. Mirrors `VolatilityThresholdCalibrationMain`.
 */
private fun volatilitySeries(candles: List<Candle>): List<Pair<Instant, Double>> {
    val ordered = candles.sortedBy { it.closeTime }
    if (ordered.size < WINDOW_CANDLES) return emptyList()
    return ordered.windowed(WINDOW_CANDLES).mapNotNull { window ->
        val close = window.last().close.toDouble()
        if (close <= 0.0) return@mapNotNull null
        val high = window.maxOf { it.high }.toDouble()
        val low = window.minOf { it.low }.toDouble()
        Instant.ofEpochMilli(window.last().closeTime) to ((high - low) / close) * PERCENT
    }
}

/** The most recent reading at or before the entry — what the live scorer would have seen. */
private fun volatilityAt(
    series: List<Pair<Instant, Double>>,
    at: Instant,
): Double? = series.lastOrNull { !it.first.isAfter(at) }?.second

private data class Observation(
    val symbol: String,
    val at: Instant,
    val volatility: Double,
    val netPercent: Double,
)

private data class Split(
    val lowCount: Int,
    val highCount: Int,
    val lowVolatility: Double,
    val highVolatility: Double,
    val lowMean: Double,
    val highMean: Double,
    val difference: Double,
    val t: Double,
) {
    val sign: Int
        get() =
            when {
                difference > 0 -> 1
                difference < 0 -> -1
                else -> 0
            }
}

private fun requireEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("Missing required environment variable: $name")

private val PRODUCTS =
    listOf(
        "BTC" to "BTC-PERP-INTX",
        "ETH" to "ETH-PERP-INTX",
        "SOL" to "SOL-PERP-INTX",
        "XRP" to "XRP-PERP-INTX",
    )

/** Mirrors `IndicatorCalculator.PERIOD`. Twenty 15m candles: five hours. */
private const val WINDOW_CANDLES = 20

private const val WARMUP_SECONDS = 20L * 15L * 60L
private const val PERCENT = 100.0
private const val MIN_T = 2.0
private const val MIN_SAMPLE = 60
private const val FAILURE_CHARS = 200
