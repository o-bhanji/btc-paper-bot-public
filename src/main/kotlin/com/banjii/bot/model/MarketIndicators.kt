package com.banjii.bot.model

data class MarketIndicators(
    val sma20: Double,
    val volatilityPercent: Double,
    val recentHigh: Double,
    val recentLow: Double,
)
