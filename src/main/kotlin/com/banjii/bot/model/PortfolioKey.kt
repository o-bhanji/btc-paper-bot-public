package com.banjii.bot.model

data class PortfolioKey(
    val symbol: String,
    val executionMode: String,
    val strategyVersion: String,
    val experimentName: String?,
    val trackType: String = "active",
) {
    fun toLegacyPortfolioId(): String =
        when (trackType) {
            "active" -> "$symbol#$executionMode"
            else -> "$symbol#$executionMode#$strategyVersion#${experimentName ?: "none"}#$trackType"
        }
}
