package com.banjii.bot.risk

import com.banjii.bot.model.MarketRegime
import java.time.Instant

enum class TradeFailureType {
    FAILED_LONG_THESIS,
    FAILED_SHORT_THESIS,
}

data class TradeFailureMemory(
    val type: TradeFailureType,
    val closedAt: Instant,
    val exitRegime: MarketRegime,
    val exitReason: String,
    val sourceDecisionTimestamp: String,
)
