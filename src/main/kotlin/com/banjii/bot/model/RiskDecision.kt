package com.banjii.bot.model

data class RiskDecision(
    val approved: Boolean,
    val reason: String,
    val tradeAllocationPercentOverride: Double? = null,
)
