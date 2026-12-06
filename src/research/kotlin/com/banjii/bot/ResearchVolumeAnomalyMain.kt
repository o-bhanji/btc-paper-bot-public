package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.model.Candle
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.sqrt

/** Account-specific historical notes omitted from the public source. */
fun main() {
    val symbols = (System.getenv("SYMBOLS")?.ifBlank { null } ?: VA_SYMBOLS).split(",").map { it.trim() }
    val to = Instant.now()
    val from = to.minus(Duration.ofDays(VA_HISTORY_DAYS))

    println("=== VOLUME ANOMALY — CONTINUATION AND EXHAUSTION ===")
    println("Pre-registration: plans/volume-anomaly-signal-v1.md")
    println("Bar: ${VA_REQUIRED_GROSS}% gross per trade (2x the ${VA_ROUND_TRIP}% round trip). Horizon ${VA_HORIZON_BARS * 15}m.")
    println()

    val series = symbols.associateWith { loadVaCandles(it, from, to) }.filterValues { it.size > VA_MIN_CANDLES }
    if (series.isEmpty()) {
        println("  BLOCKED: no candles. Set COINBASE_API_KEY and COINBASE_API_SECRET.")
        return
    }
    series.forEach { (symbol, candles) -> println("  $symbol: ${candles.size} candles") }
    println()

    val observations = series.flatMap { (symbol, candles) -> observeVa(symbol, candles) }
    val cut = observations.size / 2
    println("  ${observations.size} bars evaluated, train/holdout split at $cut")
    println()

    listOf(
        "CONTINUATION — spike at session open, with the bar" to { o: VaBar -> o.continuationSignal },
        "EXHAUSTION — flush bar, against the bar" to { o: VaBar -> o.exhaustionSignal },
        "FADE (v2) — spike at session open, AGAINST the bar" to { o: VaBar -> o.fadeSignal },
        "CONTROL — every bar, unconditional" to { _: VaBar -> 0 },
    ).forEach { (label, selector) -> arm(label, observations, cut, selector) }
}

private class VaBar(
    val symbol: String,
    val at: Instant,
    val forwardPercent: Double,
    /** +1 long, -1 short, 0 no signal. */
    val continuationSignal: Int,
    val exhaustionSignal: Int,
    val fadeSignal: Int,
)

/**
 * One bar's trigger state and what happened next.
 *
 * Observations are spaced a full horizon apart per symbol, so no two share a forward window.
 */
@Suppress("LongMethod", "CyclomaticComplexMethod")
private fun observeVa(
    symbol: String,
    candles: List<Candle>,
): List<VaBar> {
    val closes = candles.map { it.close.toDouble() }
    val highs = candles.map { it.high.toDouble() }
    val lows = candles.map { it.low.toDouble() }
    val volumes = candles.map { it.volume.toDouble() }
    val out = mutableListOf<VaBar>()

    // Every bar is examined for a trigger. Spacing is applied later, to the bars that actually fire:
    // sampling first and testing second discarded seven eighths of the candidates before looking at
    // them, which is how the first run produced 18 observations and no answer.
    var i = VA_BASELINE_BARS
    while (i + VA_HORIZON_BARS < candles.size) {
        val at = Instant.ofEpochMilli(candles[i].closeTime)
        // Same fifteen-minute slot on each of the trailing 14 days, so the baseline carries the daily
        // shape rather than flattening it into the anomaly being looked for.
        val sameSlot =
            generateSequence(i - VA_BARS_PER_DAY) { it - VA_BARS_PER_DAY }
                .takeWhile { it >= 0 }
                .take(VA_BASELINE_DAYS)
                .map { volumes[it] }
                .toList()
        if (sameSlot.size < VA_BASELINE_DAYS) {
            i += 1
            continue
        }
        val mean = sameSlot.average()
        val sd = sqrt(sameSlot.sumOf { (it - mean) * (it - mean) } / sameSlot.size)
        val z = if (sd > 0.0) (volumes[i] - mean) / sd else 0.0

        val atr = (1..VA_ATR_BARS).map { highs[i - it] - lows[i - it] }.average()
        val range = highs[i] - lows[i]
        val closePosition = if (range > 0.0) (closes[i] - lows[i]) / range else VA_HALF

        val minutesIntoDay = at.atZone(ZoneOffset.UTC).let { it.hour * VA_MINUTES_PER_HOUR + it.minute }
        val inSession =
            VA_SESSION_OPENS.any { open -> minutesIntoDay >= open && minutesIntoDay < open + VA_SESSION_MINUTES }

        val forward = (closes[i + VA_HORIZON_BARS] - closes[i]) / closes[i] * VA_PCT
        val direction = if (closes[i] >= candles[i].open.toDouble()) 1 else -1

        val continuation = if (z >= VA_VOLUME_Z && inSession) direction else 0
        // v2: the same trigger, direction fixed opposite before running. plans/session-open-fade-v2.md
        val fade = if (z >= VA_VOLUME_Z && inSession) -direction else 0
        val exhaustion =
            when {
                z < VA_VOLUME_Z || range < VA_RANGE_ATR_MULTIPLE * atr -> 0
                closePosition <= VA_EXTREME_FRACTION -> 1
                closePosition >= 1.0 - VA_EXTREME_FRACTION -> -1
                else -> 0
            }
        out += VaBar(symbol, at, forward, continuation, exhaustion, fade)
        i += 1
    }
    return out
}

private fun arm(
    label: String,
    observations: List<VaBar>,
    cut: Int,
    selector: (VaBar) -> Int,
) {
    val signed = { bars: List<VaBar> ->
        bars.groupBy { it.symbol }.values.flatMap { perSymbol ->
            val kept = mutableListOf<Pair<VaBar, Double>>()
            var cutoffAt = Instant.MIN
            perSymbol.sortedBy { it.at }.forEach { bar ->
                val side = selector(bar)
                if (side != 0 && !bar.at.isBefore(cutoffAt)) {
                    kept += bar to bar.forwardPercent * side
                    cutoffAt = bar.at.plus(Duration.ofMinutes(VA_HORIZON_MINUTES))
                }
            }
            kept
        }
    }
    val trainPairs = signed(observations.take(cut))
    val holdPairs = signed(observations.drop(cut))
    // The control has no direction of its own, so it is scored as the raw forward move.
    val train = if (label.startsWith("CONTROL")) observations.take(cut).map { it.forwardPercent } else trainPairs.map { it.second }
    val hold = if (label.startsWith("CONTROL")) observations.drop(cut).map { it.forwardPercent } else holdPairs.map { it.second }

    val a = vaStats(train)
    val b = vaStats(hold)
    println("  $label")
    println("      train    n=%5d  gross %+.4f%%  t=%+5.2f".format(a.third, a.first, a.second))
    println("      holdout  n=%5d  gross %+.4f%%  t=%+5.2f  net %+.4f%%".format(b.third, b.first, b.second, b.first - VA_ROUND_TRIP))
    if (label.startsWith("CONTROL")) {
        println()
        return
    }
    // Consistency of sign, not sign itself: v1 asked whether an arm was positive on 3 of 4 assets, which
    // an arm that turns out negative fails by construction however consistent it is.
    val perAsset =
        holdPairs.groupBy { it.first.symbol }
            .filterValues { it.size >= VA_MIN_ASSET_ROWS }
            .mapValues { (_, rows) -> rows.map { it.second }.average() }
    val agreeing = perAsset.values.count { (it > 0.0) == (b.first > 0.0) }
    val consistency = if (perAsset.isEmpty()) 0.0 else agreeing.toDouble() / perAsset.size
    val powered = b.third >= VA_MIN_HOLDOUT
    val criteria =
        listOf(
            "gross >= ${VA_REQUIRED_GROSS}%" to (b.first >= VA_REQUIRED_GROSS),
            "sign stable" to (a.first != 0.0 && b.first != 0.0 && (a.first > 0.0) == (b.first > 0.0)),
            "|t| >= 1.96" to (abs(b.second) >= VA_SIGNIFICANT),
            "sign on >= 70% assets" to (consistency >= VA_REQUIRED_CONSISTENCY),
            "n >= $VA_MIN_HOLDOUT" to powered,
        )
    criteria.forEach { (name, pass) -> println("      %-22s %s".format(name, if (pass) "PASS" else "FAIL")) }
    val verdict = if (criteria.all { it.second }) "      ARM PASSES" else "      ARM FAILS"
    println(if (powered) verdict else "      UNDERPOWERED — reported, not judged")
    println()
}

/** Mean, t-statistic, count. */
private fun vaStats(values: List<Double>): Triple<Double, Double, Int> {
    if (values.size < 2) return Triple(0.0, 0.0, values.size)
    val mean = values.average()
    val variance = values.sumOf { (it - mean) * (it - mean) } / (values.size - 1)
    val standardError = sqrt(variance / values.size)
    return Triple(mean, if (standardError > 0.0) mean / standardError else 0.0, values.size)
}

private fun loadVaCandles(
    symbol: String,
    from: Instant,
    to: Instant,
): List<Candle> {
    val apiKey = System.getenv("COINBASE_API_KEY")?.takeIf { it.isNotBlank() } ?: return emptyList()
    val apiSecret = System.getenv("COINBASE_API_SECRET")?.takeIf { it.isNotBlank() } ?: return emptyList()
    // Any INTX perp, so the v2 universe can be arbitrary. The legacy EUR aliases are kept because
    // the v1 run and the deployed config both name the majors that way.
    val productId =
        when (val upper = symbol.uppercase()) {
            "BTCEUR" -> "BTC-PERP-INTX"
            "ETHEUR" -> "ETH-PERP-INTX"
            "SOLEUR" -> "SOL-PERP-INTX"
            "XRPEUR" -> "XRP-PERP-INTX"
            else -> "$upper-PERP-INTX"
        }
    return runCatching {
        CoinbaseReadOnlyClient(apiKey = apiKey, rawSecret = apiSecret)
            .fetchCandlesBetween(productId, "FIFTEEN_MINUTE", from, to)
    }.getOrElse {
        println("  $symbol candles skipped: ${it.message}")
        emptyList()
    }
}

private const val VA_SYMBOLS = "BTCEUR,ETHEUR,SOLEUR,XRPEUR"
private const val VA_HISTORY_DAYS = 180L
private const val VA_MIN_CANDLES = 2_000
private const val VA_PCT = 100.0
private const val VA_HALF = 0.5
private const val VA_MINUTES_PER_HOUR = 60
private const val VA_BARS_PER_DAY = 96
private const val VA_BASELINE_DAYS = 14
private const val VA_BASELINE_BARS = VA_BARS_PER_DAY * VA_BASELINE_DAYS
private const val VA_ATR_BARS = 96

/** Fixed in the pre-registration. */
private const val VA_HORIZON_BARS = 8
private const val VA_HORIZON_MINUTES = VA_HORIZON_BARS * 15L
private const val VA_VOLUME_Z = 2.5
private const val VA_RANGE_ATR_MULTIPLE = 3.0
private const val VA_EXTREME_FRACTION = 0.2
private const val VA_SESSION_MINUTES = 60
private val VA_SESSION_OPENS = listOf(0, 13 * 60 + 30)

private const val VA_ROUND_TRIP = 0.045
private const val VA_REQUIRED_GROSS = 0.09
private const val VA_SIGNIFICANT = 1.96
private const val VA_REQUIRED_CONSISTENCY = 0.70
private const val VA_MIN_ASSET_ROWS = 5
private const val VA_MIN_HOLDOUT = 100
