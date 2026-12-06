package com.banjii.bot.strategy.campaign

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.MarketRegime

data class CampaignQualityScoreInput(
    val latestPrice: Double,
    val sma20: Double,
    val volatilityPercent: Double,
    val minTrendUpCandles: Int,
    val maxVolatilityPercent: Double,
    val maxSma20PremiumPercent: Double,
    val recentHighVolatilityLookbackCandles: Int,
    val historicalRecords: List<DecisionRecord>,
)

class CampaignQualityScorer {
    fun score(input: CampaignQualityScoreInput): Double {
        if (input.sma20 <= 0.0) return 0.0

        val trendStreak =
            input.historicalRecords
                .asReversed()
                .takeWhile { it.marketRegime == MarketRegime.TREND_UP.name }
                .count() + 1
        val persistenceRatio = (trendStreak.toDouble() / (input.minTrendUpCandles * 2.0)).coerceIn(0.0, 1.0)
        val volatilityRatio = (1.0 - (input.volatilityPercent / input.maxVolatilityPercent)).coerceIn(0.0, 1.0)

        val premiumPercent = ((input.latestPrice - input.sma20) / input.sma20) * 100.0
        val structureRatio =
            if (input.latestPrice < input.sma20) {
                0.0
            } else {
                (1.0 - (premiumPercent / input.maxSma20PremiumPercent)).coerceIn(0.0, 1.0)
            }

        val hasRecentHighVol =
            input.historicalRecords
                .takeLast(input.recentHighVolatilityLookbackCandles)
                .any { it.marketRegime == MarketRegime.HIGH_VOLATILITY.name }
        val stabilityRatio = if (hasRecentHighVol) 0.0 else 1.0

        return ((persistenceRatio + volatilityRatio + structureRatio + stabilityRatio) / 4.0) * 100.0
    }
}
