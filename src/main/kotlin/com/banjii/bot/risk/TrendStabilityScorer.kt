package com.banjii.bot.risk

import com.banjii.bot.model.MarketIndicators

class TrendStabilityScorer(
    private val config: TrendStabilityConfig = TrendStabilityConfig(),
) {
    companion object {
        private const val SCORE_MAX = 100.0
        private const val SCORE_MIN = 0.0
    }

    fun score(
        indicators: MarketIndicators,
        latestPrice: Double,
        trendUpStreak: Int,
    ): Double {
        val volatilityScore =
            (SCORE_MAX - (indicators.volatilityPercent * config.volatilityMultiplier))
                .coerceIn(SCORE_MIN, SCORE_MAX)
        val premiumPercent =
            if (indicators.sma20 <= 0.0) {
                SCORE_MAX
            } else {
                ((latestPrice - indicators.sma20) / indicators.sma20) * 100.0
            }
        val premiumScore =
            (SCORE_MAX - (premiumPercent.coerceAtLeast(SCORE_MIN) * config.premiumMultiplier))
                .coerceIn(SCORE_MIN, SCORE_MAX)
        val persistenceScore =
            (trendUpStreak * config.persistenceStep)
                .coerceIn(SCORE_MIN, SCORE_MAX)

        return (volatilityScore * config.volatilityWeight) +
            (premiumScore * config.premiumWeight) +
            (persistenceScore * config.persistenceWeight)
    }
}
