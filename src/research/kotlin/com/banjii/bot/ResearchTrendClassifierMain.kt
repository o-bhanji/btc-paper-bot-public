package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.model.Candle
import com.banjii.bot.regime.TrendClassifier
import com.banjii.bot.regime.TrendState
import java.time.Duration
import java.time.Instant
import kotlin.math.sqrt

/**
 * Does [TrendClassifier] carry information the deployed detector does not?
 *
 * Step 2 of `plans/decision-layer-v2.md`. The acceptance criterion here is **not** the one that plan
 * originally stated. "No regime exceeds 70% of cycles" was a worthless bar: every candidate tested in
 * `plans/regime-detector-replacement-v1.md` already cleared it, and distribution was never the hard part.
 *
 * The bar that matters, and the one four earlier candidates failed:
 *
 * 1. **Usable distribution** — necessary, not sufficient.
 * 2. **Separation on non-overlapping windows.** Overlapping windows sampled every 15 minutes share
 *    fifteen sixteenths of their forward outcome and inflated t-statistics roughly fivefold in the prior
 *    study; `t=+7.41` became `t=+1.48` once corrected. TrendObservations here are spaced a full window apart.
 * 3. **Sign stability across a train/holdout split.** Every previous candidate's `TREND_DOWN` flipped
 *    sign between halves, including the deployed detector's. That is the finding to beat.
 *
 * Read-only. Loads candles, classifies, reports. Touches nothing live.
 *
 * Usage: SYMBOLS=BTCEUR,ETHEUR,SOLEUR,XRPEUR ./gradlew runResearchTrendClassifier
 */
fun main() {
    val symbols = (System.getenv("SYMBOLS")?.ifBlank { null } ?: TC_DEFAULT_SYMBOLS).split(",").map { it.trim() }
    val to = Instant.now()
    val from = to.minus(Duration.ofDays(TC_HISTORY_DAYS))

    println("=== TREND CLASSIFIER — DISTRIBUTION AND SEPARATION ===")
    println("Plan: plans/decision-layer-v2.md, step 2")
    println("Judged on separation and sign stability, NOT distribution — see the KDoc.")
    println()

    val series = symbols.associateWith { loadCandles(it, from, to) }.filterValues { it.size > TC_MIN_CANDLES }
    if (series.isEmpty()) {
        println("  BLOCKED: no candles. Set COINBASE_API_KEY and COINBASE_API_SECRET.")
        return
    }
    series.forEach { (symbol, candles) -> println("  $symbol: ${candles.size} candles") }
    println()

    val observations = series.values.flatMap { observe(it) }.sortedBy { it.index }
    inputScale(observations)

    // Derived from the TRAIN half alone, by a rule fixed before any outcome was read: the top quartile
    // of efficiency is "trending". The first run guessed 0.25 and caught one observation in 3,632,
    // because real efficiency at this horizon tops out at 0.256. A threshold has to come from the data
    // it will be applied to, and it must not come from the half used to judge it.
    val cut = observations.size / 2
    val train = observations.take(cut)
    val threshold = train.map { it.efficiency }.sorted()[((train.size - 1) * TC_P75).toInt()]
    println("  Efficiency threshold = %.4f — the train half's 75th percentile, holdout unseen".format(threshold))
    println()

    distribution(observations, threshold)
    separation(observations, cut, threshold)
}

/** The state an observation takes under a given efficiency bar. */
private fun stateOf(
    observation: TrendObservation,
    threshold: Double,
): TrendState =
    when {
        observation.efficiency < threshold -> TrendState.FLAT
        observation.driftPercent >= TrendClassifier.DEFAULT_BAND_PERCENT -> TrendState.UP
        observation.driftPercent <= -TrendClassifier.DEFAULT_BAND_PERCENT -> TrendState.DOWN
        else -> TrendState.FLAT
    }

private class TrendObservation(
    val state: TrendState,
    val forwardPercent: Double,
    val index: Int,
    val efficiency: Double,
    val driftPercent: Double,
)

/**
 * What the two inputs actually look like on real candles.
 *
 * Printed because the first run of this study used a threshold I had reasoned about but never measured,
 * and it put 100% of observations in one bucket — worse than the detector it was meant to replace. A
 * threshold on a quantity whose scale is unknown is a guess wearing a justification.
 */
private fun inputScale(observations: List<TrendObservation>) {
    val efficiency = observations.map { it.efficiency }.sorted()
    val drift = observations.map { kotlin.math.abs(it.driftPercent) }.sorted()

    fun at(
        values: List<Double>,
        q: Double,
    ) = values[((values.size - 1) * q).toInt()]

    println("  INPUT SCALE (what the thresholds are being set against)")
    val row = "      %-12s p10 %6.3f  p50 %6.3f  p75 %6.3f  p90 %6.3f  max %6.3f"
    listOf("efficiency" to efficiency, "|drift| %" to drift).forEach { (label, values) ->
        println(
            row.format(
                label,
                at(values, TC_P10),
                at(values, TC_P50),
                at(values, TC_P75),
                at(values, TC_P90),
                values.last(),
            ),
        )
    }
    println()
}

/**
 * One observation per forward window, so no two share an hour of outcome.
 *
 * The forward horizon and the spacing are the same number deliberately: anything closer reuses data and
 * manufactures significance.
 */
private fun observe(candles: List<Candle>): List<TrendObservation> {
    val classifier = TrendClassifier()
    val closes = candles.map { it.close.toDouble() }
    val out = mutableListOf<TrendObservation>()
    var i = TrendClassifier.DEFAULT_LOOKBACK_CANDLES
    while (i + TC_FORWARD_BARS < closes.size) {
        val reading = classifier.classify(candles.subList(0, i + 1))
        if (reading != null && closes[i] > 0.0) {
            val forward = (closes[i + TC_FORWARD_BARS] - closes[i]) / closes[i] * TC_PERCENT
            out += TrendObservation(reading.state, forward, i, reading.efficiency, reading.driftPercent)
        }
        i += TC_FORWARD_BARS
    }
    return out
}

private fun distribution(
    observations: List<TrendObservation>,
    threshold: Double,
) {
    println("  DISTRIBUTION over ${observations.size} non-overlapping observations")
    val total = observations.size.toDouble()
    TrendState.entries.forEach { state ->
        val n = observations.count { stateOf(it, threshold) == state }
        println("      %-6s %5d  %5.1f%%".format(state, n, n / total * TC_PERCENT))
    }
    val worst = TrendState.entries.maxOf { s -> observations.count { stateOf(it, threshold) == s } } / total
    println("      largest bucket %.1f%% — necessary but not sufficient".format(worst * TC_PERCENT))
    println()
}

/** Mean forward return per state, with the split that killed every previous candidate. */
private fun separation(
    observations: List<TrendObservation>,
    cut: Int,
    threshold: Double,
) {
    val train = observations.take(cut)
    val holdout = observations.drop(cut)

    println("  SEPARATION — mean forward move over $TC_FORWARD_BARS bars, by state")
    println("      %-6s %-22s %-22s %s".format("state", "train", "holdout", "sign"))
    var stable = true
    var anySignificant = false
    TrendState.entries.forEach { state ->
        val a = stats(train.filter { stateOf(it, threshold) == state }.map { it.forwardPercent })
        val b = stats(holdout.filter { stateOf(it, threshold) == state }.map { it.forwardPercent })
        val flips = a.first != 0.0 && b.first != 0.0 && (a.first > 0.0) != (b.first > 0.0)
        if (flips) stable = false
        if (kotlin.math.abs(b.second) >= TC_SIGNIFICANT) anySignificant = true
        val row = "      %-6s %+7.3f%% (t%+5.2f, n%4d) %+7.3f%% (t%+5.2f, n%4d) %s"
        println(
            row.format(
                state,
                a.first,
                a.second,
                a.third,
                b.first,
                b.second,
                b.third,
                if (flips) "FLIPS" else "holds",
            ),
        )
    }
    println()
    println("      sign stable across the split: ${if (stable) "YES" else "NO"}")
    println("      any holdout |t| >= $TC_SIGNIFICANT: ${if (anySignificant) "YES" else "NO"}")
    println()
    val verdict =
        if (stable && anySignificant) {
            "      PASSES the bar four earlier candidates failed. Treat as a first pass, not a result."
        } else {
            "      FAILS. Same outcome as every previous regime candidate."
        }
    println(verdict)
}

/** Mean, t-statistic and count. */
private fun stats(values: List<Double>): Triple<Double, Double, Int> {
    if (values.size < 2) return Triple(0.0, 0.0, values.size)
    val mean = values.average()
    val variance = values.sumOf { (it - mean) * (it - mean) } / (values.size - 1)
    val standardError = sqrt(variance / values.size)
    return Triple(mean, if (standardError > 0.0) mean / standardError else 0.0, values.size)
}

private fun loadCandles(
    symbol: String,
    from: Instant,
    to: Instant,
): List<Candle> {
    val apiKey = System.getenv("COINBASE_API_KEY")?.takeIf { it.isNotBlank() } ?: return emptyList()
    val apiSecret = System.getenv("COINBASE_API_SECRET")?.takeIf { it.isNotBlank() } ?: return emptyList()
    val productId =
        when (symbol.uppercase()) {
            "ETHEUR" -> "ETH-PERP-INTX"
            "SOLEUR" -> "SOL-PERP-INTX"
            "XRPEUR" -> "XRP-PERP-INTX"
            else -> "BTC-PERP-INTX"
        }
    return runCatching {
        CoinbaseReadOnlyClient(apiKey = apiKey, rawSecret = apiSecret)
            .fetchCandlesBetween(
                productId = productId,
                granularity = "FIFTEEN_MINUTE",
                startTime = from,
                endTime = to,
            )
    }.getOrElse {
        println("  $symbol candles skipped: ${it.message}")
        emptyList()
    }
}

private const val TC_DEFAULT_SYMBOLS = "BTCEUR,ETHEUR,SOLEUR,XRPEUR"
private const val TC_HISTORY_DAYS = 180L
private const val TC_MIN_CANDLES = 600
private const val TC_PERCENT = 100.0
private const val TC_SIGNIFICANT = 1.96
private const val TC_P10 = 0.10
private const val TC_P50 = 0.50
private const val TC_P75 = 0.75
private const val TC_P90 = 0.90

/** 16 fifteen-minute bars — four hours, the horizon the earlier studies registered. */
private const val TC_FORWARD_BARS = 16
