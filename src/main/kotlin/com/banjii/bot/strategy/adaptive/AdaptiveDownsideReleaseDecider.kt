package com.banjii.bot.strategy.adaptive

import com.banjii.bot.config.CampaignConfig
import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal

data class AdaptiveDownsideReleaseDecision(
    val signal: TradeSignal,
    val allocationPercentOverride: Double?,
    val trendDownTargetExposureOverride: Double?,
    val sellCooldownMinutesOverride: Long?,
    val attempt: Boolean = false,
    val capBlocked: Boolean = false,
)

private enum class AdaptiveDownsideTier {
    NONE,
    TIER1,
    TIER2,
}

class AdaptiveDownsideReleaseDecider {
    fun decide(
        originalSignal: TradeSignal,
        marketRegime: MarketRegime,
        volatilityPercent: Double,
        historicalRecords: List<DecisionRecord>,
        campaignConfig: CampaignConfig,
    ): AdaptiveDownsideReleaseDecision {
        if (!campaignConfig.adaptiveDownsideReleaseEnabled) return passthrough(originalSignal)

        val trendDownStreak = trendDownStreak(marketRegime, historicalRecords)
        val tier = tierForStreak(trendDownStreak, campaignConfig)
        if (tier == AdaptiveDownsideTier.NONE) return passthrough(originalSignal)

        val previousVol = historicalRecords.lastOrNull()?.volatilityPercent
        val volatilityExpanding = previousVol?.let { volatilityPercent > it } ?: false
        if (campaignConfig.adaptiveDownsideRequireVolatilityExpansion && !volatilityExpanding) {
            return passthrough(originalSignal)
        }
        if (adaptiveSellCountInWindow(historicalRecords) >= campaignConfig.adaptiveDownsideMaxReleaseSignalsPerTrendDownWindow) {
            return passthrough(
                originalSignal,
                capBlocked = true,
            )
        }

        val targetExposureOverride =
            if (tier == AdaptiveDownsideTier.TIER2) {
                campaignConfig.adaptiveDownsideTier2TrendDownTargetBtcExposurePercent
            } else {
                campaignConfig.adaptiveDownsideTier1TrendDownTargetBtcExposurePercent
            }
        val sellCooldownOverride =
            if (tier == AdaptiveDownsideTier.TIER2) {
                campaignConfig.adaptiveDownsideTier2SellCooldownMinutes
            } else {
                campaignConfig.adaptiveDownsideTier1SellCooldownMinutes
            }

        val releaseSignal =
            if (
                campaignConfig.adaptiveDownsideAllowReleaseOnHold &&
                originalSignal == TradeSignal.HOLD
            ) {
                TradeSignal.WOULD_SELL
            } else {
                originalSignal
            }
        val allocationOverride =
            if (releaseSignal == TradeSignal.WOULD_SELL && originalSignal == TradeSignal.HOLD) {
                if (tier == AdaptiveDownsideTier.TIER2) {
                    campaignConfig.adaptiveDownsideTier2ReleaseAllocationPercent
                } else {
                    campaignConfig.adaptiveDownsideTier1ReleaseAllocationPercent
                }
            } else {
                null
            }

        return AdaptiveDownsideReleaseDecision(
            signal = releaseSignal,
            allocationPercentOverride = allocationOverride,
            trendDownTargetExposureOverride = targetExposureOverride,
            sellCooldownMinutesOverride = sellCooldownOverride,
            attempt = releaseSignal == TradeSignal.WOULD_SELL && originalSignal == TradeSignal.HOLD,
        )
    }

    private fun passthrough(
        signal: TradeSignal,
        capBlocked: Boolean = false,
    ): AdaptiveDownsideReleaseDecision =
        AdaptiveDownsideReleaseDecision(
            signal = signal,
            allocationPercentOverride = null,
            trendDownTargetExposureOverride = null,
            sellCooldownMinutesOverride = null,
            attempt = false,
            capBlocked = capBlocked,
        )

    private fun trendDownStreak(
        marketRegime: MarketRegime,
        historicalRecords: List<DecisionRecord>,
    ): Int =
        historicalRecords
            .asReversed()
            .takeWhile { it.marketRegime == MarketRegime.TREND_DOWN.name }
            .count() + if (marketRegime == MarketRegime.TREND_DOWN) 1 else 0

    private fun adaptiveSellCountInWindow(historicalRecords: List<DecisionRecord>): Int =
        historicalRecords
            .asReversed()
            .takeWhile { it.marketRegime == MarketRegime.TREND_DOWN.name }
            .count {
                it.tradeSignal == TradeSignal.WOULD_SELL.name &&
                    it.riskApproved &&
                    it.strategyReason == AdaptiveDownsideReleaseReasons.ADAPTIVE_DOWNSIDE_RELEASE
            }

    private fun tierForStreak(
        streak: Int,
        config: CampaignConfig,
    ): AdaptiveDownsideTier =
        when {
            streak >= config.adaptiveDownsideTier2PersistenceCandles -> AdaptiveDownsideTier.TIER2
            streak >= config.adaptiveDownsideTier1PersistenceCandles -> AdaptiveDownsideTier.TIER1
            else -> AdaptiveDownsideTier.NONE
        }
}
