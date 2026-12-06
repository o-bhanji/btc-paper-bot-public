package com.banjii.bot.execution.futures

internal object CoinbaseExecutionFailureClassifier {
    /**
     * A resting entry that would have crossed the spread. Expected, benign, and not retryable: the
     * order was refused precisely because filling it would have cost the taker fee, so resubmitting
     * immediately would either be refused again or succeed at the price the rejection protected
     * against. The correct response is to skip the cycle.
     *
     * Matched on the substring `POST_ONLY` rather than an exact code, because the venue's spelling
     * for this rejection is not documented and has not yet been observed in a live response.
     */
    const val POST_ONLY_REJECTED = "POST_ONLY_REJECTED"

    fun classify(message: String?): String {
        val raw = message.orEmpty()
        val normalized = raw.uppercase()
        val category =
            when {
                // Checked first, and deliberately: a post-only rejection means the market moved
                // between reading the book and submitting, so the order would have crossed and been
                // filled as a taker. That is the outcome a resting entry exists to prevent, not a
                // fault — but the venue reports it through the same failure channel as a real
                // rejection, and several of the strings below would otherwise swallow it.
                normalized.contains("POST_ONLY") || normalized.contains("POST ONLY") ->
                    POST_ONLY_REJECTED
                normalized.contains("401") ||
                    normalized.contains("UNAUTHORIZED") ||
                    normalized.contains("INVALID API") ||
                    normalized.contains("AUTH") ->
                    "AUTH"
                normalized.contains("429") ||
                    normalized.contains("RATE") ->
                    "RATE_LIMIT"
                normalized.contains("INSUFFICIENT_FUNDS") ||
                    normalized.contains("INVALID_LEVERAGE") ||
                    normalized.contains("INVALID_MARGIN_TYPE") ||
                    normalized.contains("INVALID_REQUEST") ||
                    normalized.contains("UNTRADABLE_PRODUCT") ||
                    normalized.contains("MIN_") ->
                    "EXCHANGE_RULES"
                normalized.contains("TIMED OUT") ||
                    normalized.contains("TIMEOUT") ||
                    normalized.contains("CONNECT") ||
                    normalized.contains("NETWORK") ->
                    "NETWORK"
                normalized.contains("500") ||
                    normalized.contains("502") ||
                    normalized.contains("503") ||
                    normalized.contains("504") ||
                    normalized.contains("UNAVAILABLE") ->
                    "EXCHANGE_UNAVAILABLE"
                else -> "UNKNOWN"
            }
        val reason = raw.ifBlank { "Unknown execution error" }
        return "$category: $reason"
    }

    fun category(classifiedReason: String): String =
        classifiedReason.substringBefore(":", missingDelimiterValue = "UNKNOWN").trim().uppercase()

    fun isRetryable(classifiedReason: String): Boolean =
        when (category(classifiedReason)) {
            "NETWORK", "RATE_LIMIT", "EXCHANGE_UNAVAILABLE" -> true
            else -> false
        }
}
