package com.banjii.bot.bot.track

import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.ExposureModel
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RuntimeDefaults
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.risk.PolicyContext
import com.banjii.bot.risk.PolicyState
import com.banjii.bot.risk.RegimeAwarePolicyShaper
import com.banjii.bot.strategy.adaptive.AdaptiveDownsideReleaseDecider
import com.banjii.bot.strategy.adaptive.AdaptiveDownsideReleaseDecision
import com.banjii.bot.strategy.adaptive.AdaptiveDownsideReleaseReasons

class TrackPolicyRiskPreparationUseCase(
    private val adaptiveDownsideReleaseDecider: AdaptiveDownsideReleaseDecider,
    private val regimeAwarePolicyShaper: RegimeAwarePolicyShaper,
) {
    private val policyStateByTrack: MutableMap<String, PolicyState> = mutableMapOf()

    data class PolicyOverrides(
        val absoluteMaxBtcExposurePercentOverride: Double? = null,
        val buyCooldownMinutesOverride: Long? = null,
        val sellCooldownMinutesOverride: Long? = null,
    )

    data class PrepareResult(
        val strategyDecision: StrategyDecision,
        val adaptiveReleaseDecision: AdaptiveDownsideReleaseDecision,
        val effectiveTradeAllocationPercent: Double,
        val policyOverrides: PolicyOverrides,
    )

    fun prepare(
        request: TrackExecutionRequest,
        trackContext: TrackContext,
        strategyDecision: StrategyDecision,
    ): PrepareResult {
        val adaptiveReleaseDecision =
            adaptiveDownsideReleaseDecider.decide(
                originalSignal = strategyDecision.signal,
                marketRegime = request.marketRegime,
                volatilityPercent = request.indicators.volatilityPercent,
                historicalRecords = trackContext.trackRecords,
                campaignConfig = request.campaignConfig,
            )
        val effectiveSignal = adaptiveReleaseDecision.signal
        val effectiveReason =
            if (effectiveSignal == strategyDecision.signal) {
                strategyDecision.reason
            } else {
                AdaptiveDownsideReleaseReasons.ADAPTIVE_DOWNSIDE_RELEASE
            }
        val effectiveStrategyDecision =
            strategyDecision.copy(
                signal = effectiveSignal,
                reason = effectiveReason,
            )
        val effectiveTradeAllocationPercent =
            adaptiveReleaseDecision.allocationPercentOverride
                ?: strategyDecision.tradeAllocationPercentOverride
                ?: request.strategyConfig.tradeAllocationPercent
        val policyOverrides =
            derivePolicyOverrides(
                request = request,
                strategyDecision = effectiveStrategyDecision,
                trackRecords = trackContext.trackRecords,
            )
        logPreRiskContext(
            request = request,
            strategyDecision = effectiveStrategyDecision,
            currentPortfolio = trackContext.currentPortfolio,
        )
        return PrepareResult(
            strategyDecision = effectiveStrategyDecision,
            adaptiveReleaseDecision = adaptiveReleaseDecision,
            effectiveTradeAllocationPercent = effectiveTradeAllocationPercent,
            policyOverrides = policyOverrides,
        )
    }

    private fun logPreRiskContext(
        request: TrackExecutionRequest,
        strategyDecision: StrategyDecision,
        currentPortfolio: PaperPortfolio,
    ) {
        val preRiskExposurePercent = btcExposurePercent(currentPortfolio)
        val balanceFragment =
            if (request.executionMode == ExecutionMode.FUTURES_LIVE) {
                "quoteBalance=${"%.8f".format(currentPortfolio.eurBalance)}, " +
                    "baseExposure=${"%.8f".format(currentPortfolio.btcBalance)}, quoteCcy=USD"
            } else {
                "eur=${"%.8f".format(currentPortfolio.eurBalance)}, " +
                    "btc=${"%.8f".format(currentPortfolio.btcBalance)}"
            }
        BotLogger.info(
            "Pre-risk context: mode=${request.executionMode.name}, trackStrategy=${request.track.strategyVersion}, " +
                "trackExperiment=${request.track.experimentName ?: RuntimeDefaults.NO_EXPERIMENT}, " +
                "portfolioId=${request.track.portfolioId}, signal=${strategyDecision.signal.name}, " +
                "regime=${request.marketRegime.name}, price=${"%.2f".format(request.latestPrice)}, " +
                "$balanceFragment, " +
                "portfolioValue=${"%.8f".format(currentPortfolio.portfolioValue)}, " +
                "exposure=${"%.4f".format(preRiskExposurePercent)}%, ts=${request.currentTimestamp}",
        )
    }

    private fun derivePolicyOverrides(
        request: TrackExecutionRequest,
        strategyDecision: StrategyDecision,
        trackRecords: List<DecisionRecord>,
    ): PolicyOverrides {
        val policyConfig = request.config.regimeAwarePolicyConfig()
        if (!policyConfig.enabled) return PolicyOverrides()
        if (request.marketRegime !in policyConfig.applyRegimes) return PolicyOverrides()

        val trackKey = request.track.portfolioId
        val previousState = policyStateByTrack[trackKey] ?: PolicyState()
        val context =
            PolicyContext(
                regime = request.marketRegime,
                volatilityPercent = request.indicators.volatilityPercent,
                sma20PremiumPercent = sma20PremiumPercent(request.latestPrice, request.indicators.sma20),
                trendUpStreak = trendUpStreak(trackRecords),
                recentRejectedSellCount = recentRejectedSellCount(trackRecords),
            )
        val (adjustments, trace, newState) =
            regimeAwarePolicyShaper.shape(
                context = context,
                config = policyConfig,
                previousState = previousState,
            )
        policyStateByTrack[trackKey] = newState

        BotLogger.info(
            "Regime-aware policy (${if (policyConfig.logOnly) "LOG_ONLY" else "APPLY"}): " +
                "track=$trackKey, signal=${strategyDecision.signal.name}, regime=${request.marketRegime.name}, " +
                "rawPressure=${"%.3f".format(trace.rawPressure)}, " +
                "effectivePressure=${"%.3f".format(trace.effectivePressure)}, " +
                "fastAttack=${trace.usedFastAttack}, " +
                "exposureCapMultiplier=${"%.3f".format(adjustments.exposureCapMultiplier)}, " +
                "buyCooldownMultiplier=${"%.3f".format(adjustments.buyCooldownMultiplier)}, " +
                "sellCooldownMultiplier=${"%.3f".format(adjustments.sellCooldownMultiplier)}, " +
                "trendStabilityOffset=${"%.2f".format(adjustments.trendStabilityMinScoreOffset)}",
        )

        if (policyConfig.logOnly) {
            return PolicyOverrides()
        }
        val baseRiskConfig = request.config.riskEngineConfig()
        val overrides =
            PolicyOverrides(
                absoluteMaxBtcExposurePercentOverride =
                    if (policyConfig.applyExposureCap) {
                        (baseRiskConfig.absoluteMaxBtcExposurePercent * adjustments.exposureCapMultiplier)
                            .coerceAtLeast(0.0)
                    } else {
                        baseRiskConfig.absoluteMaxBtcExposurePercent
                    },
                buyCooldownMinutesOverride =
                    if (policyConfig.applyBuyCooldown) {
                        (baseRiskConfig.buyCooldownMinutes * adjustments.buyCooldownMultiplier)
                            .toLong()
                            .coerceAtLeast(0L)
                    } else {
                        baseRiskConfig.buyCooldownMinutes
                    },
                sellCooldownMinutesOverride =
                    if (policyConfig.applySellCooldown) {
                        (baseRiskConfig.sellCooldownMinutes * adjustments.sellCooldownMultiplier)
                            .toLong()
                            .coerceAtLeast(0L)
                    } else {
                        baseRiskConfig.sellCooldownMinutes
                    },
            )
        BotLogger.info(
            "Regime-aware policy applied: " +
                "track=$trackKey, " +
                "absoluteMaxExposure=${"%.2f".format(overrides.absoluteMaxBtcExposurePercentOverride)}%, " +
                "buyCooldown=${overrides.buyCooldownMinutesOverride}m, " +
                "sellCooldown=${overrides.sellCooldownMinutesOverride}m",
        )
        return overrides
    }

    private fun trendUpStreak(records: List<DecisionRecord>): Int =
        records
            .asReversed()
            .takeWhile { it.marketRegime == MarketRegime.TREND_UP.name }
            .count()

    private fun recentRejectedSellCount(records: List<DecisionRecord>): Int =
        records
            .takeLast(12)
            .count { it.tradeSignal == com.banjii.bot.model.TradeSignal.WOULD_SELL.name && !it.riskApproved }

    private fun sma20PremiumPercent(
        latestPrice: Double,
        sma20: Double,
    ): Double {
        if (sma20 <= 0.0) return 0.0
        return kotlin.math.abs(((latestPrice - sma20) / sma20) * 100.0)
    }

    private fun btcExposurePercent(portfolio: PaperPortfolio): Double =
        ExposureModel.baseAssetExposurePercent(
            baseAssetBalance = portfolio.btcBalance,
            baseAssetPriceInQuote = portfolio.lastPrice,
            totalPortfolioValueInQuote = portfolio.portfolioValue,
        )
}
