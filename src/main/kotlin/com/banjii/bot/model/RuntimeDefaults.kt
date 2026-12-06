package com.banjii.bot.model

object RuntimeDefaults {
    const val STRATEGY_V1_2 = "V1.2"
    const val STRATEGY_C02 = "C02"
    const val NO_EXPERIMENT = "none"
}

fun String.toExecutionModeOrDefault(default: ExecutionMode = ExecutionMode.PAPER): ExecutionMode =
    runCatching { ExecutionMode.valueOf(this.uppercase()) }
        .getOrDefault(default)

fun String.toOrderIntentStatusFromExchange(): OrderIntentStatus =
    when (uppercase()) {
        "FILLED" -> OrderIntentStatus.FILLED
        "PARTIALLY_FILLED" -> OrderIntentStatus.PARTIALLY_FILLED
        "CANCELED", "CANCELLED" -> OrderIntentStatus.CANCELLED
        "EXPIRED", "REJECTED" -> OrderIntentStatus.FAILED
        else -> OrderIntentStatus.SUBMITTED
    }
