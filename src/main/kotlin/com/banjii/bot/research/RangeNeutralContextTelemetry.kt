package com.banjii.bot.research

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias

data class RangeNeutralContextTelemetry(
    val context: RangeNeutralContext,
    val driftPercent: Double,
    val redCandleCount: Int,
    val greenCandleCount: Int,
    val upperWickPercent: Double,
    val lowerWickPercent: Double,
    val volumeExpansionRatio: Double?,
    val distanceToRecentLowPercent: Double?,
    val distanceToRecentHighPercent: Double?,
    val rangePositionPercent: Double,
)

enum class RangeNeutralContext {
    LOWER_EDGE_STABILIZING,
    LOWER_EDGE_BREAKDOWN,
    UPPER_EDGE_REJECTION,
    UPPER_EDGE_BREAKOUT,
    MID_RANGE_CHOP,
}

object RangeNeutralContextTelemetryCalculator {
    data class Input(
        val signal: TradeSignal,
        val regime: MarketRegime,
        val rangeBias: RangeBias?,
        val candles: List<Candle>,
        val indicators: MarketIndicators,
        val latestPrice: Double,
        val rangePositionPercent: Double,
    )

    private data class DirectionalContext(
        val signal: TradeSignal,
        val rangePositionPercent: Double,
        val driftPercent: Double,
        val redCandleCount: Int,
        val greenCandleCount: Int,
        val upperWickPercent: Double,
        val lowerWickPercent: Double,
    )

    fun calculate(input: Input): RangeNeutralContextTelemetry? {
        if (input.regime != MarketRegime.RANGE || input.rangeBias != RangeBias.RANGE_NEUTRAL) return null
        if (input.signal != TradeSignal.WOULD_BUY && input.signal != TradeSignal.WOULD_SELL) return null

        val recentCandles = input.candles.sortedBy { it.closeTime }.takeLast(LOOKBACK_CANDLES)
        if (recentCandles.size < MIN_CANDLES) return null

        val firstClose = recentCandles.first().close.toDouble()
        val latestCandle = recentCandles.last()
        if (firstClose <= 0.0) return null

        val latestClose = latestCandle.close.toDouble()
        val driftPercent = ((latestClose - firstClose) / firstClose) * PERCENT
        val redCandleCount = recentCandles.count { it.close < it.open }
        val greenCandleCount = recentCandles.count { it.close > it.open }
        val candleRange = latestCandle.high.toDouble() - latestCandle.low.toDouble()
        val upperWickPercent =
            wickPercent(
                wick = latestCandle.high.toDouble() - maxOf(latestCandle.open.toDouble(), latestCandle.close.toDouble()),
                candleRange = candleRange,
            )
        val lowerWickPercent =
            wickPercent(
                wick = minOf(latestCandle.open.toDouble(), latestCandle.close.toDouble()) - latestCandle.low.toDouble(),
                candleRange = candleRange,
            )
        val volumeExpansionRatio = volumeExpansionRatio(recentCandles)
        val distanceToRecentLowPercent =
            input.indicators.recentLow.takeIf { it > 0.0 }?.let { ((input.latestPrice - it) / it) * PERCENT }
        val distanceToRecentHighPercent =
            input.indicators.recentHigh.takeIf { it > 0.0 }?.let { ((it - input.latestPrice) / it) * PERCENT }
        val directionalContext =
            DirectionalContext(
                signal = input.signal,
                rangePositionPercent = input.rangePositionPercent,
                driftPercent = driftPercent,
                redCandleCount = redCandleCount,
                greenCandleCount = greenCandleCount,
                upperWickPercent = upperWickPercent,
                lowerWickPercent = lowerWickPercent,
            )

        return RangeNeutralContextTelemetry(
            context = classify(directionalContext),
            driftPercent = driftPercent,
            redCandleCount = redCandleCount,
            greenCandleCount = greenCandleCount,
            upperWickPercent = upperWickPercent,
            lowerWickPercent = lowerWickPercent,
            volumeExpansionRatio = volumeExpansionRatio,
            distanceToRecentLowPercent = distanceToRecentLowPercent,
            distanceToRecentHighPercent = distanceToRecentHighPercent,
            rangePositionPercent = input.rangePositionPercent,
        )
    }

    private fun classify(context: DirectionalContext): RangeNeutralContext =
        when (context.signal) {
            TradeSignal.WOULD_BUY ->
                classifyBuy(
                    rangePositionPercent = context.rangePositionPercent,
                    driftPercent = context.driftPercent,
                    redCandleCount = context.redCandleCount,
                    lowerWickPercent = context.lowerWickPercent,
                )
            TradeSignal.WOULD_SELL ->
                classifySell(
                    rangePositionPercent = context.rangePositionPercent,
                    driftPercent = context.driftPercent,
                    greenCandleCount = context.greenCandleCount,
                    upperWickPercent = context.upperWickPercent,
                )
            else -> RangeNeutralContext.MID_RANGE_CHOP
        }

    private fun classifyBuy(
        rangePositionPercent: Double,
        driftPercent: Double,
        redCandleCount: Int,
        lowerWickPercent: Double,
    ): RangeNeutralContext =
        when {
            rangePositionPercent > LOWER_EDGE_MAX_POSITION_PERCENT -> RangeNeutralContext.MID_RANGE_CHOP
            lowerWickPercent >= REJECTION_WICK_PERCENT -> RangeNeutralContext.LOWER_EDGE_STABILIZING
            driftPercent <= BREAKDOWN_DRIFT_PERCENT && redCandleCount >= DIRECTIONAL_CANDLE_COUNT ->
                RangeNeutralContext.LOWER_EDGE_BREAKDOWN
            driftPercent > BREAKDOWN_DRIFT_PERCENT -> RangeNeutralContext.LOWER_EDGE_STABILIZING
            else -> RangeNeutralContext.MID_RANGE_CHOP
        }

    private fun classifySell(
        rangePositionPercent: Double,
        driftPercent: Double,
        greenCandleCount: Int,
        upperWickPercent: Double,
    ): RangeNeutralContext =
        when {
            rangePositionPercent < UPPER_EDGE_MIN_POSITION_PERCENT -> RangeNeutralContext.MID_RANGE_CHOP
            upperWickPercent >= REJECTION_WICK_PERCENT -> RangeNeutralContext.UPPER_EDGE_REJECTION
            driftPercent >= BREAKOUT_DRIFT_PERCENT && greenCandleCount >= DIRECTIONAL_CANDLE_COUNT ->
                RangeNeutralContext.UPPER_EDGE_BREAKOUT
            driftPercent < BREAKOUT_DRIFT_PERCENT -> RangeNeutralContext.UPPER_EDGE_REJECTION
            else -> RangeNeutralContext.MID_RANGE_CHOP
        }

    private fun wickPercent(
        wick: Double,
        candleRange: Double,
    ): Double = if (candleRange <= 0.0) 0.0 else (wick.coerceAtLeast(0.0) / candleRange) * PERCENT

    private fun volumeExpansionRatio(recentCandles: List<Candle>): Double? {
        val previous = recentCandles.dropLast(1)
        if (previous.isEmpty()) return null
        val averagePreviousVolume = previous.map { it.volume.toDouble() }.average()
        if (averagePreviousVolume <= 0.0) return null
        return recentCandles.last().volume.toDouble() / averagePreviousVolume
    }

    private const val LOOKBACK_CANDLES = 5
    private const val MIN_CANDLES = 3
    private const val PERCENT = 100.0
    private const val LOWER_EDGE_MAX_POSITION_PERCENT = 35.0
    private const val UPPER_EDGE_MIN_POSITION_PERCENT = 65.0
    private const val BREAKDOWN_DRIFT_PERCENT = -0.25
    private const val BREAKOUT_DRIFT_PERCENT = 0.25
    private const val DIRECTIONAL_CANDLE_COUNT = 3
    private const val REJECTION_WICK_PERCENT = 35.0
}
