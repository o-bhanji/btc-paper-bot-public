package com.banjii.bot.risk

import com.banjii.bot.model.RiskDecision

data class VenueRiskDecision(
    val venue: VenueRiskTarget,
    val decision: RiskDecision,
)

enum class VenueRiskTarget {
    COINBASE_FUTURES_LIVE,
}
