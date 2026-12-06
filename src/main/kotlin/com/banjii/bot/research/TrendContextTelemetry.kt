package com.banjii.bot.research

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import java.time.Duration
import java.time.Instant

data class TrendContextTelemetry(
    val priorDriftPercent: Double?,
    val shortDriftPercent: Double?,
    val smaDistancePercent: Double?,
    val pullbackDepthPercent: Double?,
    val trendAgeCandles: Int?,
    /** Drift over [LONG_DRIFT_HOURS] hours. Null when the candle window is shorter than that. */
    val longDriftPercent: Double? = null,
    /** (highest high - lowest low) / lowest low over the indicator window, as a percentage. */
    val rangeWidthPercent: Double? = null,
    /**
     * How many candles backed this calculation. Recorded so a null [longDriftPercent] can be told
     * apart from insufficient history — without it, "no multi-day trend" and "no multi-day data"
     * look identical in the stored record.
     */
    val candleCount: Int? = null,
)

object TrendContextTelemetryCalculator {
    fun calculate(
        candles: List<Candle>,
        indicators: MarketIndicators,
        regime: MarketRegime,
        latestPrice: Double,
        interval: String,
    ): TrendContextTelemetry {
        val sortedCandles = candles.sortedBy { it.closeTime }
        val priorDrift = driftPercent(sortedCandles, latestPrice, interval, PRIOR_DRIFT)
        val shortDrift = driftPercent(sortedCandles, latestPrice, interval, SHORT_DRIFT)
        return TrendContextTelemetry(
            priorDriftPercent = priorDrift,
            shortDriftPercent = shortDrift,
            smaDistancePercent = latestPrice.distancePercent(indicators.sma20),
            pullbackDepthPercent = pullbackDepthPercent(sortedCandles, regime, latestPrice, interval),
            trendAgeCandles = trendAgeCandles(sortedCandles, regime),
            longDriftPercent = driftPercent(sortedCandles, latestPrice, interval, LONG_DRIFT),
            rangeWidthPercent = rangeWidthPercent(sortedCandles),
            candleCount = sortedCandles.size,
        )
    }

    private fun rangeWidthPercent(candles: List<Candle>): Double? {
        val window = candles.takeLast(RANGE_WIDTH_CANDLES)
        if (window.size < RANGE_WIDTH_CANDLES) return null
        val highest = window.maxOf { it.high.toDouble() }
        val lowest = window.minOf { it.low.toDouble() }
        if (lowest <= 0.0 || highest < lowest) return null
        return ((highest - lowest) / lowest) * PERCENT
    }

    private fun driftPercent(
        candles: List<Candle>,
        latestPrice: Double,
        interval: String,
        window: Duration,
    ): Double? =
        candles
            .lastOrNull()
            ?.takeIf { latestPrice > 0.0 }
            ?.let { latestCandle ->
                val lookbackAt = Instant.ofEpochMilli(latestCandle.closeTime).minus(window)
                val priorClose =
                    candles
                        .filter { Instant.ofEpochMilli(it.closeTime) <= lookbackAt }
                        .maxByOrNull { it.closeTime }
                        ?.close
                        ?.toDouble()
                latestPrice.changeFromPercent(priorClose)
                    ?: candles.getOrNull(candles.lastIndex - interval.toCandleCount(window))
                        ?.close
                        ?.toDouble()
                        ?.let { latestPrice.changeFromPercent(it) }
            }

    private fun pullbackDepthPercent(
        candles: List<Candle>,
        regime: MarketRegime,
        latestPrice: Double,
        interval: String,
    ): Double? =
        candles
            .takeIf { latestPrice > 0.0 }
            ?.takeLast(interval.toCandleCount(PRIOR_DRIFT).coerceAtLeast(MIN_PULLBACK_CANDLES))
            ?.takeIf { it.isNotEmpty() }
            ?.let { window ->
                when (regime) {
                    MarketRegime.TREND_UP ->
                        window.maxOf { it.high.toDouble() }
                            .takeIf { it > 0.0 }
                            ?.let { high -> ((high - latestPrice) / high) * PERCENT }

                    MarketRegime.TREND_DOWN ->
                        window.minOf { it.low.toDouble() }
                            .takeIf { it > 0.0 }
                            ?.let { low -> ((latestPrice - low) / low) * PERCENT }

                    else -> null
                }
            }

    private fun trendAgeCandles(
        candles: List<Candle>,
        regime: MarketRegime,
    ): Int? {
        val closes = candles.map { it.close.toDouble() }
        return regime.trendDirection()
            ?.takeIf { closes.size >= MIN_TREND_AGE_CLOSES }
            ?.let { direction ->
                closes
                    .zipWithNext()
                    .asReversed()
                    .takeWhile { (previous, current) ->
                        val delta = current - previous
                        direction * delta > 0.0
                    }
                    .count()
            }
    }

    private fun MarketRegime.trendDirection(): Int? =
        when (this) {
            MarketRegime.TREND_UP -> 1
            MarketRegime.TREND_DOWN -> -1
            else -> null
        }

    private fun Double.distancePercent(reference: Number): Double? {
        val referenceValue = reference.toDouble()
        if (this <= 0.0 || referenceValue <= 0.0) return null
        return ((this - referenceValue) / referenceValue) * PERCENT
    }

    private fun Double.changeFromPercent(reference: Double?): Double? {
        if (reference == null || reference <= 0.0) return null
        return ((this - reference) / reference) * PERCENT
    }

    private fun String.toCandleCount(duration: Duration): Int {
        val intervalDuration = toDuration() ?: return 0
        return (duration.toMinutes() / intervalDuration.toMinutes()).toInt().coerceAtLeast(1)
    }

    private fun String.toDuration(): Duration? {
        val normalized = trim().lowercase()
        val value = normalized.dropLast(1).toLongOrNull() ?: return null
        return when (normalized.lastOrNull()) {
            'm' -> Duration.ofMinutes(value)
            'h' -> Duration.ofHours(value)
            'd' -> Duration.ofDays(value)
            else -> null
        }
    }

    private val PRIOR_DRIFT: Duration = Duration.ofHours(PRIOR_DRIFT_HOURS)
    private val SHORT_DRIFT: Duration = Duration.ofHours(SHORT_DRIFT_HOURS)
    private val LONG_DRIFT: Duration = Duration.ofHours(LONG_DRIFT_HOURS)
    private const val PRIOR_DRIFT_HOURS = 12L
    private const val SHORT_DRIFT_HOURS = 4L

    /**
     * Multi-day lookback. Requires 288 candles at 15m, so it stays null on any asset still fetching
     * the default `CANDLE_LIMIT` of 100. See plans/multi-day-trend-shadow-telemetry-v1.md.
     */
    private const val LONG_DRIFT_HOURS = 72L
    private const val PERCENT = 100.0
    private const val MIN_PULLBACK_CANDLES = 2
    private const val MIN_TREND_AGE_CLOSES = 2

    /** Matches IndicatorCalculator's window so range width is comparable to sma20-based metrics. */
    private const val RANGE_WIDTH_CANDLES = 20
}
