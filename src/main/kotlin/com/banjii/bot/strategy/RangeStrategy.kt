package com.banjii.bot.strategy

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias

class RangeStrategy {
    fun generateSignal(
        latestClose: Double,
        indicators: MarketIndicators,
        rangeBias: RangeBias? = null,
        candles: List<Candle> = emptyList(),
    ): StrategyDecision {
        val rangeSize = indicators.recentHigh - indicators.recentLow
        val lowerZone = indicators.recentLow + rangeSize * 0.25
        val upperZone = indicators.recentHigh - rangeSize * 0.25
        val rangePositionPercent =
            calculateRangePositionPercent(
                latestClose = latestClose,
                indicators = indicators,
            )

        return when {
            latestClose <= lowerZone &&
                RangeBuyStabilizationClassifier.classify(candles) == RangeBuyStabilization.ACTIVE_BREAKDOWN ->
                StrategyDecision(
                    signal = TradeSignal.HOLD,
                    reason = "Lower range buy blocked by active downside momentum",
                    lowerZone = lowerZone,
                    upperZone = upperZone,
                    rangePositionPercent = rangePositionPercent,
                )
            latestClose <= lowerZone ->
                StrategyDecision(
                    signal = TradeSignal.WOULD_BUY,
                    reason = "Price near lower range zone",
                    lowerZone = lowerZone,
                    upperZone = upperZone,
                    rangePositionPercent = rangePositionPercent,
                )
            latestClose >= upperZone && rangeBias == RangeBias.RANGE_BULLISH_DRIFT ->
                StrategyDecision(
                    signal = TradeSignal.HOLD,
                    reason = "Upper range sell suppressed by bullish range drift",
                    lowerZone = lowerZone,
                    upperZone = upperZone,
                    rangePositionPercent = rangePositionPercent,
                )
            latestClose >= upperZone ->
                StrategyDecision(
                    signal = TradeSignal.WOULD_SELL,
                    reason = "Price near upper range zone",
                    lowerZone = lowerZone,
                    upperZone = upperZone,
                    rangePositionPercent = rangePositionPercent,
                )
            else ->
                StrategyDecision(
                    signal = TradeSignal.HOLD,
                    reason = "Price is in middle of range",
                    lowerZone = lowerZone,
                    upperZone = upperZone,
                    rangePositionPercent = rangePositionPercent,
                )
        }
    }

    private fun calculateRangePositionPercent(
        latestClose: Double,
        indicators: MarketIndicators,
    ): Double {
        val rangeSize = indicators.recentHigh - indicators.recentLow
        if (rangeSize == 0.0) {
            return 0.0
        }

        return ((latestClose - indicators.recentLow) / rangeSize) * 100
    }
}
