package com.banjii.bot.performance

object RejectionReasonNormalizer {
    fun normalize(reason: String): String =
        when {
            reason.startsWith("BTC exposure ") &&
                reason.contains("exceeds maximum allowed threshold") -> "BTC exposure exceeds threshold"
            reason.startsWith("BTC exposure exceeds dynamic buy threshold") ->
                "BTC exposure exceeds dynamic buy threshold"
            reason.startsWith("BTC exposure below dynamic sell threshold") ->
                "BTC exposure below dynamic sell threshold"
            reason.startsWith("BTC exposure exceeds absolute max threshold") ->
                "BTC exposure exceeds absolute max threshold"
            reason == "BTC exposure below sell threshold" -> reason
            reason == "Buy cooldown active" -> reason
            reason == "Trend-up buy cooldown active" -> reason
            reason == "Sell cooldown active" -> reason
            reason == "Range sell suppressed by trend-up exposure retention" -> reason
            reason == "Range sell reduced by trend-up exposure retention" -> reason
            reason == "Range sell reduced by trend episode retention" -> reason
            reason == "Range sell reduced by trend campaign retention" -> reason
            reason == "Grid paused due to market regime" -> reason
            reason == "No trade signal generated" -> reason
            reason == "Volatility too high" -> reason
            reason == "Volatility exceeds risk threshold" -> reason
            reason == "Cannot sell because simulated BTC balance is zero" -> reason
            reason == "BTC exposure exceeds maximum allowed threshold" -> "BTC exposure exceeds threshold"
            else -> "Other"
        }
}
