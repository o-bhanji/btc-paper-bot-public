package com.banjii.bot.research

import java.time.Instant
import kotlin.math.abs

/** Recorded prices for one asset, ascending by [t] (epoch seconds), parallel to [p]. */
data class PriceSeries(val t: List<Long>, val p: List<Double>)

/**
 * A [MarketNeutralOutcome.PeerOutcomes] drawn from recorded asset prices.
 *
 * Prices exist for every asset at every moment, which is what lets neutralisation keep the whole
 * population instead of only the observations that happen to have a contemporaneous peer candidate.
 * See [MarketNeutralOutcome] for the measured comparison between the two designs.
 *
 * @param roundTripCostPercent charged against the benchmark because the real outcomes it is compared
 *   to are net of fees. Comparing a net outcome to a costless one manufactures underperformance:
 *   on real trips it moved the answer from -0.059% to -0.118% and turned a null into a t of -2.86.
 */
class PriceSeriesBenchmark(
    private val series: Map<String, PriceSeries>,
    private val roundTripCostPercent: Double,
    private val toleranceSeconds: Long = DEFAULT_TOLERANCE_SECONDS,
) : MarketNeutralOutcome.PeerOutcomes {
    override fun over(
        windowStart: Instant,
        windowEnd: Instant,
        excludingSymbol: String,
        side: String,
    ): List<Double> =
        series.keys
            .filter { it != excludingSymbol }
            .sorted()
            .mapNotNull { peer -> moveOver(peer, windowStart, windowEnd, side) }

    /**
     * Directional, cost-adjusted move of [symbol] across the window, or null when the series has no
     * coverage at either end. Sign-adjusted for [side] so a falling market is a gain for a short.
     */
    fun moveOver(
        symbol: String,
        windowStart: Instant,
        windowEnd: Instant,
        side: String,
    ): Double? {
        val open = priceAt(symbol, windowStart)
        val close = priceAt(symbol, windowEnd)
        return if (open == null || close == null) {
            null
        } else {
            val move = PERCENT * (close - open) / open
            val directional = if (isShort(side)) -move else move
            directional - roundTripCostPercent
        }
    }

    /** Nearest recorded price, or null when nothing is recorded within [toleranceSeconds]. */
    fun priceAt(
        symbol: String,
        instant: Instant,
    ): Double? {
        val row = series[symbol] ?: return null
        val target = instant.epochSecond
        val insertion = row.t.binarySearch { it.compareTo(target) }
        val after = if (insertion >= 0) insertion else -insertion - 1
        return listOfNotNull(
            (after - 1).takeIf { it >= 0 },
            after.takeIf { it < row.t.size },
        ).minByOrNull { abs(row.t[it] - target) }
            ?.takeIf { abs(row.t[it] - target) <= toleranceSeconds }
            ?.let { row.p[it] }
    }

    private fun isShort(side: String): Boolean = side == "SHORT" || side == "WOULD_SELL"

    private companion object {
        const val PERCENT = 100.0
        const val DEFAULT_TOLERANCE_SECONDS = 20L * 60L
    }
}
