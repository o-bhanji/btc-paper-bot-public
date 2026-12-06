package com.banjii.bot.strategy.core

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.risk.RangeBias
import com.banjii.bot.strategy.HighVolatilityStrategy
import com.banjii.bot.strategy.RangeStrategy
import com.banjii.bot.strategy.TrendCampaignState
import com.banjii.bot.strategy.TrendDownStrategy
import com.banjii.bot.strategy.TrendEpisodeState
import com.banjii.bot.strategy.TrendUpStrategy

class StrategyRouter(
    private val rangeStrategy: RangeStrategy = RangeStrategy(),
    private val trendUpStrategy: TrendUpStrategy = TrendUpStrategy(),
    private val trendDownStrategy: TrendDownStrategy = TrendDownStrategy(),
    private val highVolatilityStrategy: HighVolatilityStrategy = HighVolatilityStrategy(),
) {
    fun generateSignal(
        latestClose: Double,
        indicators: MarketIndicators,
        regime: MarketRegime,
        portfolio: PaperPortfolio,
        rangeBias: RangeBias? = null,
        candles: List<Candle> = emptyList(),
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
    ): StrategyDecision =
        when (regime) {
            MarketRegime.RANGE ->
                rangeStrategy.generateSignal(
                    latestClose = latestClose,
                    indicators = indicators,
                    rangeBias = rangeBias,
                    candles = candles,
                )
            MarketRegime.TREND_UP ->
                trendUpStrategy.generateSignal(
                    latestClose = latestClose,
                    indicators = indicators,
                    portfolio = portfolio,
                    trendUpTargetBtcExposurePercent = trendUpTargetBtcExposurePercent,
                    trendUpStrategyAllocationPercent = trendUpStrategyAllocationPercent,
                    trendUpMaxSmaPremiumPercent = trendUpMaxSmaPremiumPercent,
                    trendEpisodeEnabled = trendEpisodeEnabled,
                    trendEpisodeState = trendEpisodeState,
                    trendEpisodeEntryAllocationPercent = trendEpisodeEntryAllocationPercent,
                    trendEpisodeMaxEntryExposurePercent = trendEpisodeMaxEntryExposurePercent,
                    trendCampaignEnabled = trendCampaignEnabled,
                    trendCampaignState = trendCampaignState,
                    trendCampaignEntryAllocationPercent = trendCampaignEntryAllocationPercent,
                    trendCampaignMaxEntryExposurePercent = trendCampaignMaxEntryExposurePercent,
                )
            MarketRegime.TREND_DOWN ->
                trendDownStrategy.generateSignal(
                    latestClose = latestClose,
                    indicators = indicators,
                )
            MarketRegime.HIGH_VOLATILITY ->
                highVolatilityStrategy.generateSignal(
                    latestClose = latestClose,
                    indicators = indicators,
                )
        }
}
