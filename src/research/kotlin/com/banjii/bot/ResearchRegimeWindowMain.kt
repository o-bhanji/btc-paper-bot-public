package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.model.Candle
import java.time.Duration
import java.time.Instant

/**
 * What can the regime detector actually see, and what would a wider window see instead?
 *
 * The deployed detector is four lines:
 * ```
 * volatilityPercent > 3.0    -> HIGH_VOLATILITY
 * close > sma20 * 1.01       -> TREND_UP
 * close < sma20 * 0.99       -> TREND_DOWN
 * else                       -> RANGE
 * ```
 * `sma20` is 20 candles at 15m — **five hours**. So `TREND_DOWN` means "price is more than 1% below
 * its own five-hour average", which is a short-term deviation, not a trend. A market can fall for
 * three straight weeks while sitting inside ±1% of its five-hour mean the whole way down.
 *
 * That single fact is the suspected root cause of four separately-catalogued findings: `RANGE` fires
 * 96.2% of the time, `TREND_DOWN` has fired 8 times ever, the trend-stability scorer's trend term is
 * 0 on 99.19% of cycles, and none of the entry-scoring inputs predict anything. All of them are
 * functions of the same five hours.
 *
 * **This report is deliberately descriptive, not predictive.** It does not ask whether a wider
 * window would have made money — every forward-looking entry study run on this system has failed,
 * and one more would prove nothing. It asks three narrower questions that can be answered from the
 * candles alone:
 *
 *  1. **Distribution.** Does a wider window still collapse to `RANGE`, or does it separate states?
 *  2. **Validity.** When a variant says `TREND_DOWN`, had the market in fact been falling? Measured
 *     on the *trailing* move, so no forward information enters. A label that does not describe the
 *     recent past is not a regime label, whatever it is called.
 *  3. **Consequence.** Regime maps to a target exposure. How often, and by how much, would the
 *     target have differed? This is where regime actually acts on the system, and exposure timing is
 *     where this system's returns have demonstrably come from.
 *
 * Every variant is evaluated walk-forward using only candles at or before the bar being classified.
 *
 * Usage: SYMBOLS=BTCEUR,ETHEUR,SOLEUR,XRPEUR ./gradlew runResearchRegimeWindow -PfromTimestamp=2026-05-01T00:00:00Z
 */
object ResearchRegimeWindowMain {
    enum class Regime { HIGH_VOLATILITY, TREND_UP, TREND_DOWN, RANGE }

    /**
     * @param window candles in the moving average.
     * @param useSlope true measures whether the average itself is moving; false measures how far
     *   price sits from it, which is what the deployed detector does.
     * @param volatilityPreempt whether the 5-hour volatility rule fires first, as it does today.
     */
    data class Variant(
        val label: String,
        val window: Int,
        val useSlope: Boolean,
        val volatilityPreempt: Boolean = true,
    ) {
        val hours: Int get() = window * MINUTES_PER_CANDLE / MINUTES_PER_HOUR
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val symbols =
            (System.getenv("SYMBOLS") ?: "BTCEUR,ETHEUR,SOLEUR,XRPEUR")
                .split(",").map { it.trim() }.filter { it.isNotBlank() }
        val from =
            Instant.parse(
                System.getProperty("fromTimestamp")
                    ?: System.getenv("FROM_TIMESTAMP")
                    ?: DEFAULT_FROM,
            )

        println("=== WHAT CAN THE REGIME DETECTOR SEE? ===")
        println("Deployed rule uses a 20-candle mean at 15m — five hours. Variants widen the window")
        println("and add a slope term. Walk-forward, descriptive only; no forward returns are used.")
        println("From $from")
        println()

        val series = symbols.associateWith { loadCandles(it, from) }.filterValues { it.size > MIN_CANDLES }
        if (series.isEmpty()) {
            println("No candles loaded. Set COINBASE_API_KEY and COINBASE_API_SECRET.")
            return
        }
        series.forEach { (symbol, candles) -> println("  $symbol: ${candles.size} candles") }
        println()

        val classified = series.mapValues { (_, candles) -> VARIANTS.associateWith { classify(candles, it) } }

        printDistribution(classified)
        printTrailingValidity(series, classified)
        printExposureDivergence(classified)
    }

    /** Shared with `ResearchRegimeSeparationMain`, so both studies label bars by identical rules. */
    fun classifyForResearch(
        candles: List<Candle>,
        variant: Variant,
    ): List<Regime?> = classify(candles, variant)

    /** Regime label per bar, null where there is not enough history for the variant. */
    private fun classify(
        candles: List<Candle>,
        variant: Variant,
    ): List<Regime?> {
        val closes = candles.map { it.close.toDouble() }
        val highs = candles.map { it.high.toDouble() }
        val lows = candles.map { it.low.toDouble() }
        val needed = if (variant.useSlope) variant.window * 2 else variant.window

        return candles.indices.map { i ->
            if (i + 1 < maxOf(needed, DEPLOYED_WINDOW)) return@map null
            // Volatility stays on the deployed five-hour definition in every variant, so the
            // comparison isolates the trend question rather than changing two things at once.
            val volatilityPercent =
                (highs.slice(i - DEPLOYED_WINDOW + 1..i).max() - lows.slice(i - DEPLOYED_WINDOW + 1..i).min()) /
                    closes[i] * PERCENT
            if (variant.volatilityPreempt && volatilityPercent > VOLATILITY_THRESHOLD) {
                return@map Regime.HIGH_VOLATILITY
            }
            val mean = closes.slice(i - variant.window + 1..i).average()
            val measure =
                if (variant.useSlope) {
                    val priorMean = closes.slice(i - variant.window * 2 + 1..i - variant.window).average()
                    (mean - priorMean) / priorMean * PERCENT
                } else {
                    (closes[i] - mean) / mean * PERCENT
                }
            when {
                measure > TREND_THRESHOLD -> Regime.TREND_UP
                measure < -TREND_THRESHOLD -> Regime.TREND_DOWN
                else -> Regime.RANGE
            }
        }
    }

    private fun printDistribution(classified: Map<String, Map<Variant, List<Regime?>>>) {
        println("--- 1. WHAT EACH VARIANT CLASSIFIES (share of bars) ---")
        println("  If a wider window still says RANGE almost always, the idea dies here.")
        println()
        println("  %-22s %8s %9s %10s %11s %8s".format("variant", "RANGE", "TREND_UP", "TREND_DOWN", "HIGH_VOL", "n"))
        VARIANTS.forEach { variant ->
            val labels = classified.values.flatMap { it[variant].orEmpty() }.filterNotNull()
            if (labels.isEmpty()) return@forEach
            println(
                "  %-22s %7.1f%% %8.1f%% %9.1f%% %10.1f%% %8d".format(
                    variant.label,
                    share(labels, Regime.RANGE),
                    share(labels, Regime.TREND_UP),
                    share(labels, Regime.TREND_DOWN),
                    share(labels, Regime.HIGH_VOLATILITY),
                    labels.size,
                ),
            )
        }
        println()
    }

    /**
     * A regime label claims to describe the market's current state. The cheapest test of that claim
     * is backward-looking: when the label says TREND_DOWN, had price actually fallen over the
     * preceding days? No forward information is used, so this cannot be a disguised return study.
     */
    private fun printTrailingValidity(
        series: Map<String, List<Candle>>,
        classified: Map<String, Map<Variant, List<Regime?>>>,
    ) {
        println("--- 2. DOES THE LABEL DESCRIBE WHAT JUST HAPPENED? ---")
        println("  Median trailing 72h move at each label. TREND_DOWN should be clearly negative and")
        println("  TREND_UP clearly positive. A label whose trailing move sits near zero is a name,")
        println("  not a state.")
        println()
        println("  %-22s %12s %12s %12s".format("variant", "TREND_UP", "TREND_DOWN", "RANGE"))
        VARIANTS.forEach { variant ->
            val byLabel = mutableMapOf<Regime, MutableList<Double>>()
            series.forEach { (symbol, candles) ->
                val closes = candles.map { it.close.toDouble() }
                classified[symbol]?.get(variant)?.forEachIndexed { i, regime ->
                    if (regime == null || i < TRAILING_BARS) return@forEachIndexed
                    val move = (closes[i] - closes[i - TRAILING_BARS]) / closes[i - TRAILING_BARS] * PERCENT
                    byLabel.getOrPut(regime) { mutableListOf() }.add(move)
                }
            }
            println(
                "  %-22s %11s %12s %12s".format(
                    variant.label,
                    median(byLabel[Regime.TREND_UP]),
                    median(byLabel[Regime.TREND_DOWN]),
                    median(byLabel[Regime.RANGE]),
                ),
            )
        }
        println()
    }

    /**
     * Where regime actually acts. The deployed exposure targets are RANGE 55%, TREND_UP 70%,
     * TREND_DOWN 35%, HIGH_VOLATILITY 25%, so a different classification is a different amount of
     * money in the market — which is the mechanism this system's returns have come from.
     */
    private fun printExposureDivergence(classified: Map<String, Map<Variant, List<Regime?>>>) {
        println("--- 3. WOULD THE SYSTEM HAVE BEEN POSITIONED DIFFERENTLY? ---")
        println("  Target exposure by regime: RANGE 55%, TREND_UP 70%, TREND_DOWN 35%, HIGH_VOL 25%.")
        println("  Measured against the deployed 5h detector, on bars where both produce a label.")
        println()
        println("  %-22s %14s %16s".format("variant", "bars differing", "mean |change|"))
        val baseline = VARIANTS.first()
        VARIANTS.drop(1).forEach { variant ->
            var differing = 0
            var total = 0
            var absSum = 0.0
            classified.values.forEach { perVariant ->
                val a = perVariant[baseline].orEmpty()
                val b = perVariant[variant].orEmpty()
                a.indices.forEach { i ->
                    val x = a.getOrNull(i) ?: return@forEach
                    val y = b.getOrNull(i) ?: return@forEach
                    total++
                    if (x != y) differing++
                    absSum += kotlin.math.abs(EXPOSURE.getValue(x) - EXPOSURE.getValue(y))
                }
            }
            if (total == 0) return@forEach
            println(
                "  %-22s %13.1f%% %15.1f%%".format(
                    variant.label,
                    PERCENT * differing / total,
                    absSum / total,
                ),
            )
        }
        println()
        println("  Read this as reach, not as profit. A variant that changes nothing cannot help; one")
        println("  that changes a great deal is not thereby better, only louder. What it establishes")
        println("  is whether there is anything here the deployed detector is structurally blind to.")
    }

    private fun share(
        labels: List<Regime>,
        regime: Regime,
    ): Double = PERCENT * labels.count { it == regime } / labels.size

    private fun median(values: List<Double>?): String {
        if (values.isNullOrEmpty()) return "-"
        val sorted = values.sorted()
        val mid = sorted[sorted.size / 2]
        return "%+.2f%% (n=%d)".format(mid, sorted.size)
    }

    private fun loadCandles(
        symbol: String,
        from: Instant,
    ): List<Candle> {
        val apiKey = System.getenv("COINBASE_API_KEY")?.takeIf { it.isNotBlank() } ?: return emptyList()
        val apiSecret = System.getenv("COINBASE_API_SECRET")?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching {
            CoinbaseReadOnlyClient(apiKey = apiKey, rawSecret = apiSecret)
                .fetchCandlesBetween(
                    productId = productIdFor(symbol),
                    granularity = "FIFTEEN_MINUTE",
                    startTime = from.minus(Duration.ofDays(WARMUP_DAYS)),
                    endTime = Instant.now(),
                )
        }.getOrElse {
            println("  $symbol candles skipped: ${it.message}")
            emptyList()
        }
    }

    private fun productIdFor(symbol: String): String =
        when (symbol.uppercase()) {
            "ETHEUR" -> "ETH-PERP-INTX"
            "SOLEUR" -> "SOL-PERP-INTX"
            "XRPEUR" -> "XRP-PERP-INTX"
            else -> "BTC-PERP-INTX"
        }

    /** The deployed rule first, so every divergence below is measured against production. */
    private val VARIANTS =
        listOf(
            Variant("deployed 5h dev", window = 20, useSlope = false),
            Variant("24h dev", window = 96, useSlope = false),
            Variant("72h dev", window = 288, useSlope = false),
            Variant("24h slope", window = 96, useSlope = true),
            Variant("72h slope", window = 288, useSlope = true),
            Variant("72h slope, no vol", window = 288, useSlope = true, volatilityPreempt = false),
        )

    private val EXPOSURE =
        mapOf(
            Regime.RANGE to 55.0,
            Regime.TREND_UP to 70.0,
            Regime.TREND_DOWN to 35.0,
            Regime.HIGH_VOLATILITY to 25.0,
        )

    private const val DEFAULT_FROM = "2026-05-01T00:00:00Z"
    private const val DEPLOYED_WINDOW = 20
    private const val MINUTES_PER_CANDLE = 15
    private const val MINUTES_PER_HOUR = 60
    private const val VOLATILITY_THRESHOLD = 3.0
    private const val TREND_THRESHOLD = 1.0
    private const val PERCENT = 100.0

    /** 72 hours at 15m — the horizon a multi-day regime claim should be visible over. */
    private const val TRAILING_BARS = 288
    private const val WARMUP_DAYS = 7L
    private const val MIN_CANDLES = 600
}
