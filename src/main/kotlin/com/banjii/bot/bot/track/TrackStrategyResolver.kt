package com.banjii.bot.bot.track

import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.strategy.TrendCampaignState

object TrackStrategyResolver {
    fun resolve(
        request: TrackExecutionRequest,
        currentPortfolio: PaperPortfolio,
        trendCampaignState: TrendCampaignState?,
        dependencies: TrackRuntimeDependencies,
    ): StrategyDecision =
        if (request.track.strategyRouterEnabled) {
            dependencies.strategyRouter.generateSignal(
                latestClose = request.latestPrice,
                indicators = request.indicators,
                regime = request.marketRegime,
                rangeBias = request.rangeBias,
                candles = request.candles,
                portfolio = currentPortfolio,
                trendUpTargetBtcExposurePercent = request.strategyConfig.trendUpTargetBtcExposurePercent,
                trendUpStrategyAllocationPercent = request.strategyConfig.trendUpStrategyAllocationPercent,
                trendUpMaxSmaPremiumPercent = request.strategyConfig.trendUpMaxSmaPremiumPercent,
                trendCampaignEnabled =
                    request.track.trendCampaignEnabled &&
                        request.campaignConfig.trendCampaignSingleEntryEnabled,
                trendCampaignState = trendCampaignState,
                trendCampaignEntryAllocationPercent = request.campaignConfig.trendCampaignEntryAllocationPercent,
                trendCampaignMaxEntryExposurePercent = request.campaignConfig.trendCampaignMaxEntryExposurePercent,
            )
        } else {
            dependencies.strategyEngine.generateSignal(
                latestClose = request.latestPrice,
                indicators = request.indicators,
                regime = request.marketRegime,
                rangeBias = request.rangeBias,
                candles = request.candles,
            )
        }
}
