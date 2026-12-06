package com.banjii.bot.strategy

import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.model.TradeSignal

class TrendDownStrategy {
    fun generateSignal(
        latestClose: Double,
        indicators: MarketIndicators,
    ): StrategyDecision =
        buildDecisionBase(
            latestClose = latestClose,
            indicators = indicators,
        )

    private fun buildDecisionBase(
        latestClose: Double,
        indicators: MarketIndicators,
    ): StrategyDecision {
        val rangeSize = indicators.recentHigh - indicators.recentLow
        val lowerZone = indicators.recentLow + rangeSize * 0.25
        val upperZone = indicators.recentHigh - rangeSize * 0.25

        return StrategyDecision(
            signal = TradeSignal.HOLD,
            reason = "Holding due to trend down",
            lowerZone = lowerZone,
            upperZone = upperZone,
            rangePositionPercent =
                calculateRangePositionPercent(
                    latestClose = latestClose,
                    indicators = indicators,
                ),
        )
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
