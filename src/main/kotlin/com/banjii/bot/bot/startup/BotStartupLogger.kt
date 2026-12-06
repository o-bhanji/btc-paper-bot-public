package com.banjii.bot.bot.startup

import com.banjii.bot.config.AppConfig
import com.banjii.bot.config.CampaignConfig
import com.banjii.bot.config.ExecutionConfig
import com.banjii.bot.config.StrategyConfig
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.RuntimeDefaults

object BotStartupLogger {
    fun logStartupSummary(
        config: AppConfig,
        executionMode: ExecutionMode,
        strategyConfig: StrategyConfig,
        campaignConfig: CampaignConfig,
        executionConfig: ExecutionConfig,
    ) {
        val futuresInitialStopConfig = executionConfig.futuresInitialStopConfig
        BotLogger.info(
            "Startup config summary: " +
                "symbol=${config.symbol}, " +
                "futuresProductId=${config.futuresProductId}, " +
                "mode=$executionMode, " +
                "strategyVersion=${strategyConfig.strategyVersion}, " +
                "experiment=${strategyConfig.experimentName ?: RuntimeDefaults.NO_EXPERIMENT}, " +
                "strategyRouterEnabled=${strategyConfig.strategyRouterEnabled}, " +
                "trendCampaignEnabled=${campaignConfig.trendCampaignEnabled}, " +
                "tradingEnabled=${executionConfig.tradingEnabled}, " +
                "killSwitchEnabled=${executionConfig.killSwitchEnabled}, " +
                "passiveEntryWaitMinutes=${executionConfig.passiveEntryWaitMinutes}, " +
                "futuresAllowShortFromFlat=${executionConfig.futuresAllowShortFromFlat}, " +
                "futuresRealCostCaptureEnabled=${executionConfig.futuresRealCostCaptureEnabled}, " +
                "futuresFundingSnapshotCaptureEnabled=${executionConfig.futuresFundingSnapshotCaptureEnabled}, " +
                "futuresStopLossPercent=${config.futuresStopLossPercent}, " +
                "futuresContextInitialStopEnabled=${futuresInitialStopConfig.enabled}, " +
                "futuresRangeNeutralLowerEdgeBuyStopLossPercent=" +
                "${futuresInitialStopConfig.rangeNeutralLowerEdgeBuyStopLossPercent}, " +
                "futuresRangeDriftReversalStopLossPercent=" +
                "${futuresInitialStopConfig.rangeDriftReversalStopLossPercent}, " +
                "futuresRangeDriftContinuationStopLossPercent=" +
                "${futuresInitialStopConfig.rangeDriftContinuationStopLossPercent}, " +
                "futuresEthBullishDriftBuyWeakFollowThroughProbationStopLossPercent=" +
                "${futuresInitialStopConfig.ethBullishDriftBuyWeakFollowThroughProbationStopLossPercent}, " +
                "futuresBullishDriftBuyContinuationStopEnabled=" +
                "${futuresInitialStopConfig.bullishDriftBuyContinuationEnabled}, " +
                "futuresRegimeInvalidationPersistenceCycles=" +
                "${config.futuresLifecycleRegimeInvalidationPersistenceCycles}, " +
                "futuresQualityInvalidationEnabled=${config.futuresLifecycleQualityInvalidationEnabled}, " +
                "futuresQualityInvalidationMinHoldMinutes=" +
                "${config.futuresLifecycleQualityInvalidationMinHoldMinutes}, " +
                "futuresQualityInvalidationMinAdversePnlPct=" +
                "${config.futuresLifecycleQualityInvalidationMinAdversePnlPercent}, " +
                "futuresQualityInvalidationPersistenceCycles=" +
                "${config.futuresLifecycleQualityInvalidationPersistenceCycles}, " +
                "futuresStaleUnprotectedExitEnabled=${config.futuresLifecycleStaleUnprotectedExitEnabled}, " +
                "futuresStaleUnprotectedMaxHoldMinutes=${config.futuresLifecycleStaleUnprotectedMaxHoldMinutes}, " +
                "futuresRangeDriftThesisInvalidationEnabled=" +
                "${executionConfig.futuresTpSlConfig.rangeDriftThesisInvalidationEnabled}, " +
                "futuresRangeDriftThesisInvalidationMinHoldMinutes=" +
                "${executionConfig.futuresTpSlConfig.rangeDriftThesisInvalidationMinHoldMinutes}, " +
                "futuresRangeDriftThesisInvalidationMinAdversePnlPct=" +
                "${executionConfig.futuresTpSlConfig.rangeDriftThesisInvalidationMinAdversePnlPercent}, " +
                "futuresTpSlEnabled=${executionConfig.futuresTpSlConfig.enabled}, " +
                "futuresTpSlMode=${executionConfig.futuresTpSlConfig.mode}, " +
                "futuresTp1TriggerPct=${executionConfig.futuresTpSlConfig.tp1TriggerPercent}, " +
                "futuresPartialTpFractionPct=${executionConfig.futuresTpSlConfig.partialTpFractionPercent}, " +
                "futuresBeActivationOffsetPct=${executionConfig.futuresTpSlConfig.breakEvenActivationOffsetPercent}, " +
                "futuresPreTp1ProfitLockEnabled=${executionConfig.futuresTpSlConfig.preTp1ProfitLockEnabled}, " +
                "futuresPreTp1ProfitLockTriggerPct=" +
                "${executionConfig.futuresTpSlConfig.preTp1ProfitLockTriggerPercent}, " +
                "futuresPreTp1ProfitLockStopOffsetPct=" +
                "${executionConfig.futuresTpSlConfig.preTp1ProfitLockStopOffsetPercent}, " +
                "futuresRangeNeutralPreTp1ProfitLockEnabled=" +
                "${executionConfig.futuresTpSlConfig.rangeNeutralPreTp1ProfitLockEnabled}, " +
                "futuresRangeNeutralPreTp1ProfitLockTriggerPct=" +
                "${executionConfig.futuresTpSlConfig.rangeNeutralPreTp1ProfitLockTriggerPercent}, " +
                "futuresRangeDriftContinuationPreTp1ProfitLockEnabled=" +
                "${executionConfig.futuresTpSlConfig.rangeDriftContinuationPreTp1ProfitLockEnabled}, " +
                "futuresRangeDriftContinuationPreTp1ProfitLockTriggerPct=" +
                "${executionConfig.futuresTpSlConfig.rangeDriftContinuationPreTp1ProfitLockTriggerPercent}, " +
                "futuresRangeDriftReversalPreTp1ProfitLockEnabled=" +
                "${executionConfig.futuresTpSlConfig.rangeDriftReversalPreTp1ProfitLockEnabled}, " +
                "futuresRangeDriftReversalPreTp1ProfitLockTriggerPct=" +
                "${executionConfig.futuresTpSlConfig.rangeDriftReversalPreTp1ProfitLockTriggerPercent}, " +
                "futuresRangeDriftPreRunnerProfitLockEnabled=" +
                "${executionConfig.futuresTpSlConfig.rangeDriftPreRunnerProfitLockEnabled}, " +
                "futuresRangeDriftPreRunnerProfitLockTriggerPct=" +
                "${executionConfig.futuresTpSlConfig.rangeDriftPreRunnerProfitLockTriggerPercent}, " +
                "futuresRangeDriftPreRunnerProfitLockStopPct=" +
                "${executionConfig.futuresTpSlConfig.rangeDriftPreRunnerProfitLockStopPercent}, " +
                "futuresTpSlSyncStopOrdersEnabled=${executionConfig.futuresTpSlConfig.syncStopOrdersEnabled}, " +
                "longNeutralBiasOnly=${config.longNeutralBiasOnlyEnabled}, " +
                "bearishRangeBuyFreshSetupResetEnabled=${config.bearishRangeBuyFreshSetupResetEnabled}, " +
                "bearishRangeBuyFreshSetupResetMinLossPct=" +
                "${config.bearishRangeBuyFreshSetupResetMinLossPercent}, " +
                "trendStabilityBuyChallengerEnabled=${config.trendStabilityBuyChallengerEnabled}, " +
                "trendStabilityBuyChallengerMin=${config.trendStabilityBuyChallengerMinScore}, " +
                "trendStabilityBuyChallengerMax=${config.trendStabilityBuyChallengerMaxScore}, " +
                "entryConfidenceShadowPersistEnabled=${config.entryConfidenceShadowPersistEnabled}, " +
                "entryConfidenceV2GateEnabled=${config.entryConfidenceV2LiveGateEnabled}, " +
                "entryConfidenceV2MinBand=${config.entryConfidenceV2LiveGateMinBand}, " +
                "entryConfidenceV3GateActive=" +
                "${config.entryConfidenceV2LiveGateMinBand.equals("V3_CLEAN_ONLY", ignoreCase = true)}, " +
                "entryConfidenceFollowThroughSoft=${config.entryConfidenceFollowThroughSoftEnabled}, " +
                "entryConfidenceV2RangeNeutralBuyExperimentEnabled=" +
                "${config.entryConfidenceV2RangeNeutralBuyExperimentEnabled}, " +
                "entryConfidenceV2RangeNeutralBuyAllowedContext=" +
                "${config.entryConfidenceV2RangeNeutralBuyAllowedContext}, " +
                "entryConfidenceV2RangeNeutralSellExperimentEnabled=" +
                "${config.entryConfidenceV2RangeNeutralSellExperimentEnabled}, " +
                "entryConfidenceV2RangeNeutralSellAllowedContexts=" +
                "${config.entryConfidenceV2RangeNeutralSellAllowedContexts}, " +
                "entryArchetypePolicyEnabled=${config.entryArchetypePolicyEnabled}, " +
                "entryArchetypePolicyLiveEnforcementEnabled=" +
                "${config.entryArchetypePolicyLiveEnforcementEnabled}, " +
                "futuresMultiAssetAllocatorEnabled=" +
                "${executionConfig.futuresMultiAssetExposureAllocatorConfig.enabled}, " +
                "futuresMultiAssetAllocatorAssetMultipliers=" +
                "${executionConfig.futuresMultiAssetExposureAllocatorConfig.assetMultipliers}, " +
                "futuresMultiAssetAllocatorPolicySizing=" +
                "${executionConfig.futuresMultiAssetExposureAllocatorConfig.policySizing}, " +
                "futuresMultiAssetAllocatorPolicyMultipliers=" +
                "${executionConfig.futuresMultiAssetExposureAllocatorConfig.policyMultipliers}, " +
                "futuresMultiAssetAllocatorPolicyMaxLeverage=" +
                "${executionConfig.futuresMultiAssetExposureAllocatorConfig.policyMaxLeverage}, " +
                "futuresMultiAssetAllocatorEdgeSizing=" +
                "${executionConfig.futuresMultiAssetExposureAllocatorConfig.edgeSizing}, " +
                "futuresMultiAssetAllocatorTargetAllocationPercents=" +
                "${executionConfig.futuresMultiAssetExposureAllocatorConfig.targetAllocationPercents}, " +
                "futuresMultiAssetAllocatorSameDirectionMultiplier=" +
                "${executionConfig.futuresMultiAssetExposureAllocatorConfig.sameDirectionExposureMultiplier}, " +
                "futuresMultiAssetAllocatorMaxSameDirectionExposurePct=" +
                "${executionConfig.futuresMultiAssetExposureAllocatorConfig.maxSameDirectionExposurePercent}, " +
                "futuresMultiAssetAllocatorMaxTotalExposurePct=" +
                "${executionConfig.futuresMultiAssetExposureAllocatorConfig.maxTotalExposurePercent}, " +
                "futuresMultiAssetAllocatorAbsoluteMaxNotional=" +
                "${executionConfig.futuresMultiAssetExposureAllocatorConfig.absoluteMaxNotionalEuro}, " +
                "positionGuardianEnabled=${executionConfig.positionGuardianConfig.enabled}, " +
                "positionGuardianMode=${executionConfig.positionGuardianConfig.mode}, " +
                "positionGuardianTickSeconds=${executionConfig.positionGuardianConfig.tickSeconds}, " +
                "positionGuardianMaxActiveMinutes=${executionConfig.positionGuardianConfig.maxActiveMinutes}, " +
                "positionGuardianMinStopImprovementPct=" +
                "${executionConfig.positionGuardianConfig.minStopImprovementPercent}, " +
                "positionGuardianMaxUpdatesPerPosition=" +
                "${executionConfig.positionGuardianConfig.maxUpdatesPerPosition}, " +
                "positionGuardianErrorCooldownSeconds=" +
                executionConfig.positionGuardianConfig.errorCooldownSeconds,
        )
    }

    fun logExecutionModeState(executionMode: ExecutionMode) {
        if (executionMode == ExecutionMode.PAPER) return
        val executionStateMessage =
            when (executionMode) {
                ExecutionMode.DRY_RUN -> "Private execution client is disabled in DRY_RUN mode."
                ExecutionMode.FUTURES_LIVE -> "Private non-futures execution client is disabled in FUTURES_LIVE mode."
                ExecutionMode.PAPER -> "Private execution client is disabled in PAPER mode."
            }
        BotLogger.info("Execution mode is $executionMode. $executionStateMessage")
    }

    fun logExecutableMode() {
        BotLogger.info("Trading flags indicate executable mode.")
    }
}
