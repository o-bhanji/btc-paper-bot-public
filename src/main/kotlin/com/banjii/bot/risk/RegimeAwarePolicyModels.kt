package com.banjii.bot.risk

import com.banjii.bot.model.MarketRegime

data class PolicyContext(
    val regime: MarketRegime,
    val volatilityPercent: Double,
    val sma20PremiumPercent: Double,
    val trendUpStreak: Int,
    val recentRejectedSellCount: Int,
)

data class PolicyAdjustments(
    val exposureCapMultiplier: Double,
    val sellCooldownMultiplier: Double,
    val buyCooldownMultiplier: Double,
    val trendStabilityMinScoreOffset: Double,
)

data class PolicyTrace(
    val volatilityPressure: Double,
    val trendInstabilityPressure: Double,
    val smaDislocationPressure: Double,
    val downsidePressure: Double,
    val rawPressure: Double,
    val effectivePressure: Double,
    val usedFastAttack: Boolean,
)

data class PolicyState(
    val effectivePressure: Double = 0.0,
)

data class RegimeAwarePolicyConfig(
    val enabled: Boolean = false,
    val logOnly: Boolean = true,
    val applyRegimes: Set<MarketRegime> = setOf(MarketRegime.RANGE, MarketRegime.HIGH_VOLATILITY),
    val applyExposureCap: Boolean = true,
    val applyBuyCooldown: Boolean = false,
    val applySellCooldown: Boolean = false,
    val volatilityWeight: Double = 0.35,
    val trendInstabilityWeight: Double = 0.25,
    val smaDislocationWeight: Double = 0.20,
    val downsideWeight: Double = 0.20,
    val volatilityPressureAtPercent: Double = 4.0,
    val smaDislocationAtPercent: Double = 2.5,
    val trendInstabilityAtStreak: Int = 6,
    val downsidePressureAtRejectedSells: Int = 3,
    val pressureDecayPerCycle: Double = 0.08,
    val maxExposureCapTightening: Double = 0.40,
    val maxSellCooldownIncrease: Double = 2.0,
    val maxBuyCooldownIncrease: Double = 1.5,
    val maxTrendStabilityScoreIncrease: Double = 12.0,
)
