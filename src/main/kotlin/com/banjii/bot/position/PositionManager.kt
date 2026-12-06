package com.banjii.bot.position

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.ExposureModel
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.TradeSignal
import java.time.Duration
import java.time.Instant

class PositionManager {
    fun decide(
        portfolio: PaperPortfolio,
        regime: MarketRegime,
        rangeTargetBtcExposurePercent: Double = 55.0,
        trendUpTargetBtcExposurePercent: Double = 75.0,
        trendDownTargetBtcExposurePercent: Double = 35.0,
        highVolatilityTargetBtcExposurePercent: Double = 25.0,
        rebalanceThresholdPercent: Double = 10.0,
        rebalanceAllocationPercent: Double = 15.0,
        rebalanceCooldownMinutes: Long = 240,
        latestApprovedRebalance: DecisionRecord? = null,
        currentTimestamp: Instant = Instant.now(),
    ): PositionDecision {
        if (isRebalanceCooldownActive(
                latestApprovedRebalance = latestApprovedRebalance,
                rebalanceCooldownMinutes = rebalanceCooldownMinutes,
                currentTimestamp = currentTimestamp,
            )
        ) {
            return PositionDecision(
                signal = TradeSignal.HOLD,
                reason = "Rebalance cooldown active",
            )
        }

        val targetExposurePercent =
            targetExposurePercent(
                regime = regime,
                rangeTargetBtcExposurePercent = rangeTargetBtcExposurePercent,
                trendUpTargetBtcExposurePercent = trendUpTargetBtcExposurePercent,
                trendDownTargetBtcExposurePercent = trendDownTargetBtcExposurePercent,
                highVolatilityTargetBtcExposurePercent = highVolatilityTargetBtcExposurePercent,
            )
        val currentExposurePercent = btcExposurePercent(portfolio)
        val exposureGapPercent = targetExposurePercent - currentExposurePercent

        return when {
            exposureGapPercent >= rebalanceThresholdPercent ->
                PositionDecision(
                    signal = TradeSignal.WOULD_BUY,
                    reason = "Rebalance buy toward regime target exposure",
                    tradeAllocationPercentOverride = rebalanceAllocationPercent,
                )
            exposureGapPercent <= -rebalanceThresholdPercent ->
                PositionDecision(
                    signal = TradeSignal.WOULD_SELL,
                    reason = "Rebalance sell toward regime target exposure",
                    tradeAllocationPercentOverride = rebalanceAllocationPercent,
                )
            else ->
                PositionDecision(
                    signal = TradeSignal.HOLD,
                    reason = "Exposure within target band",
                )
        }
    }

    private fun btcExposurePercent(portfolio: PaperPortfolio): Double {
        return ExposureModel.baseAssetExposurePercent(
            baseAssetBalance = portfolio.btcBalance,
            baseAssetPriceInQuote = portfolio.lastPrice,
            totalPortfolioValueInQuote = portfolio.portfolioValue,
        )
    }

    private fun targetExposurePercent(
        regime: MarketRegime,
        rangeTargetBtcExposurePercent: Double,
        trendUpTargetBtcExposurePercent: Double,
        trendDownTargetBtcExposurePercent: Double,
        highVolatilityTargetBtcExposurePercent: Double,
    ): Double =
        when (regime) {
            MarketRegime.RANGE -> rangeTargetBtcExposurePercent
            MarketRegime.TREND_UP -> trendUpTargetBtcExposurePercent
            MarketRegime.TREND_DOWN -> trendDownTargetBtcExposurePercent
            MarketRegime.HIGH_VOLATILITY -> highVolatilityTargetBtcExposurePercent
        }

    private fun isRebalanceCooldownActive(
        latestApprovedRebalance: DecisionRecord?,
        rebalanceCooldownMinutes: Long,
        currentTimestamp: Instant,
    ): Boolean {
        if (latestApprovedRebalance == null) {
            return false
        }

        val latestRebalanceTimestamp = Instant.parse(latestApprovedRebalance.timestamp)
        val minutesSinceLatestRebalance = Duration.between(latestRebalanceTimestamp, currentTimestamp).toMinutes()

        return minutesSinceLatestRebalance < rebalanceCooldownMinutes
    }
}
