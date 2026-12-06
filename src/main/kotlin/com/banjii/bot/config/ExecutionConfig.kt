package com.banjii.bot.config

data class ExecutionConfig(
    val executionMode: String,
    val futuresLiveProvider: String,
    val futuresProductId: String,
    val venueScopedRiskEnabled: Boolean,
    val tradingEnabled: Boolean,
    val killSwitchEnabled: Boolean,
    val futuresLiveEnabled: Boolean,
    val futuresLiveExecutionEnabled: Boolean,
    val futuresLiveDryRunEnabled: Boolean,
    val futuresLiveOrderSubmitEnabled: Boolean,
    val futuresRealCostCaptureEnabled: Boolean = false,
    val futuresFundingSnapshotCaptureEnabled: Boolean = false,
    val futuresAllowShortFromFlat: Boolean = false,
    val futuresLifecycleEnabled: Boolean,
    val futuresLifecycleMaxLossPercent: Double,
    val futuresLifecycleMaxHoldMinutes: Long,
    val futuresLifecycleStaleUnprotectedExitEnabled: Boolean = false,
    val futuresLifecycleStaleUnprotectedMaxHoldMinutes: Long = 0,
    val futuresLifecycleLongInvalidationOnTrendDown: Boolean,
    val futuresLifecycleShortInvalidationOnTrendUp: Boolean,
    val futuresLifecycleQualityInvalidationEnabled: Boolean = false,
    val futuresLifecycleQualityInvalidationMinHoldMinutes: Long = 45,
    val futuresLifecycleQualityInvalidationMinAdversePnlPercent: Double = 0.35,
    val futuresLifecycleQualityInvalidationPersistenceCycles: Int = 3,
    val intxPortfolioUuid: String?,
    val intxAllocateEnabled: Boolean,
    val intxAllocateCurrency: String,
    val futuresMinSizePolicy: String,
    /**
     * Minutes to rest an entry order on the book before the venue expires it. `0` submits a market
     * order, which is what every entry has done to date.
     *
     * From `FPE_WAIT`. Deliberately one integer rather than an enabled flag plus a duration: a
     * timeout of zero already means disabled, and this system carries 84 environment variables per
     * Lambda against a 4KB ceiling. Scheduled for deletion once the passive-entry experiment
     * concludes — see `plans/passive-entry-execution-v1.md`.
     */
    val passiveEntryWaitMinutes: Long = 0,
    val futuresMaxLeverage: Double,
    val futuresMaxNotionalEuro: Double,
    val futuresMultiAssetExposureAllocatorConfig: FuturesMultiAssetExposureAllocatorConfig =
        FuturesMultiAssetExposureAllocatorConfig(),
    val positionGuardianConfig: PositionGuardianConfig = PositionGuardianConfig(),
    val futuresMaxDailyLossEuro: Double,
    val futuresRequireExchangeStopLoss: Boolean,
    val futuresStopLossPercent: Double,
    val futuresInitialStopConfig: FuturesInitialStopConfig = FuturesInitialStopConfig(),
    val futuresTpSlConfig: FuturesTpSlConfig = FuturesTpSlConfig(),
)

data class FuturesMultiAssetExposureAllocatorConfig(
    val enabled: Boolean = false,
    val targetAllocationPercents: String = "",
    val assetMultipliers: String = "BTCEUR:1.00,ETHEUR:1.00,SOLEUR:1.00,XRPEUR:1.00",
    val policySizing: String = "",
    val policyMultipliers: String = "",
    val policyMaxLeverage: String = "",
    val edgeSizing: String = "",
    val sameDirectionExposureMultiplier: Double = 0.50,
    val maxSameDirectionExposurePercent: Double = 60.0,
    val maxTotalExposurePercent: Double = 100.0,
    // Absolute ceiling on a single entry's notional, above the deliberate FMAA_EDGE override of
    // FUT_MAX_NOTIONAL. Inert at current sizing (largest edge target is 1000) and exists only to
    // stop configuration mistakes. See plans/absolute-notional-backstop-v1.md.
    val absoluteMaxNotionalEuro: Double = 2500.0,
)

enum class PositionGuardianMode {
    OBSERVE,
    ENFORCE,
}

data class PositionGuardianConfig(
    val enabled: Boolean = false,
    val mode: PositionGuardianMode = PositionGuardianMode.OBSERVE,
    val tickSeconds: Long = 30,
    val maxActiveMinutes: Long = 360,
    val minStopImprovementPercent: Double = 0.05,
    val maxUpdatesPerPosition: Int = 20,
    val errorCooldownSeconds: Long = 60,
    val premiumEarlyProtectionEnabled: Boolean = false,
    val premiumEarlyProtectionTriggerPercent: Double = 0.22,
    val premiumEarlyProtectionMinNotional: Double = 900.0,
    val premiumEarlyProtectionMinLeverage: Double = 5.0,
)
