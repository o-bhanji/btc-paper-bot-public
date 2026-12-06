package com.banjii.bot.model

data class BotExecutionResult(
    val symbol: String,
    val latestPrice: Double,
    val marketRegime: String,
    val tradeSignal: String,
    val riskApproved: Boolean,
    val riskReason: String,
    val portfolioValue: Double,
    val btcExposurePercent: Double,
    val pnl: Double,
    val totalEstimatedCostEur: Double = 0.0,
    val durationMs: Long,
)
