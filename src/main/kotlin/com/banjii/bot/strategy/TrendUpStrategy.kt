package com.banjii.bot.strategy

import com.banjii.bot.model.ExposureModel
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.model.TradeSignal
import kotlin.math.abs

class TrendUpStrategy {
    fun generateSignal(
        latestClose: Double,
        indicators: MarketIndicators,
        portfolio: PaperPortfolio,
        trendUpTargetBtcExposurePercent: Double = 70.0,
        trendUpStrategyAllocationPercent: Double = 5.0,
        trendUpMaxSmaPremiumPercent: Double = 1.5,
        trendEpisodeEnabled: Boolean = false,
        trendEpisodeState: TrendEpisodeState? = null,
        trendEpisodeEntryAllocationPercent: Double = 5.0,
        trendEpisodeMaxEntryExposurePercent: Double = 70.0,
        trendCampaignEnabled: Boolean = false,
        trendCampaignState: TrendCampaignState? = null,
        trendCampaignEntryAllocationPercent: Double = 5.0,
        trendCampaignMaxEntryExposurePercent: Double = 70.0,
    ): StrategyDecision {
        val decisionBase =
            buildDecisionBase(
                latestClose = latestClose,
                indicators = indicators,
            )
        val currentExposurePercent = btcExposurePercent(portfolio)
        val smaDistancePercent =
            smaDistancePercent(
                latestClose = latestClose,
                sma20 = indicators.sma20,
            )

        if (trendCampaignEnabled && trendCampaignState?.active != true) {
            return decisionBase.copy(
                signal = TradeSignal.HOLD,
                reason = TrendEpisodeReasons.CAMPAIGN_NOT_ACTIVE,
            )
        }
        if (trendCampaignEnabled && trendCampaignState?.entryUsed == true) {
            return decisionBase.copy(
                signal = TradeSignal.HOLD,
                reason = TrendEpisodeReasons.CAMPAIGN_ENTRY_ALREADY_USED,
            )
        }
        if (trendEpisodeEnabled && trendEpisodeState?.entryUsed == true) {
            return decisionBase.copy(
                signal = TradeSignal.HOLD,
                reason = TrendEpisodeReasons.ENTRY_ALREADY_USED,
            )
        }

        val targetExposurePercent =
            when {
                trendCampaignEnabled -> trendCampaignMaxEntryExposurePercent
                trendEpisodeEnabled -> trendEpisodeMaxEntryExposurePercent
                else -> trendUpTargetBtcExposurePercent
            }
        val allocationPercent =
            when {
                trendCampaignEnabled -> trendCampaignEntryAllocationPercent
                trendEpisodeEnabled -> trendEpisodeEntryAllocationPercent
                else -> trendUpStrategyAllocationPercent
            }
        val buyReason =
            when {
                trendCampaignEnabled -> TrendEpisodeReasons.CAMPAIGN_INITIAL_ACCUMULATION
                trendEpisodeEnabled -> TrendEpisodeReasons.INITIAL_ACCUMULATION
                else -> "Trend-up controlled pullback accumulation"
            }

        return if (
            currentExposurePercent < targetExposurePercent &&
            smaDistancePercent <= trendUpMaxSmaPremiumPercent
        ) {
            decisionBase.copy(
                signal = TradeSignal.WOULD_BUY,
                reason = buyReason,
                tradeAllocationPercentOverride = allocationPercent,
            )
        } else {
            decisionBase.copy(
                signal = TradeSignal.HOLD,
                reason = "Holding during trend up",
            )
        }
    }

    private fun buildDecisionBase(
        latestClose: Double,
        indicators: MarketIndicators,
    ): StrategyDecision {
        val rangeSize = indicators.recentHigh - indicators.recentLow
        val lowerZone = indicators.recentLow + rangeSize * 0.25
        val upperZone = indicators.recentHigh - rangeSize * 0.25

        return StrategyDecision(
            signal = TradeSignal.HOLD,
            reason = "Holding during trend up",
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

    private fun btcExposurePercent(portfolio: PaperPortfolio): Double {
        return ExposureModel.baseAssetExposurePercent(
            baseAssetBalance = portfolio.btcBalance,
            baseAssetPriceInQuote = portfolio.lastPrice,
            totalPortfolioValueInQuote = portfolio.portfolioValue,
        )
    }

    private fun smaDistancePercent(
        latestClose: Double,
        sma20: Double,
    ): Double {
        if (sma20 <= 0.0) {
            return Double.MAX_VALUE
        }

        return abs((latestClose - sma20) / sma20) * 100
    }
}
