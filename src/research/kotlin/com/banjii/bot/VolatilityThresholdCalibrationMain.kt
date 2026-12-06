package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.model.Candle
import java.time.Instant

/**
 * Where each asset's 5-hour range actually sits, and therefore where its volatility threshold should.
 *
 * `EC_VOL_T` does not switch anything on or off. It places a **sensitive band** running from the
 * threshold to twice the threshold: at or below the threshold the score is 100, at or above double it
 * the score is 20, and it slides linearly between. So the threshold is only useful when the band
 * straddles where the asset actually trades.
 *
 * Rolled out fleet-wide at 1.0 on 2026-08-12 and immediately wrong for three of four assets. BTC had
 * run at 1.0 for a week and scored 100 on **87.3% of 1,028 evaluations** — a working discriminator.
 * ETH, SOL and XRP scored 100 on **0 of 80**: fully saturated, subtracting ~20 points from every
 * candidate rather than separating calm from stressed. The canary was never checked against the
 * assets it was generalised to, and BTC is the calmest of the four.
 *
 * This measures the distribution directly, per asset, using the live scorer's exact formula —
 * the 20-candle high-low range over the latest close — so the numbers are the ones the live scorer
 * sees, not an approximation of them.
 *
 * **Descriptive only.** It reports where a threshold would land, not whether it earns anything. The
 * quality claim behind this component is +0.09% per trade with t < 1, so a threshold matched to the
 * distribution is a correctness argument, not a profit one.
 *
 * Usage: SYMBOLS=BTCEUR,ETHEUR,SOLEUR,XRPEUR ./gradlew runVolatilityThresholdCalibration -PdaysBack=30
 */
fun main() {
    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireEnvValueOrFail("COINBASE_API_KEY"),
            rawSecret = requireEnvValueOrFail("COINBASE_API_SECRET"),
        )
    val symbols =
        (System.getenv("SYMBOLS")?.ifBlank { null } ?: "BTCEUR,ETHEUR,SOLEUR,XRPEUR")
            .split(",")
            .map { it.trim().uppercase() }
            .filter { it.isNotEmpty() }
    val daysBack = System.getenv("DAYS_BACK")?.toLongOrNull() ?: DEFAULT_DAYS_BACK
    val end = Instant.now()
    val start = end.minusSeconds(daysBack * SECONDS_PER_DAY)

    println("=== VOLATILITY THRESHOLD CALIBRATION ===")
    println("Window: $daysBack days   Granularity: $GRANULARITY")
    println("Formula: (high-low of $WINDOW_CANDLES candles) / close x 100")
    println()
    println(
        "  %-8s %7s %8s %8s %8s %8s %8s %9s %9s %9s".format(
            "symbol", "n", "p25", "p50", "p75", "p85", "p95", "calm@1.0", "calm@1.5", "calm@3.0",
        ),
    )

    val calibrations =
        symbols.mapNotNull { symbol ->
            val productId =
                productIdFor(symbol) ?: run {
                    println("  %-8s unsupported symbol".format(symbol))
                    return@mapNotNull null
                }
            val candles =
                runCatching { client.fetchCandlesBetween(productId, GRANULARITY, start, end) }
                    .getOrElse {
                        println("  %-8s FAILED — %s".format(symbol, it.message?.take(FAILURE_LIMIT)))
                        return@mapNotNull null
                    }
            val volatilities = rollingVolatility(candles)
            if (volatilities.size < MIN_OBSERVATIONS) {
                println("  %-8s only %d observations; too few".format(symbol, volatilities.size))
                return@mapNotNull null
            }
            val sorted = volatilities.sorted()
            println(
                "  %-8s %7d %8.3f %8.3f %8.3f %8.3f %8.3f %8.1f%% %8.1f%% %8.1f%%".format(
                    symbol,
                    sorted.size,
                    percentile(sorted, 0.25),
                    percentile(sorted, 0.50),
                    percentile(sorted, 0.75),
                    percentile(sorted, 0.85),
                    percentile(sorted, 0.95),
                    calmShare(sorted, 1.0) * PERCENT,
                    calmShare(sorted, 1.5) * PERCENT,
                    calmShare(sorted, 3.0) * PERCENT,
                ),
            )
            symbol to sorted
        }

    if (calibrations.isEmpty()) return

    println()
    println("--- threshold reproducing the validated shape ---")
    println("The rescale study validated a configuration that was ${"%.1f".format(TARGET_CALM_SHARE * PERCENT)}% calm.")
    println("Matching it per asset means the threshold sits at that asset's own percentile.")
    println()
    println("  %-8s %12s %14s %14s".format("symbol", "suggested", "band covers", "at that value"))
    calibrations.forEach { (symbol, sorted) ->
        val suggested = percentile(sorted, TARGET_CALM_SHARE)
        println(
            "  %-8s %12.2f %14s %13.1f%%".format(
                symbol,
                suggested,
                "%.2f–%.2f".format(suggested, suggested * BAND_MULTIPLE),
                calmShare(sorted, suggested) * PERCENT,
            ),
        )
    }
    println()
    println("'band covers' is the range over which the score slides 100 down to 20. A threshold is")
    println("only doing work when the asset's own distribution sits inside that band — which is why a")
    println("single fleet value cannot serve assets whose ranges differ by 2x.")
    println()
    println("Descriptive. Choosing to deploy any of these is a separate decision with its own evidence.")
}

/**
 * The live scorer's input, recomputed the same way: every bar sees the high-low range of the
 * [WINDOW_CANDLES] candles ending at it, over that bar's close.
 */
private fun rollingVolatility(candles: List<Candle>): List<Double> {
    val ordered = candles.sortedBy { it.closeTime }
    if (ordered.size < WINDOW_CANDLES) return emptyList()
    return ordered
        .windowed(WINDOW_CANDLES)
        .mapNotNull { window ->
            val close = window.last().close.toDouble()
            if (close <= 0.0) {
                return@mapNotNull null
            }
            val high = window.maxOf { it.high }.toDouble()
            val low = window.minOf { it.low }.toDouble()
            ((high - low) / close) * PERCENT
        }
}

private fun percentile(
    sorted: List<Double>,
    fraction: Double,
): Double {
    if (sorted.isEmpty()) return 0.0
    val index = ((sorted.size - 1) * fraction).toInt().coerceIn(0, sorted.size - 1)
    return sorted[index]
}

/** Share scoring a full 100 — that is, volatility at or below the threshold. */
private fun calmShare(
    sorted: List<Double>,
    threshold: Double,
): Double = sorted.count { it <= threshold }.toDouble() / sorted.size

private fun productIdFor(symbol: String): String? =
    when (symbol) {
        "BTCEUR" -> "BTC-PERP-INTX"
        "ETHEUR" -> "ETH-PERP-INTX"
        "SOLEUR" -> "SOL-PERP-INTX"
        "XRPEUR" -> "XRP-PERP-INTX"
        else -> null
    }

private fun requireEnvValueOrFail(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: error("Missing required environment variable: $name")

/** Mirrors `IndicatorCalculator.PERIOD`, whose companion is private. Twenty 15m candles: five hours. */
private val WINDOW_CANDLES = System.getenv("WINDOW")?.toIntOrNull() ?: 20

private const val DEFAULT_DAYS_BACK = 30L
private const val SECONDS_PER_DAY = 86_400L
private const val PERCENT = 100.0
private const val MIN_OBSERVATIONS = 100
private const val FAILURE_LIMIT = 200

/** Lets the same measurement be taken at another timeframe without a second tool. */
private val GRANULARITY: String = System.getenv("GRANULARITY")?.ifBlank { null } ?: "FIFTEEN_MINUTE"

/**
 * The calm share of the configuration the rescale study actually validated: it measured 41.8% of
 * rows scoring below 100 at threshold 1.0, so 58.2% calm.
 *
 * Deliberately **not** the 87.3% seen in BTC's live logs. That sample is conditioned on a signal
 * having been evaluated, and consecutive evaluations five minutes apart share 19 of their 20
 * candles, so it is neither unconditional nor independent. Overriding via TARGET_CALM is for
 * exploring, not for picking a number to ship.
 */
private val TARGET_CALM_SHARE = System.getenv("TARGET_CALM")?.toDoubleOrNull() ?: 0.582

/** The score slides from 100 to 20 between the threshold and this multiple of it. */
private const val BAND_MULTIPLE = 2.0
