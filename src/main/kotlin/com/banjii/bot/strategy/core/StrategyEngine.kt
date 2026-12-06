package com.banjii.bot.strategy.core

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias
import com.banjii.bot.strategy.RangeBuyStabilization
import com.banjii.bot.strategy.RangeBuyStabilizationClassifier

class StrategyEngine {
    fun generateSignal(
        latestClose: Double,
        indicators: MarketIndicators,
        regime: MarketRegime,
        rangeBias: RangeBias? = null,
        candles: List<Candle> = emptyList(),
    ): StrategyDecision =
        when (regime) {
            MarketRegime.HIGH_VOLATILITY ->
                buildDecision(
                    latestClose = latestClose,
                    indicators = indicators,
                    signal = TradeSignal.PAUSE_GRID,
                    reason = "Grid paused due to high volatility",
                )
            MarketRegime.TREND_UP ->
                buildDecision(
                    latestClose = latestClose,
                    indicators = indicators,
                    signal = TradeSignal.PAUSE_GRID,
                    reason = "Grid paused due to trend up",
                )
            MarketRegime.TREND_DOWN ->
                buildDecision(
                    latestClose = latestClose,
                    indicators = indicators,
                    signal = TradeSignal.HOLD,
                    reason = "Holding due to trend down",
                )
            MarketRegime.RANGE ->
                generateRangeSignal(
                    latestClose = latestClose,
                    indicators = indicators,
                    rangeBias = rangeBias,
                    candles = candles,
                )
        }

    private fun generateRangeSignal(
        latestClose: Double,
        indicators: MarketIndicators,
        rangeBias: RangeBias?,
        candles: List<Candle>,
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
            latestClose <= lowerZone ->
                buildLowerZoneBuyDecision(
                    lowerZone = lowerZone,
                    upperZone = upperZone,
                    rangePositionPercent = rangePositionPercent,
                    candles = candles,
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

    private fun buildLowerZoneBuyDecision(
        lowerZone: Double,
        upperZone: Double,
        rangePositionPercent: Double,
        candles: List<Candle>,
    ): StrategyDecision =
        if (RangeBuyStabilizationClassifier.classify(candles) == RangeBuyStabilization.ACTIVE_BREAKDOWN) {
            StrategyDecision(
                signal = TradeSignal.HOLD,
                reason = "Lower range buy blocked by active downside momentum",
                lowerZone = lowerZone,
                upperZone = upperZone,
                rangePositionPercent = rangePositionPercent,
            )
        } else {
            StrategyDecision(
                signal = TradeSignal.WOULD_BUY,
                reason = "Price near lower range zone",
                lowerZone = lowerZone,
                upperZone = upperZone,
                rangePositionPercent = rangePositionPercent,
            )
        }

    private fun buildDecision(
        latestClose: Double,
        indicators: MarketIndicators,
        signal: TradeSignal,
        reason: String,
        tradeAllocationPercentOverride: Double? = null,
    ): StrategyDecision {
        val rangeSize = indicators.recentHigh - indicators.recentLow
        val lowerZone = indicators.recentLow + rangeSize * 0.25
        val upperZone = indicators.recentHigh - rangeSize * 0.25

        return StrategyDecision(
            signal = signal,
            reason = reason,
            lowerZone = lowerZone,
            upperZone = upperZone,
            rangePositionPercent =
                calculateRangePositionPercent(
                    latestClose = latestClose,
                    indicators = indicators,
                ),
            tradeAllocationPercentOverride = tradeAllocationPercentOverride,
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
