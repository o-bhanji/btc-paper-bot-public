package com.banjii.bot.model

data class StrategyDecision(
    val signal: TradeSignal,
    val reason: String,
    val lowerZone: Double,
    val upperZone: Double,
    val rangePositionPercent: Double,
    val tradeAllocationPercentOverride: Double? = null,
)
