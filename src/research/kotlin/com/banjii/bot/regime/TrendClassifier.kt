package com.banjii.bot.regime

import com.banjii.bot.model.Candle
import kotlin.math.abs

/**
 * Whether the market has actually been going somewhere.
 *
 * Deliberately **not** a `MarketRegime`. That enum is a control input — outside `RANGE` the deployed
 * code disables runner protection, switches sizing to config bands never exercised in production, flips
 * trailing to untested flags, and drives lifecycle exits directly. Emitting a separate type means a
 * better classifier cannot reroute any of that by accident; it can only inform the layer that asks for
 * it. See `plans/regime-detector-replacement-v1.md` for what swapping in place would touch.
 *
 * **Why the deployed detector cannot see trends.** It asks whether price is more than 1% from its own
 * five-hour mean — an instantaneous stretch, measured against an average that chases price. A market can
 * fall for three weeks without ever leaving that band, which is why `RANGE` covers ~97% of cycles and
 * `TREND_DOWN` was 0.0% on ETH, SOL and XRP.
 *
 * So this measures the two things that one does not:
 *
 * - **Direction** — net drift across a long window, not distance from a fast mean.
 * - **Persistence** — Kaufman's efficiency ratio, net movement over total movement. A market that ends
 *   5% up having travelled 50% to get there is not trending, and drift alone cannot tell the difference.
 *   Pure noise tends to `1/sqrt(n)`, so at 288 bars a random walk scores about 0.06.
 *
 * Both must clear their bar. Direction without persistence is the spike this is meant to exclude.
 */
class TrendClassifier(
    private val lookbackCandles: Int = DEFAULT_LOOKBACK_CANDLES,
    private val bandPercent: Double = DEFAULT_BAND_PERCENT,
    private val minEfficiency: Double = DEFAULT_MIN_EFFICIENCY,
) {
    /** Null when there is not enough history to judge — never a silent `FLAT`, which would read as data. */
    fun classify(candles: List<Candle>): TrendReading? {
        if (candles.size < lookbackCandles) return null
        val window = candles.takeLast(lookbackCandles)
        val first = window.first().close.toDouble()
        val last = window.last().close.toDouble()
        return if (first <= 0.0) null else read(window, first, last)
    }

    private fun read(
        window: List<Candle>,
        first: Double,
        last: Double,
    ): TrendReading {
        val driftPercent = (last - first) / first * PERCENT
        val travelled =
            window.zipWithNext().sumOf { (previous, current) ->
                abs(current.close.toDouble() - previous.close.toDouble())
            }
        // No movement at all is not efficient, it is absent. Guarding here keeps a flat series out of
        // the trend branches rather than dividing by zero into infinity.
        val efficiency = if (travelled > 0.0) abs(last - first) / travelled else 0.0

        val state =
            when {
                efficiency < minEfficiency -> TrendState.FLAT
                driftPercent >= bandPercent -> TrendState.UP
                driftPercent <= -bandPercent -> TrendState.DOWN
                else -> TrendState.FLAT
            }
        return TrendReading(state, driftPercent, efficiency, window.size)
    }

    companion object {
        /** 288 fifteen-minute candles — three days, against the deployed detector's five hours. */
        const val DEFAULT_LOOKBACK_CANDLES = 288

        /** Net move required before direction is claimed at all. */
        const val DEFAULT_BAND_PERCENT = 1.0

        /**
         * The 75th percentile of efficiency measured across four assets over 180 days — the top quartile
         * of three-day windows is "trending", by a rule fixed before any outcome was read.
         *
         * **Not reasoned, measured.** The first version of this constant was 0.25, argued from a random
         * walk scoring `1/sqrt(288)` and therefore "four times noise". Real fifteen-minute crypto tops
         * out at an efficiency of 0.256 over this window, so that threshold classified 1 observation in
         * 3,632 and left the rest `FLAT` — worse than the detector it was meant to improve on. A
         * threshold on a quantity whose scale was never measured is a guess wearing a justification.
         */
        const val DEFAULT_MIN_EFFICIENCY = 0.0876

        private const val PERCENT = 100.0
    }
}

enum class TrendState {
    UP,
    DOWN,
    FLAT,
}

/**
 * The classification and the two numbers behind it.
 *
 * Both measurements are carried, not just the verdict, because the liveness harness exists to catch
 * components that never move — and a bare enum cannot show whether it is pinned by the market or by a
 * threshold.
 */
data class TrendReading(
    val state: TrendState,
    val driftPercent: Double,
    val efficiency: Double,
    val observedCandles: Int,
)
