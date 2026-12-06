package com.banjii.bot.bot.track

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.risk.RiskValidationContext
import com.banjii.bot.risk.TradeFailureMemoryEvaluator

object TrackRiskEvaluator {
    fun evaluate(
        request: TrackExecutionRequest,
        strategyDecision: StrategyDecision,
        trackContext: TrackContext,
        dependencies: TrackRuntimeDependencies,
        trendDownTargetBtcExposureOverride: Double? = null,
        sellCooldownMinutesOverride: Long? = null,
        buyCooldownMinutesOverride: Long? = null,
        absoluteMaxBtcExposurePercentOverride: Double? = null,
        policySellCooldownMinutesOverride: Long? = null,
        portfolioOverride: PaperPortfolio? = null,
    ): RiskDecision =
        dependencies.riskEngine.validate(
            context =
                buildRiskValidationContext(
                    request = request,
                    strategyDecision = strategyDecision,
                    trackContext = trackContext,
                    portfolioOverride = portfolioOverride,
                ),
            config =
                request.config.riskEngineConfig().copy(
                    futuresAllowShortFromFlat =
                        request.futuresAllowShortFromFlat &&
                            request.executionMode == ExecutionMode.FUTURES_LIVE &&
                            request.config.futuresLiveProvider.uppercase() == "COINBASE_PERP_INTX",
                    trendDownTargetBtcExposurePercent =
                        trendDownTargetBtcExposureOverride
                            ?: request.config.riskEngineConfig().trendDownTargetBtcExposurePercent,
                    sellCooldownMinutes =
                        sellCooldownMinutesOverride
                            ?: policySellCooldownMinutesOverride
                            ?: request.config.riskEngineConfig().sellCooldownMinutes,
                    buyCooldownMinutes =
                        buyCooldownMinutesOverride
                            ?: request.config.riskEngineConfig().buyCooldownMinutes,
                    absoluteMaxBtcExposurePercent =
                        absoluteMaxBtcExposurePercentOverride
                            ?: request.config.riskEngineConfig().absoluteMaxBtcExposurePercent,
                    trendCampaignRetentionEnabled =
                        request.track.trendCampaignEnabled &&
                            request.campaignConfig.trendCampaignRetentionEnabled,
                ),
        )

    private fun buildRiskValidationContext(
        request: TrackExecutionRequest,
        strategyDecision: StrategyDecision,
        trackContext: TrackContext,
        portfolioOverride: PaperPortfolio?,
    ): RiskValidationContext =
        RiskValidationContext(
            signal = strategyDecision.signal,
            regime = request.marketRegime,
            rangeBias = request.rangeBias,
            indicators = request.indicators,
            portfolio = portfolioOverride ?: trackContext.currentPortfolio,
            latestPrice = request.latestPrice,
            latestApprovedBuy = TrackRecordSelectors.latestApprovedBuy(trackContext.cooldownRecords),
            latestApprovedTrendUpBuy =
                TrackRecordSelectors.latestApprovedTrendUpBuy(
                    trackContext.cooldownRecords,
                ),
            latestApprovedTrendCampaignBuy =
                TrackRecordSelectors.latestApprovedTrendCampaignBuy(
                    trackContext.cooldownRecords,
                ),
            latestApprovedSell = TrackRecordSelectors.latestApprovedSell(trackContext.cooldownRecords),
            tradeFailureMemory = TradeFailureMemoryEvaluator.latest(trackContext.trackRecords),
            trendUpStreak = trendUpStreak(trackContext.cooldownRecords),
            currentTimestamp = request.currentTimestamp,
        )

    private fun trendUpStreak(records: List<DecisionRecord>): Int =
        records
            .asReversed()
            .takeWhile { it.marketRegime == MarketRegime.TREND_UP.name }
            .count()
}
