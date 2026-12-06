package com.banjii.bot.research

import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/**
 * Market context derived from recorded prices, mirroring `TrendContextTelemetryCalculator`.
 *
 * These exist here rather than being read from telemetry because the live fields carrying them were
 * only added on 2026-08-09 and have no history. Computing them from the price series gives months of
 * coverage instead of hours, and keeps one definition shared by every study that needs them.
 */
object PriceFeatures {
    /**
     * Percent change against the close [hours] earlier. The system acts on nothing longer than 12
     * hours, so a 72-hour reading is the difference between a dip inside an uptrend and a dip inside
     * a downtrend — indistinguishable to the live path today.
     */
    fun driftPercent(
        series: PriceSeries,
        at: Instant,
        hours: Long,
        toleranceSeconds: Long = DEFAULT_TOLERANCE_SECONDS,
    ): Double? {
        val now = valueAt(series, at.epochSecond, toleranceSeconds)
        val prior = valueAt(series, at.minus(Duration.ofHours(hours)).epochSecond, toleranceSeconds)
        return if (now == null || prior == null || prior <= 0.0) null else PERCENT * (now - prior) / prior
    }

    /**
     * `(highest − lowest) / lowest` over the trailing [candles] points, as a percentage.
     *
     * Computed on closes: the recorded series carries no candle highs or lows, which understates the
     * true range slightly and uniformly. Fine for ranking observations against each other, wrong for
     * comparing against an absolute stop distance.
     */
    fun rangeWidthPercent(
        series: PriceSeries,
        at: Instant,
        candles: Int,
    ): Double? {
        val index = indexAtOrAfter(series, at.epochSecond)
        return index.takeIf { it >= candles }
            ?.let { series.p.subList(it - candles, it) }
            ?.let { window ->
                val lowest = window.min()
                if (lowest <= 0.0) null else PERCENT * (window.max() - lowest) / lowest
            }
    }

    /** Nearest recorded price, or null when nothing is recorded within [toleranceSeconds]. */
    fun valueAt(
        series: PriceSeries,
        target: Long,
        toleranceSeconds: Long = DEFAULT_TOLERANCE_SECONDS,
    ): Double? {
        val after = indexAtOrAfter(series, target)
        return listOfNotNull(
            (after - 1).takeIf { it >= 0 },
            after.takeIf { it < series.t.size },
        ).minByOrNull { abs(series.t[it] - target) }
            ?.takeIf { abs(series.t[it] - target) <= toleranceSeconds }
            ?.let { series.p[it] }
    }

    private fun indexAtOrAfter(
        series: PriceSeries,
        target: Long,
    ): Int = series.t.binarySearch { it.compareTo(target) }.let { if (it >= 0) it else -it - 1 }

    private const val PERCENT = 100.0
    private const val DEFAULT_TOLERANCE_SECONDS = 20L * 60L
}
