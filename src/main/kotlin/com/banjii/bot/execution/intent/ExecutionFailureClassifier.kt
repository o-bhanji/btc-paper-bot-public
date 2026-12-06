package com.banjii.bot.execution.intent

internal object ExecutionFailureClassifier {
    fun classify(exception: Throwable): String {
        val message = exception.message.orEmpty()
        val normalized = message.uppercase()

        val category =
            when {
                normalized.contains("STATUS 401") ||
                    normalized.contains("\"CODE\":-2015") ||
                    normalized.contains("INVALID API-KEY") ->
                    "AUTH"

                normalized.contains("STATUS 429") ||
                    normalized.contains("\"CODE\":-1003") ->
                    "RATE_LIMIT"

                normalized.contains("STATUS 400") ||
                    normalized.contains("\"CODE\":-1013") ||
                    normalized.contains("MIN_NOTIONAL") ||
                    normalized.contains("LOT_SIZE") ->
                    "EXCHANGE_RULES"

                normalized.contains("TIMED OUT") ||
                    normalized.contains("CONNECT") ||
                    normalized.contains("NETWORK") ||
                    normalized.contains("UNREACHABLE") ->
                    "NETWORK"

                normalized.contains("STATUS 5") ||
                    normalized.contains("SERVICE UNAVAILABLE") ->
                    "EXCHANGE_UNAVAILABLE"

                else -> "UNKNOWN"
            }

        val reason = if (message.isBlank()) "Unknown execution error" else message
        return "$category: $reason"
    }

    fun category(classifiedReason: String): String =
        classifiedReason.substringBefore(":", missingDelimiterValue = "UNKNOWN").trim().uppercase()

    fun isRetryable(classifiedReason: String): Boolean =
        when (category(classifiedReason)) {
            "NETWORK",
            "RATE_LIMIT",
            "EXCHANGE_UNAVAILABLE",
            -> true
            else -> false
        }
}
