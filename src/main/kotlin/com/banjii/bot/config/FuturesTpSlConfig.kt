package com.banjii.bot.config

enum class FuturesTpSlMode {
    PARTIAL_TP,
    RUNNER_ONLY,
}

data class FuturesTpSlConfig(
    val enabled: Boolean = false,
    val mode: FuturesTpSlMode = FuturesTpSlMode.PARTIAL_TP,
    val tp1TriggerPercent: Double = 0.6,
    val partialTpFractionPercent: Double = 40.0,
    val breakEvenActivationOffsetPercent: Double = 0.2,
    val profitLockStopPercent: Double = 0.05,
    val preTp1ProfitLockEnabled: Boolean = false,
    val preTp1ProfitLockTriggerPercent: Double = 0.6,
    val preTp1ProfitLockStopOffsetPercent: Double = 0.0,
    val rangeNeutralPreTp1ProfitLockEnabled: Boolean = false,
    val rangeNeutralPreTp1ProfitLockTriggerPercent: Double = 0.35,
    val rangeDriftContinuationPreTp1ProfitLockEnabled: Boolean = false,
    val rangeDriftContinuationPreTp1ProfitLockTriggerPercent: Double = 0.40,
    val rangeDriftReversalPreTp1ProfitLockEnabled: Boolean = false,
    val rangeDriftReversalPreTp1ProfitLockTriggerPercent: Double = 0.40,
    val rangeDriftPreRunnerProfitLockEnabled: Boolean = false,
    val rangeDriftPreRunnerProfitLockTriggerPercent: Double = 0.75,
    val rangeDriftPreRunnerProfitLockStopPercent: Double = 0.25,
    val rangeDriftThesisInvalidationEnabled: Boolean = false,
    val rangeDriftThesisInvalidationMinHoldMinutes: Long = 45,
    val rangeDriftThesisInvalidationMinAdversePnlPercent: Double = 0.35,
    val trailingEnabledInTrendUp: Boolean = true,
    val trailingEnabledInTrendDown: Boolean = true,
    val trailingEnabledInRange: Boolean = false,
    val trailingEnabledInHighVolatility: Boolean = false,
    val skipPartialTpWhenBelowMinSize: Boolean = true,
    val mirrorManualEditsWhenNewer: Boolean = true,
    val syncStopOrdersEnabled: Boolean = false,
)
