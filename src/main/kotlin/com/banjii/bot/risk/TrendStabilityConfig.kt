package com.banjii.bot.risk

data class TrendStabilityConfig(
    val enabled: Boolean = false,
    val minScore: Double = 70.0,
    val buyChallengerEnabled: Boolean = false,
    val buyChallengerMinScore: Double = 65.0,
    val buyChallengerMaxScore: Double = 70.0,
    val volatilityMultiplier: Double = 15.0,
    val premiumMultiplier: Double = 40.0,
    val persistenceStep: Double = 8.0,
    val volatilityWeight: Double = 0.45,
    val premiumWeight: Double = 0.35,
    val persistenceWeight: Double = 0.20,
)
