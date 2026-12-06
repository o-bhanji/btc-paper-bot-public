package com.banjii.bot.strategy

import com.banjii.bot.model.Candle

enum class RangeBuyStabilization {
    STABILIZING,
    ACTIVE_BREAKDOWN,
}

object RangeBuyStabilizationClassifier {
    fun classify(candles: List<Candle>): RangeBuyStabilization {
        val recentCandles = candles.sortedBy { it.closeTime }.takeLast(LOOKBACK_CANDLES)
        val activeBreakdown =
            recentCandles.size == LOOKBACK_CANDLES &&
                recentCandles.first().close.toDouble() > 0.0 &&
                hasActiveBreakdown(recentCandles)

        return if (activeBreakdown) RangeBuyStabilization.ACTIVE_BREAKDOWN else RangeBuyStabilization.STABILIZING
    }

    private fun hasActiveBreakdown(recentCandles: List<Candle>): Boolean {
        val firstClose = recentCandles.first().close.toDouble()
        val latestClose = recentCandles.last().close.toDouble()
        val driftPercent = ((latestClose - firstClose) / firstClose) * PERCENT
        val recentLow = recentCandles.minOf { it.low.toDouble() }
        val nearRecentLow = latestClose <= recentLow * (1.0 + NEAR_LOW_TOLERANCE_PERCENT / PERCENT)
        val redCandleCount = recentCandles.takeLast(RECENT_CANDLE_COUNT).count { it.close < it.open }

        return driftPercent <= ACTIVE_BREAKDOWN_DRIFT_PERCENT &&
            nearRecentLow &&
            redCandleCount >= MIN_RECENT_RED_CANDLES
    }

    private const val LOOKBACK_CANDLES = 4
    private const val RECENT_CANDLE_COUNT = 3
    private const val MIN_RECENT_RED_CANDLES = 2
    private const val ACTIVE_BREAKDOWN_DRIFT_PERCENT = -0.35
    private const val NEAR_LOW_TOLERANCE_PERCENT = 0.10
    private const val PERCENT = 100.0
}
