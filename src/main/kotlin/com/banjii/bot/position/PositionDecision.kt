package com.banjii.bot.position

import com.banjii.bot.model.TradeSignal

data class PositionDecision(
    val signal: TradeSignal,
    val reason: String,
    val tradeAllocationPercentOverride: Double? = null,
)
