package com.banjii.bot.config

import com.banjii.bot.exchange.coinbase.CoinbaseApi
import com.banjii.bot.model.RuntimeDefaults
import com.banjii.bot.risk.DEFAULT_BEARISH_RANGE_BUY_FRESH_SETUP_RESET_MIN_LOSS_PERCENT
import tools.jackson.dataformat.yaml.YAMLMapper
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.nio.file.Files
import java.nio.file.Path

class ConfigLoader(
    private val configFile: Path = Path.of("config.json"),
    private val configProfilesDir: Path = Path.of("config/profiles"),
    private val environmentProvider: () -> Map<String, String> = System::getenv,
) {
    private data class CoreConfig(
        val symbol: String,
        val interval: String,
        val candleLimit: Int,
        val volatilityThresholdPercent: Double,
        val tradeAllocationPercent: Double,
        val initialEurBalance: Double,
        val persistenceMode: String,
    )

    private data class StrategyConfigValues(
        val strategyVersion: String,
        val experimentName: String?,
    )

    private data class ExecutionAndExchangeConfig(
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
        val futuresRealCostCaptureEnabled: Boolean,
        val futuresFundingSnapshotCaptureEnabled: Boolean,
        val futuresLifecycleEnabled: Boolean,
        val futuresLifecycleMaxLossPercent: Double,
        val futuresLifecycleMaxHoldMinutes: Long,
        val futuresLifecycleStaleUnprotectedExitEnabled: Boolean,
        val futuresLifecycleStaleUnprotectedMaxHoldMinutes: Long,
        val futuresLifecycleLongInvalidationOnTrendDown: Boolean,
        val futuresLifecycleShortInvalidationOnTrendUp: Boolean,
        val futuresLifecycleRegimeInvalidationPersistenceCycles: Int,
        val futuresLifecycleQualityInvalidationEnabled: Boolean,
        val futuresLifecycleQualityInvalidationMinHoldMinutes: Long,
        val futuresLifecycleQualityInvalidationMinAdversePnlPercent: Double,
        val futuresLifecycleQualityInvalidationPersistenceCycles: Int,
        val participationConfidenceEnabled: Boolean,
        val participationConfidenceStrongScore: Double,
        val participationConfidenceSoftCollapseScore: Double,
        val participationConfidenceCollapsePersistenceCycles: Int,
        val entryConfidenceVolatilityThresholdPercent: Double,
        val entryConfidenceShadowPersistEnabled: Boolean,
        val entryConfidenceV2LiveGateEnabled: Boolean,
        val entryConfidenceV2LiveGateMinBand: String,
        val entryConfidenceFollowThroughSoftEnabled: Boolean,
        val entryConfidenceV2RangeNeutralBuyExperimentEnabled: Boolean,
        val entryConfidenceV2RangeNeutralBuyAllowedContext: String,
        val entryConfidenceV2RangeNeutralSellExperimentEnabled: Boolean,
        val entryConfidenceV2RangeNeutralSellAllowedContexts: String,
        val entryArchetypePolicyEnabled: Boolean,
        val entryArchetypePolicyLiveEnforcementEnabled: Boolean,
        val intxPortfolioUuid: String?,
        val intxAllocateEnabled: Boolean,
        val intxAllocateCurrency: String,
        val futuresMinSizePolicy: String,
        val passiveEntryWaitMinutes: Long,
        val coinbaseFuturesReconciliationRequired: Boolean,
        val futuresMaxLeverage: Double,
        val futuresMaxNotionalEuro: Double,
        val futuresMultiAssetExposureAllocatorConfig: FuturesMultiAssetExposureAllocatorConfig,
        val positionGuardianConfig: PositionGuardianConfig,
        val futuresMaxDailyLossEuro: Double,
        val futuresRequireExchangeStopLoss: Boolean,
        val futuresStopLossPercent: Double,
        val coinbaseApiKey: String,
        val coinbaseApiSecret: String,
        val coinbaseBaseUrl: String,
    )

    private data class ReportingAndReconciliationConfig(
        val canaryMonitoringWindowHours: Long,
        val canaryMaxExpectedDailyTrades: Int,
        val canaryMaxExpectedExposurePercent: Double,
        val coinbaseFuturesExpectedEurBalance: Double?,
        val coinbaseFuturesExpectedBtcBalance: Double?,
        val coinbaseFuturesExpectedBaselineAt: String?,
        val coinbaseFuturesMaxEurDrift: Double,
        val coinbaseFuturesMaxBtcDrift: Double,
    )

    private data class RiskAndStrategyConfig(
        val maxBtcExposurePercent: Double,
        val buyCooldownMinutes: Long,
        val longNeutralBiasOnlyEnabled: Boolean,
        val bearishRangeBuyFreshSetupResetEnabled: Boolean,
        val bearishRangeBuyFreshSetupResetMinLossPercent: Double,
        val tradingFeePercent: Double,
        val slippagePercent: Double,
        val targetBtcExposurePercent: Double,
        val sellExposureBufferPercent: Double,
        val sellCooldownMinutes: Long,
        val rangeTargetBtcExposurePercent: Double,
        val trendUpTargetBtcExposurePercent: Double,
        val trendDownTargetBtcExposurePercent: Double,
        val highVolatilityTargetBtcExposurePercent: Double,
        val exposureBufferPercent: Double,
        val absoluteMaxBtcExposurePercent: Double,
        val adaptiveExposureGeometryEnabled: Boolean,
        val adaptiveBuyThresholdOffsetPercent: Double,
        val adaptiveSellThresholdOffsetPercent: Double,
        val exposureBandModelEnabled: Boolean,
        val exposureBandBuyThresholdOffsetPercent: Double,
        val exposureBandSellThresholdOffsetPercent: Double,
        val exposureBandRangeBuyThresholdOffsetPercent: Double?,
        val exposureBandRangeSellThresholdOffsetPercent: Double?,
        val exposureBandTrendUpBuyThresholdOffsetPercent: Double?,
        val exposureBandTrendUpSellThresholdOffsetPercent: Double?,
        val exposureBandTrendDownBuyThresholdOffsetPercent: Double?,
        val exposureBandTrendDownSellThresholdOffsetPercent: Double?,
        val exposureBandHighVolBuyThresholdOffsetPercent: Double?,
        val exposureBandHighVolSellThresholdOffsetPercent: Double?,
        val positionRebalancingEnabled: Boolean,
        val rebalanceThresholdPercent: Double,
        val rebalanceAllocationPercent: Double,
        val rebalanceCooldownMinutes: Long,
        val strategyRouterEnabled: Boolean,
        val trendUpStrategyAllocationPercent: Double,
        val trendUpMaxSmaPremiumPercent: Double,
        val trendUpCooldownMinutes: Long,
        val trendUpExposureRetentionEnabled: Boolean,
        val trendUpRetentionPartialSellEnabled: Boolean,
        val trendUpRetentionPartialSellAllocationPercent: Double,
        val trendUpRetentionWindowMinutes: Long,
        val trendUpRetentionFloorPercent: Double,
        val trendUpRetentionAllowSellAbovePercent: Double,
        val trendUpRetentionRequireAboveSma20: Boolean,
        val trendUpRetentionMaxSmaBreakPercent: Double,
        val trendEpisodeEnabled: Boolean,
        val trendEpisodeExitConfirmCandles: Int,
        val trendEpisodeSingleEntryEnabled: Boolean,
        val trendEpisodeEntryAllocationPercent: Double,
        val trendEpisodeMaxEntryExposurePercent: Double,
        val trendEpisodeRetentionEnabled: Boolean,
        val trendEpisodePartialSellAllocationPercent: Double,
        val trendEpisodeRetentionFloorPercent: Double,
        val trendEpisodeRetentionAllowSellAbovePercent: Double,
        val trendEpisodeRetentionWindowMinutes: Long,
        val trendCampaignEnabled: Boolean,
        val trendCampaignMinTrendUpCandles: Int,
        val trendCampaignExitConfirmCandles: Int,
        val trendCampaignCooldownMinutesAfterExit: Long,
        val trendCampaignSingleEntryEnabled: Boolean,
        val trendCampaignEntryAllocationPercent: Double,
        val trendCampaignMaxEntryExposurePercent: Double,
        val trendCampaignRetentionEnabled: Boolean,
        val trendCampaignPartialSellAllocationPercent: Double,
        val trendCampaignRetentionFloorPercent: Double,
        val trendCampaignRetentionAllowSellAbovePercent: Double,
        val trendCampaignRetentionWindowMinutes: Long,
        val campaignQualityScoringEnabled: Boolean,
        val campaignQualityMinScore: Double,
        val campaignQualityMaxVolatilityPercent: Double,
        val campaignQualityMaxSma20PremiumPercent: Double,
        val campaignQualityRecentHighVolatilityLookbackCandles: Int,
        val adaptiveDownsideReleaseEnabled: Boolean,
        val adaptiveDownsideTier1PersistenceCandles: Int,
        val adaptiveDownsideTier2PersistenceCandles: Int,
        val adaptiveDownsideTier1TrendDownTargetBtcExposurePercent: Double,
        val adaptiveDownsideTier2TrendDownTargetBtcExposurePercent: Double,
        val adaptiveDownsideTier1SellCooldownMinutes: Long,
        val adaptiveDownsideTier2SellCooldownMinutes: Long,
        val adaptiveDownsideAllowReleaseOnHold: Boolean,
        val adaptiveDownsideTier1ReleaseAllocationPercent: Double,
        val adaptiveDownsideTier2ReleaseAllocationPercent: Double,
        val adaptiveDownsideRequireVolatilityExpansion: Boolean,
        val adaptiveDownsideMaxReleaseSignalsPerTrendDownWindow: Int,
        val trendStabilityGuardEnabled: Boolean,
        val trendStabilityMinScore: Double,
        val trendStabilityBuyChallengerEnabled: Boolean,
        val trendStabilityBuyChallengerMinScore: Double,
        val trendStabilityBuyChallengerMaxScore: Double,
    )

    private data class RegimeAwarePolicyConfigValues(
        val enabled: Boolean,
        val logOnly: Boolean,
        val applyRegimes: String,
        val applyExposureCap: Boolean,
        val applyBuyCooldown: Boolean,
        val applySellCooldown: Boolean,
        val volatilityWeight: Double,
        val trendInstabilityWeight: Double,
        val smaDislocationWeight: Double,
        val downsideWeight: Double,
        val volatilityPressureAtPercent: Double,
        val smaDislocationAtPercent: Double,
        val trendInstabilityAtStreak: Int,
        val downsidePressureAtRejectedSells: Int,
        val pressureDecayPerCycle: Double,
        val maxExposureCapTightening: Double,
        val maxSellCooldownIncrease: Double,
        val maxBuyCooldownIncrease: Double,
        val maxTrendStabilityScoreIncrease: Double,
    )

    private val objectMapper = jacksonObjectMapper()
    private val yamlMapper = YAMLMapper()

    fun load(): AppConfig {
        val environment = environmentProvider()
        val profileEnvironment = loadProfileEnvironment(environment)
        val mergedEnvironment = mergeEnvironments(profileEnvironment, environment)

        if (ENVIRONMENT_KEYS.any { mergedEnvironment[it].isNullOrBlank().not() }) {
            return validateConfig(loadFromEnvironment(mergedEnvironment))
        }

        if (Files.notExists(configFile)) {
            throw IllegalStateException("Missing config.json. Please create one in the project root.")
        }

        return try {
            val fileConfig: AppConfig = objectMapper.readValue(configFile.toFile())
            validateConfig(fileConfig)
        } catch (exception: Exception) {
            throw IllegalStateException("Invalid config.json format.", exception)
        }
    }

    fun loadFuturesTpSlConfig(): FuturesTpSlConfig {
        val environment = environmentProvider()
        val profileEnvironment = loadProfileEnvironment(environment)
        val mergedEnvironment = mergeEnvironments(profileEnvironment, environment)
        return loadFuturesTpSlConfig(mergedEnvironment)
    }

    fun loadFuturesInitialStopConfig(): FuturesInitialStopConfig {
        val environment = environmentProvider()
        val profileEnvironment = loadProfileEnvironment(environment)
        val mergedEnvironment = mergeEnvironments(profileEnvironment, environment)
        return loadFuturesInitialStopConfig(mergedEnvironment)
    }

    fun loadFuturesAllowShortFromFlat(): Boolean {
        val environment = environmentProvider()
        val profileEnvironment = loadProfileEnvironment(environment)
        val mergedEnvironment = mergeEnvironments(profileEnvironment, environment)
        return mergedEnvironment.optionalBoolean("FUT_ALLOW_SHORT", defaultValue = false)
    }

    private fun validateConfig(config: AppConfig): AppConfig {
        require(config.activeSymbols.size == 1) {
            "Exactly one ACTIVE_SYMBOLS entry is supported for now."
        }
        require(config.activeSymbols.first() == config.symbol) {
            "ACTIVE_SYMBOLS must match SYMBOL during single-asset mode."
        }
        runCatching { config.symbolConfig() }
            .getOrElse { error ->
                throw IllegalStateException(error.message ?: "Invalid futures instrument configuration.", error)
            }

        val mode = config.executionMode.uppercase()
        when (mode) {
            "PAPER", "DRY_RUN", "FUTURES_LIVE" -> {
                // No execution credential requirements.
            }
            else -> {
                throw IllegalStateException(
                    "Unsupported EXECUTION_MODE='$mode'. Expected one of: PAPER, DRY_RUN, FUTURES_LIVE.",
                )
            }
        }

        return config
    }

    private fun loadProfileEnvironment(environment: Map<String, String>): Map<String, String> {
        val profileName = environment["CONFIG_PROFILE"]?.takeIf { it.isNotBlank() } ?: return emptyMap()
        val profilePath = configProfilesDir.resolve("$profileName.yml")
        if (Files.notExists(profilePath)) {
            throw IllegalStateException("Missing config profile: $profilePath")
        }

        return try {
            @Suppress("UNCHECKED_CAST")
            val raw = yamlMapper.readValue(profilePath.toFile(), Map::class.java) as Map<String, Any?>
            raw.mapNotNull { entry ->
                val normalizedValue =
                    when (val value = entry.value) {
                        null -> null
                        is String -> value
                        is Number, is Boolean -> value.toString()
                        else -> null
                    }
                normalizedValue?.let { entry.key to it }
            }.toMap()
        } catch (exception: Exception) {
            throw IllegalStateException("Invalid config profile format: $profilePath", exception)
        }
    }

    private fun mergeEnvironments(
        profileEnvironment: Map<String, String>,
        processEnvironment: Map<String, String>,
    ): Map<String, String> = profileEnvironment + processEnvironment.filterValues { it.isNotBlank() }

    private fun loadFromEnvironment(environment: Map<String, String>): AppConfig =
        try {
            val core = loadCoreConfig(environment)
            val strategyConfig = loadStrategyConfig(environment)
            val executionAndExchange = loadExecutionAndExchangeConfig(environment)
            val reportingAndReconciliation = loadReportingAndReconciliationConfig(environment)
            val riskAndStrategy = loadRiskAndStrategyConfig(environment)
            val regimeAwarePolicy = loadRegimeAwarePolicyConfig(environment)

            AppConfig(
                symbol = core.symbol,
                activeSymbols = loadActiveSymbols(environment, core.symbol),
                interval = core.interval,
                candleLimit = core.candleLimit,
                volatilityThresholdPercent = core.volatilityThresholdPercent,
                tradeAllocationPercent = core.tradeAllocationPercent,
                initialEurBalance = core.initialEurBalance,
                persistenceMode = core.persistenceMode,
                strategyVersion = strategyConfig.strategyVersion,
                experimentName = strategyConfig.experimentName,
                executionMode = executionAndExchange.executionMode,
                futuresLiveProvider = executionAndExchange.futuresLiveProvider,
                futuresProductId = executionAndExchange.futuresProductId,
                venueScopedRiskEnabled = executionAndExchange.venueScopedRiskEnabled,
                tradingEnabled = executionAndExchange.tradingEnabled,
                killSwitchEnabled = executionAndExchange.killSwitchEnabled,
                futuresLiveEnabled = executionAndExchange.futuresLiveEnabled,
                futuresLiveExecutionEnabled = executionAndExchange.futuresLiveExecutionEnabled,
                futuresLiveDryRunEnabled = executionAndExchange.futuresLiveDryRunEnabled,
                futuresLiveOrderSubmitEnabled = executionAndExchange.futuresLiveOrderSubmitEnabled,
                futuresRealCostCaptureEnabled = executionAndExchange.futuresRealCostCaptureEnabled,
                futuresLifecycleEnabled = executionAndExchange.futuresLifecycleEnabled,
                futuresLifecycleMaxLossPercent = executionAndExchange.futuresLifecycleMaxLossPercent,
                futuresLifecycleMaxHoldMinutes = executionAndExchange.futuresLifecycleMaxHoldMinutes,
                futuresLifecycleStaleUnprotectedExitEnabled =
                    executionAndExchange.futuresLifecycleStaleUnprotectedExitEnabled,
                futuresLifecycleStaleUnprotectedMaxHoldMinutes =
                    executionAndExchange.futuresLifecycleStaleUnprotectedMaxHoldMinutes,
                futuresLifecycleLongInvalidationOnTrendDown = executionAndExchange.futuresLifecycleLongInvalidationOnTrendDown,
                futuresLifecycleShortInvalidationOnTrendUp = executionAndExchange.futuresLifecycleShortInvalidationOnTrendUp,
                futuresLifecycleRegimeInvalidationPersistenceCycles =
                    executionAndExchange.futuresLifecycleRegimeInvalidationPersistenceCycles,
                participationConfidenceEnabled = executionAndExchange.participationConfidenceEnabled,
                participationConfidenceStrongScore = executionAndExchange.participationConfidenceStrongScore,
                participationConfidenceSoftCollapseScore = executionAndExchange.participationConfidenceSoftCollapseScore,
                participationConfidenceCollapsePersistenceCycles =
                    executionAndExchange.participationConfidenceCollapsePersistenceCycles,
                entryConfidenceVolatilityThresholdPercent =
                    executionAndExchange.entryConfidenceVolatilityThresholdPercent,
                entryConfidenceShadowPersistEnabled = executionAndExchange.entryConfidenceShadowPersistEnabled,
                entryConfidenceV2LiveGateEnabled = executionAndExchange.entryConfidenceV2LiveGateEnabled,
                entryConfidenceV2LiveGateMinBand = executionAndExchange.entryConfidenceV2LiveGateMinBand,
                entryConfidenceFollowThroughSoftEnabled = executionAndExchange.entryConfidenceFollowThroughSoftEnabled,
                entryConfidenceV2RangeNeutralBuyExperimentEnabled =
                    executionAndExchange.entryConfidenceV2RangeNeutralBuyExperimentEnabled,
                entryConfidenceV2RangeNeutralBuyAllowedContext =
                    executionAndExchange.entryConfidenceV2RangeNeutralBuyAllowedContext,
                entryConfidenceV2RangeNeutralSellExperimentEnabled =
                    executionAndExchange.entryConfidenceV2RangeNeutralSellExperimentEnabled,
                entryConfidenceV2RangeNeutralSellAllowedContexts =
                    executionAndExchange.entryConfidenceV2RangeNeutralSellAllowedContexts,
                intxPortfolioUuid = executionAndExchange.intxPortfolioUuid,
                intxAllocateEnabled = executionAndExchange.intxAllocateEnabled,
                intxAllocateCurrency = executionAndExchange.intxAllocateCurrency,
                futuresMinSizePolicy = executionAndExchange.futuresMinSizePolicy,
                passiveEntryWaitMinutes = executionAndExchange.passiveEntryWaitMinutes,
                coinbaseFuturesReconciliationRequired = executionAndExchange.coinbaseFuturesReconciliationRequired,
                futuresMaxLeverage = executionAndExchange.futuresMaxLeverage,
                futuresMaxNotionalEuro = executionAndExchange.futuresMaxNotionalEuro,
                futuresMaxDailyLossEuro = executionAndExchange.futuresMaxDailyLossEuro,
                futuresRequireExchangeStopLoss = executionAndExchange.futuresRequireExchangeStopLoss,
                futuresStopLossPercent = executionAndExchange.futuresStopLossPercent,
                coinbaseApiKey = executionAndExchange.coinbaseApiKey,
                coinbaseApiSecret = executionAndExchange.coinbaseApiSecret,
                coinbaseBaseUrl = executionAndExchange.coinbaseBaseUrl,
                canaryMonitoringWindowHours = reportingAndReconciliation.canaryMonitoringWindowHours,
                canaryMaxExpectedDailyTrades = reportingAndReconciliation.canaryMaxExpectedDailyTrades,
                canaryMaxExpectedExposurePercent = reportingAndReconciliation.canaryMaxExpectedExposurePercent,
                coinbaseFuturesExpectedEurBalance = reportingAndReconciliation.coinbaseFuturesExpectedEurBalance,
                coinbaseFuturesExpectedBtcBalance = reportingAndReconciliation.coinbaseFuturesExpectedBtcBalance,
                coinbaseFuturesExpectedBaselineAt = reportingAndReconciliation.coinbaseFuturesExpectedBaselineAt,
                coinbaseFuturesMaxEurDrift = reportingAndReconciliation.coinbaseFuturesMaxEurDrift,
                coinbaseFuturesMaxBtcDrift = reportingAndReconciliation.coinbaseFuturesMaxBtcDrift,
                maxBtcExposurePercent = riskAndStrategy.maxBtcExposurePercent,
                buyCooldownMinutes = riskAndStrategy.buyCooldownMinutes,
                tradingFeePercent = riskAndStrategy.tradingFeePercent,
                slippagePercent = riskAndStrategy.slippagePercent,
                targetBtcExposurePercent = riskAndStrategy.targetBtcExposurePercent,
                sellExposureBufferPercent = riskAndStrategy.sellExposureBufferPercent,
                sellCooldownMinutes = riskAndStrategy.sellCooldownMinutes,
                rangeTargetBtcExposurePercent = riskAndStrategy.rangeTargetBtcExposurePercent,
                trendUpTargetBtcExposurePercent = riskAndStrategy.trendUpTargetBtcExposurePercent,
                trendDownTargetBtcExposurePercent = riskAndStrategy.trendDownTargetBtcExposurePercent,
                highVolatilityTargetBtcExposurePercent = riskAndStrategy.highVolatilityTargetBtcExposurePercent,
                exposureBufferPercent = riskAndStrategy.exposureBufferPercent,
                absoluteMaxBtcExposurePercent = riskAndStrategy.absoluteMaxBtcExposurePercent,
                adaptiveExposureGeometryEnabled = riskAndStrategy.adaptiveExposureGeometryEnabled,
                adaptiveBuyThresholdOffsetPercent = riskAndStrategy.adaptiveBuyThresholdOffsetPercent,
                adaptiveSellThresholdOffsetPercent = riskAndStrategy.adaptiveSellThresholdOffsetPercent,
                exposureBandModelEnabled = riskAndStrategy.exposureBandModelEnabled,
                exposureBandBuyThresholdOffsetPercent = riskAndStrategy.exposureBandBuyThresholdOffsetPercent,
                exposureBandSellThresholdOffsetPercent = riskAndStrategy.exposureBandSellThresholdOffsetPercent,
                exposureBandRangeBuyThresholdOffsetPercent = riskAndStrategy.exposureBandRangeBuyThresholdOffsetPercent,
                exposureBandRangeSellThresholdOffsetPercent = riskAndStrategy.exposureBandRangeSellThresholdOffsetPercent,
                exposureBandTrendUpBuyThresholdOffsetPercent = riskAndStrategy.exposureBandTrendUpBuyThresholdOffsetPercent,
                exposureBandTrendUpSellThresholdOffsetPercent = riskAndStrategy.exposureBandTrendUpSellThresholdOffsetPercent,
                exposureBandTrendDownBuyThresholdOffsetPercent = riskAndStrategy.exposureBandTrendDownBuyThresholdOffsetPercent,
                exposureBandTrendDownSellThresholdOffsetPercent = riskAndStrategy.exposureBandTrendDownSellThresholdOffsetPercent,
                exposureBandHighVolBuyThresholdOffsetPercent = riskAndStrategy.exposureBandHighVolBuyThresholdOffsetPercent,
                exposureBandHighVolSellThresholdOffsetPercent = riskAndStrategy.exposureBandHighVolSellThresholdOffsetPercent,
                positionRebalancingEnabled = riskAndStrategy.positionRebalancingEnabled,
                rebalanceThresholdPercent = riskAndStrategy.rebalanceThresholdPercent,
                rebalanceAllocationPercent = riskAndStrategy.rebalanceAllocationPercent,
                rebalanceCooldownMinutes = riskAndStrategy.rebalanceCooldownMinutes,
                strategyRouterEnabled = riskAndStrategy.strategyRouterEnabled,
                trendUpStrategyAllocationPercent = riskAndStrategy.trendUpStrategyAllocationPercent,
                trendUpMaxSmaPremiumPercent = riskAndStrategy.trendUpMaxSmaPremiumPercent,
                trendUpCooldownMinutes = riskAndStrategy.trendUpCooldownMinutes,
                trendUpExposureRetentionEnabled = riskAndStrategy.trendUpExposureRetentionEnabled,
                trendUpRetentionPartialSellEnabled = riskAndStrategy.trendUpRetentionPartialSellEnabled,
                trendUpRetentionPartialSellAllocationPercent = riskAndStrategy.trendUpRetentionPartialSellAllocationPercent,
                trendUpRetentionWindowMinutes = riskAndStrategy.trendUpRetentionWindowMinutes,
                trendUpRetentionFloorPercent = riskAndStrategy.trendUpRetentionFloorPercent,
                trendUpRetentionAllowSellAbovePercent = riskAndStrategy.trendUpRetentionAllowSellAbovePercent,
                trendUpRetentionRequireAboveSma20 = riskAndStrategy.trendUpRetentionRequireAboveSma20,
                trendUpRetentionMaxSmaBreakPercent = riskAndStrategy.trendUpRetentionMaxSmaBreakPercent,
                trendEpisodeEnabled = riskAndStrategy.trendEpisodeEnabled,
                trendEpisodeExitConfirmCandles = riskAndStrategy.trendEpisodeExitConfirmCandles,
                trendEpisodeSingleEntryEnabled = riskAndStrategy.trendEpisodeSingleEntryEnabled,
                trendEpisodeEntryAllocationPercent = riskAndStrategy.trendEpisodeEntryAllocationPercent,
                trendEpisodeMaxEntryExposurePercent = riskAndStrategy.trendEpisodeMaxEntryExposurePercent,
                trendEpisodeRetentionEnabled = riskAndStrategy.trendEpisodeRetentionEnabled,
                trendEpisodePartialSellAllocationPercent = riskAndStrategy.trendEpisodePartialSellAllocationPercent,
                trendEpisodeRetentionFloorPercent = riskAndStrategy.trendEpisodeRetentionFloorPercent,
                trendEpisodeRetentionAllowSellAbovePercent = riskAndStrategy.trendEpisodeRetentionAllowSellAbovePercent,
                trendEpisodeRetentionWindowMinutes = riskAndStrategy.trendEpisodeRetentionWindowMinutes,
                trendCampaignEnabled = riskAndStrategy.trendCampaignEnabled,
                trendCampaignMinTrendUpCandles = riskAndStrategy.trendCampaignMinTrendUpCandles,
                trendCampaignExitConfirmCandles = riskAndStrategy.trendCampaignExitConfirmCandles,
                trendCampaignCooldownMinutesAfterExit = riskAndStrategy.trendCampaignCooldownMinutesAfterExit,
                trendCampaignSingleEntryEnabled = riskAndStrategy.trendCampaignSingleEntryEnabled,
                trendCampaignEntryAllocationPercent = riskAndStrategy.trendCampaignEntryAllocationPercent,
                trendCampaignMaxEntryExposurePercent = riskAndStrategy.trendCampaignMaxEntryExposurePercent,
                trendCampaignRetentionEnabled = riskAndStrategy.trendCampaignRetentionEnabled,
                trendCampaignPartialSellAllocationPercent = riskAndStrategy.trendCampaignPartialSellAllocationPercent,
                trendCampaignRetentionFloorPercent = riskAndStrategy.trendCampaignRetentionFloorPercent,
                trendCampaignRetentionAllowSellAbovePercent = riskAndStrategy.trendCampaignRetentionAllowSellAbovePercent,
                trendCampaignRetentionWindowMinutes = riskAndStrategy.trendCampaignRetentionWindowMinutes,
                campaignQualityScoringEnabled = riskAndStrategy.campaignQualityScoringEnabled,
                campaignQualityMinScore = riskAndStrategy.campaignQualityMinScore,
                campaignQualityMaxVolatilityPercent = riskAndStrategy.campaignQualityMaxVolatilityPercent,
                campaignQualityMaxSma20PremiumPercent = riskAndStrategy.campaignQualityMaxSma20PremiumPercent,
                campaignQualityRecentHighVolatilityLookbackCandles = riskAndStrategy.campaignQualityRecentHighVolatilityLookbackCandles,
                adaptiveDownsideReleaseEnabled = riskAndStrategy.adaptiveDownsideReleaseEnabled,
                adaptiveDownsideTier1PersistenceCandles = riskAndStrategy.adaptiveDownsideTier1PersistenceCandles,
                adaptiveDownsideTier2PersistenceCandles = riskAndStrategy.adaptiveDownsideTier2PersistenceCandles,
                adaptiveDownsideTier1TrendDownTargetBtcExposurePercent =
                    riskAndStrategy.adaptiveDownsideTier1TrendDownTargetBtcExposurePercent,
                adaptiveDownsideTier2TrendDownTargetBtcExposurePercent =
                    riskAndStrategy.adaptiveDownsideTier2TrendDownTargetBtcExposurePercent,
                adaptiveDownsideTier1SellCooldownMinutes = riskAndStrategy.adaptiveDownsideTier1SellCooldownMinutes,
                adaptiveDownsideTier2SellCooldownMinutes = riskAndStrategy.adaptiveDownsideTier2SellCooldownMinutes,
                adaptiveDownsideAllowReleaseOnHold = riskAndStrategy.adaptiveDownsideAllowReleaseOnHold,
                adaptiveDownsideTier1ReleaseAllocationPercent = riskAndStrategy.adaptiveDownsideTier1ReleaseAllocationPercent,
                adaptiveDownsideTier2ReleaseAllocationPercent = riskAndStrategy.adaptiveDownsideTier2ReleaseAllocationPercent,
                adaptiveDownsideRequireVolatilityExpansion = riskAndStrategy.adaptiveDownsideRequireVolatilityExpansion,
                adaptiveDownsideMaxReleaseSignalsPerTrendDownWindow = riskAndStrategy.adaptiveDownsideMaxReleaseSignalsPerTrendDownWindow,
                trendStabilityGuardEnabled = riskAndStrategy.trendStabilityGuardEnabled,
                trendStabilityMinScore = riskAndStrategy.trendStabilityMinScore,
                trendStabilityBuyChallengerEnabled = riskAndStrategy.trendStabilityBuyChallengerEnabled,
                trendStabilityBuyChallengerMinScore = riskAndStrategy.trendStabilityBuyChallengerMinScore,
                trendStabilityBuyChallengerMaxScore = riskAndStrategy.trendStabilityBuyChallengerMaxScore,
                regimeAware =
                    RegimeAwareSettings(
                        policyEnabled = regimeAwarePolicy.enabled,
                        policyLogOnly = regimeAwarePolicy.logOnly,
                        applyRegimes = regimeAwarePolicy.applyRegimes,
                        applyExposureCap = regimeAwarePolicy.applyExposureCap,
                        applyBuyCooldown = regimeAwarePolicy.applyBuyCooldown,
                        applySellCooldown = regimeAwarePolicy.applySellCooldown,
                        volatilityWeight = regimeAwarePolicy.volatilityWeight,
                        trendInstabilityWeight = regimeAwarePolicy.trendInstabilityWeight,
                        smaDislocationWeight = regimeAwarePolicy.smaDislocationWeight,
                        downsideWeight = regimeAwarePolicy.downsideWeight,
                        volatilityPressureAtPercent = regimeAwarePolicy.volatilityPressureAtPercent,
                        smaDislocationAtPercent = regimeAwarePolicy.smaDislocationAtPercent,
                        trendInstabilityAtStreak = regimeAwarePolicy.trendInstabilityAtStreak,
                        downsidePressureAtRejectedSells = regimeAwarePolicy.downsidePressureAtRejectedSells,
                        pressureDecayPerCycle = regimeAwarePolicy.pressureDecayPerCycle,
                        maxExposureCapTightening = regimeAwarePolicy.maxExposureCapTightening,
                        maxSellCooldownIncrease = regimeAwarePolicy.maxSellCooldownIncrease,
                        maxBuyCooldownIncrease = regimeAwarePolicy.maxBuyCooldownIncrease,
                        maxTrendStabilityScoreIncrease = regimeAwarePolicy.maxTrendStabilityScoreIncrease,
                    ),
            ).also { appConfig ->
                appConfig.longNeutralBiasOnlyEnabled = riskAndStrategy.longNeutralBiasOnlyEnabled
                appConfig.bearishRangeBuyFreshSetupResetEnabled =
                    riskAndStrategy.bearishRangeBuyFreshSetupResetEnabled
                appConfig.bearishRangeBuyFreshSetupResetMinLossPercent =
                    riskAndStrategy.bearishRangeBuyFreshSetupResetMinLossPercent
                appConfig.futuresLifecycleQualityInvalidationEnabled =
                    executionAndExchange.futuresLifecycleQualityInvalidationEnabled
                appConfig.futuresLifecycleQualityInvalidationMinHoldMinutes =
                    executionAndExchange.futuresLifecycleQualityInvalidationMinHoldMinutes
                appConfig.futuresLifecycleQualityInvalidationMinAdversePnlPercent =
                    executionAndExchange.futuresLifecycleQualityInvalidationMinAdversePnlPercent
                appConfig.futuresLifecycleQualityInvalidationPersistenceCycles =
                    executionAndExchange.futuresLifecycleQualityInvalidationPersistenceCycles
                appConfig.futuresFundingSnapshotCaptureEnabled =
                    executionAndExchange.futuresFundingSnapshotCaptureEnabled
                appConfig.entryArchetypePolicyEnabled =
                    executionAndExchange.entryArchetypePolicyEnabled
                appConfig.entryArchetypePolicyLiveEnforcementEnabled =
                    executionAndExchange.entryArchetypePolicyLiveEnforcementEnabled
                appConfig.futuresMultiAssetExposureAllocatorRuntimeConfig =
                    executionAndExchange.futuresMultiAssetExposureAllocatorConfig
                appConfig.positionGuardianRuntimeConfig =
                    executionAndExchange.positionGuardianConfig
            }
        } catch (exception: Exception) {
            throw IllegalStateException("Invalid environment configuration.", exception)
        }

    private fun loadActiveSymbols(
        environment: Map<String, String>,
        fallbackSymbol: String,
    ): List<String> {
        val raw = environment["ACTIVE_SYMBOLS"]?.trim().orEmpty()
        if (raw.isBlank()) {
            return listOf(fallbackSymbol)
        }

        return raw
            .split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .ifEmpty { listOf(fallbackSymbol) }
    }

    private fun loadCoreConfig(environment: Map<String, String>): CoreConfig =
        CoreConfig(
            symbol = environment.required("SYMBOL"),
            interval = environment.required("INTERVAL"),
            candleLimit = environment.required("CANDLE_LIMIT").toInt(),
            volatilityThresholdPercent = environment.required("VOLATILITY_THRESHOLD_PERCENT").toDouble(),
            tradeAllocationPercent = environment.required("TRADE_ALLOCATION_PERCENT").toDouble(),
            initialEurBalance = environment.required("INITIAL_EUR_BALANCE").toDouble(),
            persistenceMode = environment.required("PERSISTENCE_MODE"),
        )

    private fun loadStrategyConfig(environment: Map<String, String>): StrategyConfigValues =
        StrategyConfigValues(
            strategyVersion = environment.optionalString("STRATEGY_VERSION", defaultValue = RuntimeDefaults.STRATEGY_V1_2),
            experimentName = environment.optionalNullableString("EXPERIMENT_NAME"),
        )

    private fun loadExecutionAndExchangeConfig(environment: Map<String, String>): ExecutionAndExchangeConfig =
        ExecutionAndExchangeConfig(
            executionMode = environment.optionalString("EXECUTION_MODE", defaultValue = "PAPER"),
            futuresLiveProvider = environment.optionalString("FUTURES_LIVE_PROVIDER", defaultValue = "COINBASE_PERP_INTX"),
            futuresProductId = environment.optionalString("FUTURES_PRODUCT_ID", defaultValue = "BTC-PERP-INTX"),
            venueScopedRiskEnabled = environment.optionalBoolean("VENUE_SCOPED_RISK_ENABLED", defaultValue = false),
            tradingEnabled = environment.optionalBoolean("TRADING_ENABLED", defaultValue = false),
            killSwitchEnabled = environment.optionalBoolean("KILL_SWITCH_ENABLED", defaultValue = true),
            futuresLiveEnabled = environment.optionalBoolean("FUTURES_LIVE_ENABLED", defaultValue = false),
            futuresLiveExecutionEnabled = environment.optionalBoolean("FUTURES_LIVE_EXECUTION_ENABLED", defaultValue = false),
            futuresLiveDryRunEnabled = environment.optionalBoolean("FUTURES_LIVE_DRY_RUN_ENABLED", defaultValue = true),
            futuresLiveOrderSubmitEnabled = environment.optionalBoolean("FUTURES_LIVE_ORDER_SUBMIT_ENABLED", defaultValue = false),
            futuresRealCostCaptureEnabled =
                environment.optionalBoolean("FUTURES_REAL_COST_CAPTURE_ENABLED", defaultValue = false),
            futuresFundingSnapshotCaptureEnabled =
                environment.optionalBoolean("FUTURES_FUNDING_SNAPSHOT_CAPTURE_ENABLED", defaultValue = false),
            futuresLifecycleEnabled = environment.optionalBoolean("FUTURES_LIFECYCLE_ENABLED", defaultValue = false),
            futuresLifecycleMaxLossPercent = environment.optionalDouble("FUTURES_LIFECYCLE_MAX_LOSS_PERCENT", defaultValue = 0.0),
            futuresLifecycleMaxHoldMinutes = environment.optionalLong("FUTURES_LIFECYCLE_MAX_HOLD_MINUTES", defaultValue = 0),
            futuresLifecycleStaleUnprotectedExitEnabled =
                environment.optionalBoolean(
                    "FUTURES_LIFECYCLE_STALE_UNPROTECTED_EXIT_ENABLED",
                    defaultValue =
                        environment.optionalBoolean(
                            "FLC_STALE_UNPROT_EXIT",
                            defaultValue = environment.optionalLong("FLC_STALE_UNPROT_MIN", defaultValue = 0) > 0,
                        ),
                ),
            futuresLifecycleStaleUnprotectedMaxHoldMinutes =
                environment.optionalLong(
                    "FUTURES_LIFECYCLE_STALE_UNPROTECTED_MAX_HOLD_MINUTES",
                    defaultValue =
                        environment.optionalLong(
                            "FLC_STALE_UNPROT_MAX_MIN",
                            defaultValue = environment.optionalLong("FLC_STALE_UNPROT_MIN", defaultValue = 0),
                        ),
                )
                    .coerceAtLeast(0),
            futuresLifecycleLongInvalidationOnTrendDown =
                environment.optionalBoolean("FUTURES_LIFECYCLE_LONG_INVALIDATION_ON_TREND_DOWN", defaultValue = true),
            futuresLifecycleShortInvalidationOnTrendUp =
                environment.optionalBoolean("FUTURES_LIFECYCLE_SHORT_INVALIDATION_ON_TREND_UP", defaultValue = true),
            futuresLifecycleRegimeInvalidationPersistenceCycles =
                environment.optionalInt("FUTURES_LIFECYCLE_REGIME_INVALIDATION_PERSISTENCE_CYCLES", defaultValue = 1)
                    .coerceAtLeast(1),
            futuresLifecycleQualityInvalidationEnabled =
                environment.optionalBoolean("FUTURES_LIFECYCLE_QUALITY_INVALIDATION_ENABLED", defaultValue = false),
            futuresLifecycleQualityInvalidationMinHoldMinutes =
                environment.optionalLong("FUTURES_LIFECYCLE_QUALITY_INVALIDATION_MIN_HOLD_MINUTES", defaultValue = 45)
                    .coerceAtLeast(0),
            futuresLifecycleQualityInvalidationMinAdversePnlPercent =
                environment.optionalDouble(
                    "FUTURES_LIFECYCLE_QUALITY_INVALIDATION_MIN_ADVERSE_PNL_PERCENT",
                    defaultValue = 0.35,
                ).coerceAtLeast(0.0),
            futuresLifecycleQualityInvalidationPersistenceCycles =
                environment.optionalInt(
                    "FUTURES_LIFECYCLE_QUALITY_INVALIDATION_PERSISTENCE_CYCLES",
                    defaultValue = 3,
                ).coerceAtLeast(1),
            participationConfidenceEnabled =
                environment.optionalBoolean("PARTICIPATION_CONFIDENCE_ENABLED", defaultValue = false),
            participationConfidenceStrongScore =
                environment.optionalDouble("PARTICIPATION_CONFIDENCE_STRONG_SCORE", defaultValue = 75.0),
            participationConfidenceSoftCollapseScore =
                environment.optionalDouble("PARTICIPATION_CONFIDENCE_SOFT_COLLAPSE_SCORE", defaultValue = 35.0),
            participationConfidenceCollapsePersistenceCycles =
                environment.optionalInt("PARTICIPATION_CONFIDENCE_COLLAPSE_PERSISTENCE_CYCLES", defaultValue = 2),
            // Scorer-only; must not be confused with VOLATILITY_THRESHOLD_PERCENT, which also
            // drives RegimeDetector. Defaults to the same 3.0 so this stays behaviour-neutral.
            // Short alias EC_VOL_T exists because SOL and the guardian sit within ~20 bytes of
            // Lambda's 4KB environment limit; the long name alone overflows them. Same fallback
            // pattern as EC_V2_GATE / EC_V2_MIN.
            entryConfidenceVolatilityThresholdPercent =
                environment.optionalDouble(
                    "ENTRY_CONFIDENCE_VOLATILITY_THRESHOLD_PERCENT",
                    defaultValue =
                        environment.optionalDouble(
                            "EC_VOL_T",
                            defaultValue = DEFAULT_ENTRY_CONFIDENCE_VOLATILITY_THRESHOLD_PERCENT,
                        ),
                ),
            entryConfidenceShadowPersistEnabled =
                environment.optionalBoolean("ENTRY_CONFIDENCE_SHADOW_PERSIST_ENABLED", defaultValue = false),
            entryConfidenceV2LiveGateEnabled =
                environment.optionalBoolean(
                    "ENTRY_CONFIDENCE_V2_LIVE_GATE_ENABLED",
                    defaultValue = environment.optionalBoolean("EC_V2_GATE", defaultValue = false),
                ),
            entryConfidenceV2LiveGateMinBand =
                environment.optionalString(
                    "ENTRY_CONFIDENCE_V2_LIVE_GATE_MIN_BAND",
                    defaultValue = environment.optionalString("EC_V2_MIN", defaultValue = "NEUTRAL"),
                ),
            // Absent means today's behaviour, so a missing variable can never loosen the gate.
            entryConfidenceFollowThroughSoftEnabled =
                environment.optionalBoolean("EC_FT_SOFT", defaultValue = false),
            entryConfidenceV2RangeNeutralBuyExperimentEnabled =
                environment.optionalBoolean(
                    "ENTRY_CONFIDENCE_V2_RANGE_NEUTRAL_BUY_EXPERIMENT_ENABLED",
                    defaultValue =
                        environment.optionalBoolean(
                            "EC_V2_RANGE_NEUTRAL_BUY_EXPERIMENT",
                            defaultValue = environment.optionalBoolean("EC_RN_BUY", defaultValue = false),
                        ),
                ),
            entryConfidenceV2RangeNeutralBuyAllowedContext =
                environment.optionalString(
                    "ENTRY_CONFIDENCE_V2_RANGE_NEUTRAL_BUY_ALLOWED_CONTEXT",
                    defaultValue =
                        environment.optionalString(
                            "EC_V2_RANGE_NEUTRAL_BUY_CONTEXT",
                            defaultValue = "LOWER_EDGE_STABILIZING",
                        ),
                ),
            entryConfidenceV2RangeNeutralSellExperimentEnabled =
                environment.optionalBoolean(
                    "ENTRY_CONFIDENCE_V2_RANGE_NEUTRAL_SELL_EXPERIMENT_ENABLED",
                    defaultValue =
                        environment.optionalBoolean(
                            "EC_V2_RANGE_NEUTRAL_SELL_EXPERIMENT",
                            defaultValue = environment.optionalBoolean("EC_RN_SELL", defaultValue = false),
                        ),
                ),
            entryConfidenceV2RangeNeutralSellAllowedContexts =
                environment.optionalString(
                    "ENTRY_CONFIDENCE_V2_RANGE_NEUTRAL_SELL_ALLOWED_CONTEXTS",
                    defaultValue =
                        environment.optionalString(
                            "EC_V2_RANGE_NEUTRAL_SELL_CONTEXTS",
                            defaultValue = "UPPER_EDGE_REJECTION,UPPER_EDGE_BREAKOUT",
                        ),
                ),
            entryArchetypePolicyEnabled =
                environment.optionalBoolean("ENTRY_ARCHETYPE_POLICY_ENABLED", defaultValue = false),
            entryArchetypePolicyLiveEnforcementEnabled =
                environment.optionalBoolean("ENTRY_ARCHETYPE_POLICY_LIVE_ENFORCEMENT_ENABLED", defaultValue = false),
            intxPortfolioUuid = environment.optionalNullableString("INTX_PORTFOLIO_UUID"),
            intxAllocateEnabled = environment.optionalBoolean("INTX_ALLOCATE_ENABLED", defaultValue = false),
            intxAllocateCurrency = environment.optionalString("INTX_ALLOCATE_CURRENCY", defaultValue = "USD"),
            futuresMinSizePolicy = environment.optionalString("FUTURES_MIN_SIZE_POLICY", defaultValue = "SKIP"),
            passiveEntryWaitMinutes = environment.passiveEntryWaitMinutes(),
            coinbaseFuturesReconciliationRequired =
                environment.optionalBoolean("COINBASE_FUTURES_RECONCILIATION_REQUIRED", defaultValue = true),
            futuresMaxLeverage = environment.optionalDouble("FUT_MAX_LEV", defaultValue = 1.10),
            futuresMaxNotionalEuro = environment.optionalDouble("FUT_MAX_NOTIONAL", defaultValue = 200.0),
            futuresMultiAssetExposureAllocatorConfig =
                FuturesMultiAssetExposureAllocatorConfig(
                    enabled =
                        environment.optionalBoolean(
                            "FUTURES_MULTI_ASSET_ALLOCATOR_ENABLED",
                            defaultValue = false,
                        ),
                    assetMultipliers =
                        environment.optionalString(
                            "FUTURES_MULTI_ASSET_ALLOCATOR_ASSET_MULTIPLIERS",
                            defaultValue = "BTCEUR:1.00,ETHEUR:1.00,SOLEUR:1.00,XRPEUR:1.00",
                        ),
                    policySizing =
                        environment.optionalString(
                            "FAP",
                            defaultValue =
                                environment.optionalString(
                                    "FUTURES_ALLOC_POLICY_SIZING",
                                    defaultValue = "",
                                ),
                        ),
                    policyMultipliers =
                        environment.optionalString(
                            "FUTURES_MULTI_ASSET_ALLOCATOR_POLICY_MULTIPLIERS",
                            defaultValue = "",
                        ),
                    policyMaxLeverage =
                        environment.optionalString(
                            "FUTURES_MULTI_ASSET_ALLOCATOR_POLICY_MAX_LEVERAGE",
                            defaultValue = "",
                        ),
                    edgeSizing =
                        environment.optionalString(
                            "FUTURES_MULTI_ASSET_ALLOCATOR_EDGE_SIZING",
                            defaultValue = environment.optionalString("FMAA_EDGE", defaultValue = ""),
                        ),
                    targetAllocationPercents =
                        environment.optionalString(
                            "FUTURES_MULTI_ASSET_ALLOCATOR_TARGET_ALLOCATION_PERCENTS",
                            defaultValue = "",
                        ),
                    sameDirectionExposureMultiplier =
                        environment.optionalDouble(
                            "FUTURES_MULTI_ASSET_ALLOCATOR_SAME_DIRECTION_MULTIPLIER",
                            defaultValue = 0.50,
                        ),
                    maxSameDirectionExposurePercent =
                        environment.optionalDouble(
                            "FUTURES_MULTI_ASSET_ALLOCATOR_MAX_SAME_DIRECTION_EXPOSURE_PERCENT",
                            defaultValue = 60.0,
                        ),
                    maxTotalExposurePercent =
                        environment.optionalDouble(
                            "FUTURES_MULTI_ASSET_ALLOCATOR_MAX_TOTAL_EXPOSURE_PERCENT",
                            defaultValue = 100.0,
                        ),
                    absoluteMaxNotionalEuro =
                        environment.optionalDouble(
                            "FUTURES_MULTI_ASSET_ALLOCATOR_ABSOLUTE_MAX_NOTIONAL",
                            defaultValue = environment.optionalDouble("FMAA_ABS_MAX_NOTIONAL", defaultValue = 2500.0),
                        ),
                ),
            positionGuardianConfig =
                PositionGuardianConfig(
                    enabled =
                        environment.optionalBoolean(
                            "PG_ENABLED",
                            defaultValue =
                                environment.optionalBoolean(
                                    "POSITION_GUARDIAN_ENABLED",
                                    defaultValue = false,
                                ),
                        ),
                    mode =
                        environment.optionalGuardianMode(
                            key = "PG_MODE",
                            fallbackKey = "POSITION_GUARDIAN_MODE",
                            defaultValue = PositionGuardianMode.OBSERVE,
                        ),
                    tickSeconds =
                        environment.optionalLong(
                            "PG_TICK_SECONDS",
                            defaultValue = environment.optionalLong("POSITION_GUARDIAN_TICK_SECONDS", defaultValue = 30),
                        )
                            .coerceAtLeast(5),
                    maxActiveMinutes =
                        environment.optionalLong("POSITION_GUARDIAN_MAX_ACTIVE_MINUTES", defaultValue = 360)
                            .coerceAtLeast(1),
                    minStopImprovementPercent =
                        environment.optionalDouble(
                            "POSITION_GUARDIAN_MIN_STOP_IMPROVEMENT_PERCENT",
                            defaultValue = 0.05,
                        ).coerceAtLeast(0.0),
                    maxUpdatesPerPosition =
                        environment.optionalInt(
                            "PG_MAX_UPDATES",
                            defaultValue =
                                environment.optionalInt(
                                    "POSITION_GUARDIAN_MAX_UPDATES_PER_POSITION",
                                    defaultValue = 20,
                                ),
                        )
                            .coerceAtLeast(1),
                    errorCooldownSeconds =
                        environment.optionalLong("POSITION_GUARDIAN_ERROR_COOLDOWN_SECONDS", defaultValue = 60)
                            .coerceAtLeast(1),
                    premiumEarlyProtectionEnabled =
                        environment.optionalBoolean(
                            "PEP",
                            defaultValue =
                                environment.optionalBoolean(
                                    "PG_PEP_ENABLED",
                                    defaultValue =
                                        environment.optionalBoolean(
                                            "POSITION_GUARDIAN_PREMIUM_EARLY_PROTECTION_ENABLED",
                                            defaultValue = false,
                                        ),
                                ),
                        ),
                    premiumEarlyProtectionTriggerPercent =
                        environment.optionalDouble(
                            "PEP_T",
                            defaultValue =
                                environment.optionalDouble(
                                    "PG_PEP_TRIGGER",
                                    defaultValue =
                                        environment.optionalDouble(
                                            "POSITION_GUARDIAN_PREMIUM_EARLY_PROTECTION_TRIGGER_PERCENT",
                                            defaultValue = 0.22,
                                        ),
                                ),
                        ).coerceAtLeast(0.0),
                    premiumEarlyProtectionMinNotional =
                        environment.optionalDouble(
                            "PEP_N",
                            defaultValue =
                                environment.optionalDouble(
                                    "PG_PEP_MIN_NOTIONAL",
                                    defaultValue =
                                        environment.optionalDouble(
                                            "POSITION_GUARDIAN_PREMIUM_EARLY_PROTECTION_MIN_NOTIONAL",
                                            defaultValue = 900.0,
                                        ),
                                ),
                        ).coerceAtLeast(0.0),
                    premiumEarlyProtectionMinLeverage =
                        environment.optionalDouble(
                            "PEP_L",
                            defaultValue =
                                environment.optionalDouble(
                                    "PG_PEP_MIN_LEV",
                                    defaultValue =
                                        environment.optionalDouble(
                                            "POSITION_GUARDIAN_PREMIUM_EARLY_PROTECTION_MIN_LEVERAGE",
                                            defaultValue = 5.0,
                                        ),
                                ),
                        ).coerceAtLeast(0.0),
                ),
            futuresMaxDailyLossEuro = environment.optionalDouble("FUT_MAX_DAILY_LOSS", defaultValue = 25.0),
            futuresRequireExchangeStopLoss =
                environment.optionalBoolean("FUTURES_REQUIRE_EXCHANGE_STOP_LOSS", defaultValue = true),
            futuresStopLossPercent = environment.optionalDouble("FUTURES_STOP_LOSS_PERCENT", defaultValue = 1.5),
            coinbaseApiKey = environment["COINBASE_API_KEY"].orEmpty(),
            coinbaseApiSecret = environment["COINBASE_API_SECRET"].orEmpty(),
            coinbaseBaseUrl =
                environment.optionalString(
                    "FUTURES_LIVE_BASE_URL",
                    defaultValue = CoinbaseApi.BASE_URL,
                ),
        )

    private fun loadReportingAndReconciliationConfig(environment: Map<String, String>): ReportingAndReconciliationConfig =
        ReportingAndReconciliationConfig(
            canaryMonitoringWindowHours =
                environment.optionalLong(
                    "CANARY_MONITORING_WINDOW_HOURS",
                    defaultValue = 24L,
                ),
            canaryMaxExpectedDailyTrades =
                environment.optionalInt(
                    "CANARY_MAX_EXPECTED_DAILY_TRADES",
                    defaultValue = 8,
                ),
            canaryMaxExpectedExposurePercent =
                environment.optionalDouble(
                    "CANARY_MAX_EXPECTED_EXPOSURE_PERCENT",
                    defaultValue = 75.0,
                ),
            coinbaseFuturesExpectedEurBalance = environment["COINBASE_FUTURES_EXPECTED_EUR_BALANCE"]?.toDoubleOrNull(),
            coinbaseFuturesExpectedBtcBalance = environment["COINBASE_FUTURES_EXPECTED_BTC_BALANCE"]?.toDoubleOrNull(),
            coinbaseFuturesExpectedBaselineAt = environment["COINBASE_FUTURES_EXPECTED_BASELINE_AT"],
            coinbaseFuturesMaxEurDrift = environment.optionalDouble("COINBASE_FUTURES_MAX_EUR_DRIFT", defaultValue = 5.0),
            coinbaseFuturesMaxBtcDrift = environment.optionalDouble("COINBASE_FUTURES_MAX_BTC_DRIFT", defaultValue = 0.0001),
        )

    private fun loadRiskAndStrategyConfig(environment: Map<String, String>): RiskAndStrategyConfig =
        RiskAndStrategyConfig(
            maxBtcExposurePercent = environment.required("MAX_BTC_EXPOSURE_PERCENT").toDouble(),
            buyCooldownMinutes = environment.required("BUY_COOLDOWN_MINUTES").toLong(),
            longNeutralBiasOnlyEnabled =
                environment.optionalBoolean(
                    "FUTURES_LONG_NEUTRAL_BIAS_ONLY",
                    defaultValue = environment.optionalBoolean("FUT_LONG_NEUT", defaultValue = false),
                ),
            bearishRangeBuyFreshSetupResetEnabled =
                environment.optionalBoolean(
                    "BEARISH_RANGE_BUY_FRESH_SETUP_RESET_ENABLED",
                    defaultValue = false,
                ),
            bearishRangeBuyFreshSetupResetMinLossPercent =
                environment.optionalDouble(
                    "BEARISH_RANGE_BUY_FRESH_SETUP_RESET_MIN_LOSS_PERCENT",
                    defaultValue = DEFAULT_BEARISH_RANGE_BUY_FRESH_SETUP_RESET_MIN_LOSS_PERCENT,
                ),
            tradingFeePercent = environment.optionalDouble("TRADING_FEE_PERCENT", defaultValue = 0.10),
            slippagePercent = environment.optionalDouble("SLIPPAGE_PERCENT", defaultValue = 0.05),
            targetBtcExposurePercent = environment.optionalDouble("TARGET_BTC_EXPOSURE_PERCENT", defaultValue = 50.0),
            sellExposureBufferPercent = environment.optionalDouble("SELL_EXPOSURE_BUFFER_PERCENT", defaultValue = 10.0),
            sellCooldownMinutes = environment.optionalLong("SELL_COOLDOWN_MINUTES", defaultValue = 60),
            rangeTargetBtcExposurePercent =
                environment.optionalDouble(
                    "RANGE_TARGET_BTC_EXPOSURE_PERCENT",
                    defaultValue = 55.0,
                ),
            trendUpTargetBtcExposurePercent =
                environment.optionalDouble(
                    "TREND_UP_TARGET_BTC_EXPOSURE_PERCENT",
                    defaultValue = 70.0,
                ),
            trendDownTargetBtcExposurePercent =
                environment.optionalDouble(
                    "TREND_DOWN_TARGET_BTC_EXPOSURE_PERCENT",
                    defaultValue = 35.0,
                ),
            highVolatilityTargetBtcExposurePercent =
                environment.optionalDouble(
                    "HIGH_VOLATILITY_TARGET_BTC_EXPOSURE_PERCENT",
                    defaultValue = 25.0,
                ),
            exposureBufferPercent = environment.optionalDouble("EXPOSURE_BUFFER_PERCENT", defaultValue = 5.0),
            absoluteMaxBtcExposurePercent =
                environment.optionalDouble(
                    "ABSOLUTE_MAX_BTC_EXPOSURE_PERCENT",
                    defaultValue = 85.0,
                ),
            adaptiveExposureGeometryEnabled =
                environment.optionalBoolean(
                    "ADAPTIVE_EXPOSURE_GEOMETRY_ENABLED",
                    defaultValue = false,
                ),
            adaptiveBuyThresholdOffsetPercent =
                environment.optionalDouble(
                    "ADAPTIVE_BUY_THRESHOLD_OFFSET_PERCENT",
                    defaultValue = 0.0,
                ),
            adaptiveSellThresholdOffsetPercent =
                environment.optionalDouble(
                    "ADAPTIVE_SELL_THRESHOLD_OFFSET_PERCENT",
                    defaultValue = 0.0,
                ),
            exposureBandModelEnabled =
                environment.optionalBoolean(
                    "EXPOSURE_BAND_MODEL_ENABLED",
                    defaultValue = false,
                ),
            exposureBandBuyThresholdOffsetPercent =
                environment.optionalDouble(
                    "EXPOSURE_BAND_BUY_THRESHOLD_OFFSET_PERCENT",
                    defaultValue = -2.0,
                ),
            exposureBandSellThresholdOffsetPercent =
                environment.optionalDouble(
                    "EXPOSURE_BAND_SELL_THRESHOLD_OFFSET_PERCENT",
                    defaultValue = 7.0,
                ),
            exposureBandRangeBuyThresholdOffsetPercent =
                environment["EXPOSURE_BAND_RANGE_BUY_THRESHOLD_OFFSET_PERCENT"]?.toDoubleOrNull(),
            exposureBandRangeSellThresholdOffsetPercent =
                environment["EXPOSURE_BAND_RANGE_SELL_THRESHOLD_OFFSET_PERCENT"]?.toDoubleOrNull(),
            exposureBandTrendUpBuyThresholdOffsetPercent =
                environment["EXPOSURE_BAND_TREND_UP_BUY_THRESHOLD_OFFSET_PERCENT"]?.toDoubleOrNull(),
            exposureBandTrendUpSellThresholdOffsetPercent =
                environment["EXPOSURE_BAND_TREND_UP_SELL_THRESHOLD_OFFSET_PERCENT"]?.toDoubleOrNull(),
            exposureBandTrendDownBuyThresholdOffsetPercent =
                environment["EXPOSURE_BAND_TREND_DOWN_BUY_THRESHOLD_OFFSET_PERCENT"]?.toDoubleOrNull(),
            exposureBandTrendDownSellThresholdOffsetPercent =
                environment["EXPOSURE_BAND_TREND_DOWN_SELL_THRESHOLD_OFFSET_PERCENT"]?.toDoubleOrNull(),
            exposureBandHighVolBuyThresholdOffsetPercent =
                environment["EXPOSURE_BAND_HIGH_VOL_BUY_THRESHOLD_OFFSET_PERCENT"]?.toDoubleOrNull(),
            exposureBandHighVolSellThresholdOffsetPercent =
                environment["EXPOSURE_BAND_HIGH_VOL_SELL_THRESHOLD_OFFSET_PERCENT"]?.toDoubleOrNull(),
            positionRebalancingEnabled =
                environment.optionalBoolean(
                    "POSITION_REBALANCING_ENABLED",
                    defaultValue = false,
                ),
            rebalanceThresholdPercent = environment.optionalDouble("REBALANCE_THRESHOLD_PERCENT", defaultValue = 10.0),
            rebalanceAllocationPercent = environment.optionalDouble("REBALANCE_ALLOCATION_PERCENT", defaultValue = 15.0),
            rebalanceCooldownMinutes = environment.optionalLong("REBALANCE_COOLDOWN_MINUTES", defaultValue = 240),
            strategyRouterEnabled = environment.optionalBoolean("STRATEGY_ROUTER_ENABLED", defaultValue = false),
            trendUpStrategyAllocationPercent =
                environment.optionalDouble(
                    "TREND_UP_STRATEGY_ALLOCATION_PERCENT",
                    defaultValue = 5.0,
                ),
            trendUpMaxSmaPremiumPercent =
                environment.optionalDouble(
                    "TREND_UP_MAX_SMA_PREMIUM_PERCENT",
                    defaultValue = 1.5,
                ),
            trendUpCooldownMinutes = environment.optionalLong("TREND_UP_COOLDOWN_MINUTES", defaultValue = 240),
            trendUpExposureRetentionEnabled =
                environment.optionalBoolean(
                    "TREND_UP_EXPOSURE_RETENTION_ENABLED",
                    defaultValue = true,
                ),
            trendUpRetentionPartialSellEnabled =
                environment.optionalBoolean(
                    "TREND_UP_RETENTION_PARTIAL_SELL_ENABLED",
                    defaultValue = true,
                ),
            trendUpRetentionPartialSellAllocationPercent =
                environment.optionalDouble(
                    "TREND_UP_RETENTION_PARTIAL_SELL_ALLOCATION_PERCENT",
                    defaultValue = 5.0,
                ),
            trendUpRetentionWindowMinutes =
                environment.optionalLong(
                    "TREND_UP_RETENTION_WINDOW_MINUTES",
                    defaultValue = 1440,
                ),
            trendUpRetentionFloorPercent =
                environment.optionalDouble(
                    "TREND_UP_RETENTION_FLOOR_PERCENT",
                    defaultValue = 60.0,
                ),
            trendUpRetentionAllowSellAbovePercent =
                environment.optionalDouble(
                    "TREND_UP_RETENTION_ALLOW_SELL_ABOVE_PERCENT",
                    defaultValue = 70.0,
                ),
            trendUpRetentionRequireAboveSma20 =
                environment.optionalBoolean(
                    "TREND_UP_RETENTION_REQUIRE_ABOVE_SMA20",
                    defaultValue = true,
                ),
            trendUpRetentionMaxSmaBreakPercent =
                environment.optionalDouble(
                    "TREND_UP_RETENTION_MAX_SMA_BREAK_PERCENT",
                    defaultValue = 1.0,
                ),
            trendEpisodeEnabled =
                environment.optionalBoolean(
                    "TREND_EPISODE_ENABLED",
                    defaultValue = false,
                ),
            trendEpisodeExitConfirmCandles = environment.optionalInt("TREND_EPISODE_EXIT_CONFIRM_CANDLES", defaultValue = 4),
            trendEpisodeSingleEntryEnabled =
                environment.optionalBoolean(
                    "TREND_EPISODE_SINGLE_ENTRY_ENABLED",
                    defaultValue = true,
                ),
            trendEpisodeEntryAllocationPercent =
                environment.optionalDouble(
                    "TREND_EPISODE_ENTRY_ALLOCATION_PERCENT",
                    defaultValue = 5.0,
                ),
            trendEpisodeMaxEntryExposurePercent =
                environment.optionalDouble(
                    "TREND_EPISODE_MAX_ENTRY_EXPOSURE_PERCENT",
                    defaultValue = 70.0,
                ),
            trendEpisodeRetentionEnabled =
                environment.optionalBoolean(
                    "TREND_EPISODE_RETENTION_ENABLED",
                    defaultValue = false,
                ),
            trendEpisodePartialSellAllocationPercent =
                environment.optionalDouble(
                    "TREND_EPISODE_PARTIAL_SELL_ALLOCATION_PERCENT",
                    defaultValue = 3.0,
                ),
            trendEpisodeRetentionFloorPercent =
                environment.optionalDouble(
                    "TREND_EPISODE_RETENTION_FLOOR_PERCENT",
                    defaultValue = 60.0,
                ),
            trendEpisodeRetentionAllowSellAbovePercent =
                environment.optionalDouble(
                    "TREND_EPISODE_RETENTION_ALLOW_SELL_ABOVE_PERCENT",
                    defaultValue = 70.0,
                ),
            trendEpisodeRetentionWindowMinutes =
                environment.optionalLong(
                    "TREND_EPISODE_RETENTION_WINDOW_MINUTES",
                    defaultValue = 1440,
                ),
            trendCampaignEnabled =
                environment.optionalBoolean(
                    "TREND_CAMPAIGN_ENABLED",
                    defaultValue = false,
                ),
            trendCampaignMinTrendUpCandles =
                environment.optionalInt(
                    "TREND_CAMPAIGN_MIN_TREND_UP_CANDLES",
                    defaultValue = 6,
                ),
            trendCampaignExitConfirmCandles =
                environment.optionalInt(
                    "TREND_CAMPAIGN_EXIT_CONFIRM_CANDLES",
                    defaultValue = 12,
                ),
            trendCampaignCooldownMinutesAfterExit =
                environment.optionalLong(
                    "TREND_CAMPAIGN_COOLDOWN_MINUTES_AFTER_EXIT",
                    defaultValue = 1440,
                ),
            trendCampaignSingleEntryEnabled =
                environment.optionalBoolean(
                    "TREND_CAMPAIGN_SINGLE_ENTRY_ENABLED",
                    defaultValue = true,
                ),
            trendCampaignEntryAllocationPercent =
                environment.optionalDouble(
                    "TREND_CAMPAIGN_ENTRY_ALLOCATION_PERCENT",
                    defaultValue = 5.0,
                ),
            trendCampaignMaxEntryExposurePercent =
                environment.optionalDouble(
                    "TREND_CAMPAIGN_MAX_ENTRY_EXPOSURE_PERCENT",
                    defaultValue = 70.0,
                ),
            trendCampaignRetentionEnabled =
                environment.optionalBoolean(
                    "TREND_CAMPAIGN_RETENTION_ENABLED",
                    defaultValue = true,
                ),
            trendCampaignPartialSellAllocationPercent =
                environment.optionalDouble(
                    "TREND_CAMPAIGN_PARTIAL_SELL_ALLOCATION_PERCENT",
                    defaultValue = 3.0,
                ),
            trendCampaignRetentionFloorPercent =
                environment.optionalDouble(
                    "TREND_CAMPAIGN_RETENTION_FLOOR_PERCENT",
                    defaultValue = 60.0,
                ),
            trendCampaignRetentionAllowSellAbovePercent =
                environment.optionalDouble(
                    "TREND_CAMPAIGN_RETENTION_ALLOW_SELL_ABOVE_PERCENT",
                    defaultValue = 70.0,
                ),
            trendCampaignRetentionWindowMinutes =
                environment.optionalLong(
                    "TREND_CAMPAIGN_RETENTION_WINDOW_MINUTES",
                    defaultValue = 1440,
                ),
            campaignQualityScoringEnabled =
                environment.optionalBoolean(
                    "CAMPAIGN_QUALITY_SCORING_ENABLED",
                    defaultValue = false,
                ),
            campaignQualityMinScore =
                environment.optionalDouble(
                    "CAMPAIGN_QUALITY_MIN_SCORE",
                    defaultValue = 0.0,
                ),
            campaignQualityMaxVolatilityPercent =
                environment.optionalDouble(
                    "CAMPAIGN_QUALITY_MAX_VOLATILITY_PERCENT",
                    defaultValue = 4.0,
                ),
            campaignQualityMaxSma20PremiumPercent =
                environment.optionalDouble(
                    "CAMPAIGN_QUALITY_MAX_SMA20_PREMIUM_PERCENT",
                    defaultValue = 3.0,
                ),
            campaignQualityRecentHighVolatilityLookbackCandles =
                environment.optionalInt(
                    "CAMPAIGN_QUALITY_RECENT_HIGH_VOLATILITY_LOOKBACK_CANDLES",
                    defaultValue = 8,
                ),
            adaptiveDownsideReleaseEnabled = environment.optionalBoolean("ADAPTIVE_DOWNSIDE_RELEASE_ENABLED", defaultValue = false),
            adaptiveDownsideTier1PersistenceCandles =
                environment.optionalInt(
                    "ADAPTIVE_DOWNSIDE_TIER1_PERSISTENCE_CANDLES",
                    defaultValue = 3,
                ),
            adaptiveDownsideTier2PersistenceCandles =
                environment.optionalInt(
                    "ADAPTIVE_DOWNSIDE_TIER2_PERSISTENCE_CANDLES",
                    defaultValue = 6,
                ),
            adaptiveDownsideTier1TrendDownTargetBtcExposurePercent =
                environment.optionalDouble(
                    "ADAPTIVE_DOWNSIDE_TIER1_TREND_DOWN_TARGET_BTC_EXPOSURE_PERCENT",
                    defaultValue = 32.0,
                ),
            adaptiveDownsideTier2TrendDownTargetBtcExposurePercent =
                environment.optionalDouble(
                    "ADAPTIVE_DOWNSIDE_TIER2_TREND_DOWN_TARGET_BTC_EXPOSURE_PERCENT",
                    defaultValue = 30.0,
                ),
            adaptiveDownsideTier1SellCooldownMinutes =
                environment.optionalLong(
                    "ADAPTIVE_DOWNSIDE_TIER1_SELL_COOLDOWN_MINUTES",
                    defaultValue = 45,
                ),
            adaptiveDownsideTier2SellCooldownMinutes =
                environment.optionalLong(
                    "ADAPTIVE_DOWNSIDE_TIER2_SELL_COOLDOWN_MINUTES",
                    defaultValue = 30,
                ),
            adaptiveDownsideAllowReleaseOnHold =
                environment.optionalBoolean(
                    "ADAPTIVE_DOWNSIDE_ALLOW_RELEASE_ON_HOLD",
                    defaultValue = true,
                ),
            adaptiveDownsideTier1ReleaseAllocationPercent =
                environment.optionalDouble(
                    "ADAPTIVE_DOWNSIDE_TIER1_RELEASE_ALLOCATION_PERCENT",
                    defaultValue = 2.0,
                ),
            adaptiveDownsideTier2ReleaseAllocationPercent =
                environment.optionalDouble(
                    "ADAPTIVE_DOWNSIDE_TIER2_RELEASE_ALLOCATION_PERCENT",
                    defaultValue = 6.0,
                ),
            adaptiveDownsideRequireVolatilityExpansion =
                environment.optionalBoolean(
                    "ADAPTIVE_DOWNSIDE_REQUIRE_VOLATILITY_EXPANSION",
                    defaultValue = true,
                ),
            adaptiveDownsideMaxReleaseSignalsPerTrendDownWindow =
                environment.optionalInt(
                    "ADAPTIVE_DOWNSIDE_MAX_RELEASE_SIGNALS_PER_TREND_DOWN_WINDOW",
                    defaultValue = 2,
                ),
            trendStabilityGuardEnabled =
                environment.optionalBoolean(
                    "TREND_STABILITY_GUARD_ENABLED",
                    defaultValue = false,
                ),
            trendStabilityMinScore =
                environment.optionalDouble(
                    "TREND_STABILITY_MIN_SCORE",
                    defaultValue = 70.0,
                ),
            trendStabilityBuyChallengerEnabled =
                environment.optionalBoolean(
                    "TREND_STABILITY_BUY_CHALLENGER_ENABLED",
                    defaultValue = false,
                ),
            trendStabilityBuyChallengerMinScore =
                environment.optionalDouble(
                    "TREND_STABILITY_BUY_CHALLENGER_MIN_SCORE",
                    defaultValue = 65.0,
                ),
            trendStabilityBuyChallengerMaxScore =
                environment.optionalDouble(
                    "TREND_STABILITY_BUY_CHALLENGER_MAX_SCORE",
                    defaultValue = 70.0,
                ),
        )

    private fun loadRegimeAwarePolicyConfig(environment: Map<String, String>): RegimeAwarePolicyConfigValues =
        RegimeAwarePolicyConfigValues(
            enabled = environment.optionalBoolean("REGIME_AWARE_POLICY_ENABLED", defaultValue = false),
            logOnly = environment.optionalBoolean("REGIME_AWARE_POLICY_LOG_ONLY", defaultValue = true),
            applyRegimes = environment.optionalString("REGIME_AWARE_APPLY_REGIMES", defaultValue = "RANGE,HIGH_VOLATILITY"),
            applyExposureCap = environment.optionalBoolean("REGIME_AWARE_APPLY_EXPOSURE_CAP", defaultValue = true),
            applyBuyCooldown = environment.optionalBoolean("REGIME_AWARE_APPLY_BUY_COOLDOWN", defaultValue = false),
            applySellCooldown = environment.optionalBoolean("REGIME_AWARE_APPLY_SELL_COOLDOWN", defaultValue = false),
            volatilityWeight = environment.optionalDouble("REGIME_AWARE_VOLATILITY_WEIGHT", defaultValue = 0.35),
            trendInstabilityWeight = environment.optionalDouble("REGIME_AWARE_TREND_INSTABILITY_WEIGHT", defaultValue = 0.25),
            smaDislocationWeight = environment.optionalDouble("REGIME_AWARE_SMA_DISLOCATION_WEIGHT", defaultValue = 0.20),
            downsideWeight = environment.optionalDouble("REGIME_AWARE_DOWNSIDE_WEIGHT", defaultValue = 0.20),
            volatilityPressureAtPercent =
                environment.optionalDouble("REGIME_AWARE_VOLATILITY_PRESSURE_AT_PERCENT", defaultValue = 4.0),
            smaDislocationAtPercent = environment.optionalDouble("REGIME_AWARE_SMA_DISLOCATION_AT_PERCENT", defaultValue = 2.5),
            trendInstabilityAtStreak = environment.optionalInt("REGIME_AWARE_TREND_INSTABILITY_AT_STREAK", defaultValue = 6),
            downsidePressureAtRejectedSells =
                environment.optionalInt("REGIME_AWARE_DOWNSIDE_PRESSURE_AT_REJECTED_SELLS", defaultValue = 3),
            pressureDecayPerCycle = environment.optionalDouble("REGIME_AWARE_PRESSURE_DECAY_PER_CYCLE", defaultValue = 0.08),
            maxExposureCapTightening =
                environment.optionalDouble("REGIME_AWARE_MAX_EXPOSURE_CAP_TIGHTENING", defaultValue = 0.40),
            maxSellCooldownIncrease = environment.optionalDouble("REGIME_AWARE_MAX_SELL_COOLDOWN_INCREASE", defaultValue = 2.0),
            maxBuyCooldownIncrease = environment.optionalDouble("REGIME_AWARE_MAX_BUY_COOLDOWN_INCREASE", defaultValue = 1.5),
            maxTrendStabilityScoreIncrease =
                environment.optionalDouble("REGIME_AWARE_MAX_TREND_STABILITY_SCORE_INCREASE", defaultValue = 12.0),
        )

    private fun loadFuturesTpSlConfig(environment: Map<String, String>): FuturesTpSlConfig =
        FuturesTpSlConfig(
            enabled = environment.optionalBoolean("FUTURES_TPSL_ENABLED", defaultValue = false),
            mode = environment.optionalEnum("FUTURES_TPSL_MODE", FuturesTpSlMode.PARTIAL_TP),
            tp1TriggerPercent = environment.optionalDouble("FUTURES_TPSL_TP1_TRIGGER_PERCENT", defaultValue = 0.6),
            partialTpFractionPercent =
                environment.optionalDouble("FUTURES_TPSL_PARTIAL_TP_FRACTION_PERCENT", defaultValue = 40.0),
            breakEvenActivationOffsetPercent =
                environment.optionalDouble("FUTURES_TPSL_BREAK_EVEN_ACTIVATION_OFFSET_PERCENT", defaultValue = 0.2),
            profitLockStopPercent =
                environment.optionalDouble("FUTURES_TPSL_PROFIT_LOCK_STOP_PERCENT", defaultValue = 0.05),
            preTp1ProfitLockEnabled =
                environment.optionalBoolean("TPSL_PRE_LOCK", defaultValue = false),
            preTp1ProfitLockTriggerPercent =
                environment.optionalDouble("FUTURES_TPSL_PRE_TP1_TRIGGER_PERCENT", defaultValue = 0.6),
            preTp1ProfitLockStopOffsetPercent =
                environment.optionalDouble("FUTURES_TPSL_PRE_TP1_STOP_OFFSET_PERCENT", defaultValue = 0.08),
            rangeNeutralPreTp1ProfitLockEnabled =
                environment.optionalBoolean("TPSL_RN_LOCK", defaultValue = false),
            rangeNeutralPreTp1ProfitLockTriggerPercent =
                environment.optionalDouble("TPSL_RN_LOCK_TRIG", defaultValue = 0.35),
            rangeDriftContinuationPreTp1ProfitLockEnabled =
                environment.optionalBoolean(
                    "FUTURES_TPSL_RANGE_DRIFT_CONTINUATION_PRE_TP1_LOCK_ENABLED",
                    defaultValue = false,
                ),
            rangeDriftContinuationPreTp1ProfitLockTriggerPercent =
                environment.optionalDouble(
                    "FUTURES_TPSL_RANGE_DRIFT_CONTINUATION_PRE_TP1_LOCK_TRIGGER_PERCENT",
                    defaultValue = 0.40,
                ),
            rangeDriftReversalPreTp1ProfitLockEnabled =
                environment.optionalBoolean(
                    "FUTURES_TPSL_RANGE_DRIFT_REVERSAL_PRE_TP1_LOCK_ENABLED",
                    defaultValue = false,
                ),
            rangeDriftReversalPreTp1ProfitLockTriggerPercent =
                environment.optionalDouble(
                    "FUTURES_TPSL_RANGE_DRIFT_REVERSAL_PRE_TP1_LOCK_TRIGGER_PERCENT",
                    defaultValue = 0.40,
                ),
            rangeDriftPreRunnerProfitLockEnabled =
                environment.optionalBoolean(
                    "FUTURES_TPSL_RANGE_DRIFT_PRE_RUNNER_LOCK_ENABLED",
                    defaultValue = false,
                ),
            rangeDriftPreRunnerProfitLockTriggerPercent =
                environment.optionalDouble(
                    "FUTURES_TPSL_RANGE_DRIFT_PRE_RUNNER_LOCK_TRIGGER_PERCENT",
                    defaultValue = 0.75,
                ),
            rangeDriftPreRunnerProfitLockStopPercent =
                environment.optionalDouble(
                    "FUTURES_TPSL_RANGE_DRIFT_PRE_RUNNER_LOCK_STOP_PERCENT",
                    defaultValue = 0.25,
                ),
            rangeDriftThesisInvalidationEnabled =
                environment.optionalBoolean(
                    "FUTURES_LIFECYCLE_RANGE_DRIFT_THESIS_INVALIDATION_ENABLED",
                    defaultValue = false,
                ),
            rangeDriftThesisInvalidationMinHoldMinutes =
                environment.optionalLong(
                    "FUTURES_LIFECYCLE_RANGE_DRIFT_THESIS_INVALIDATION_MIN_HOLD_MINUTES",
                    defaultValue = 45,
                ).coerceAtLeast(0),
            rangeDriftThesisInvalidationMinAdversePnlPercent =
                environment.optionalDouble(
                    "FUTURES_LIFECYCLE_RANGE_DRIFT_THESIS_INVALIDATION_MIN_ADVERSE_PNL_PERCENT",
                    defaultValue = 0.35,
                ).coerceAtLeast(0.0),
            trailingEnabledInTrendUp =
                environment.optionalBoolean("FUTURES_TPSL_TRAILING_ENABLED_IN_TREND_UP", defaultValue = true),
            trailingEnabledInTrendDown =
                environment.optionalBoolean("FUTURES_TPSL_TRAILING_ENABLED_IN_TREND_DOWN", defaultValue = true),
            trailingEnabledInRange =
                environment.optionalBoolean("FUTURES_TPSL_TRAILING_ENABLED_IN_RANGE", defaultValue = false),
            trailingEnabledInHighVolatility =
                environment.optionalBoolean("FUTURES_TPSL_TRAILING_ENABLED_IN_HIGH_VOLATILITY", defaultValue = false),
            skipPartialTpWhenBelowMinSize =
                environment.optionalBoolean("FUTURES_TPSL_SKIP_PARTIAL_TP_WHEN_BELOW_MIN_SIZE", defaultValue = true),
            mirrorManualEditsWhenNewer =
                environment.optionalBoolean("FUTURES_TPSL_MIRROR_MANUAL_EDITS_WHEN_NEWER", defaultValue = true),
            syncStopOrdersEnabled =
                environment.optionalBoolean("TPSL_SYNC_STOPS", defaultValue = false),
        )

    private fun loadFuturesInitialStopConfig(environment: Map<String, String>): FuturesInitialStopConfig =
        FuturesInitialStopConfig(
            enabled = environment.optionalBoolean("FUTURES_CONTEXT_INITIAL_STOP_ENABLED", defaultValue = false),
            rangeNeutralLowerEdgeBuyStopLossPercent =
                environment.optionalDouble(
                    "FUTURES_RANGE_NEUTRAL_LOWER_EDGE_BUY_STOP_LOSS_PERCENT",
                    defaultValue = 0.8,
                ),
            rangeDriftReversalStopLossPercent =
                environment.optionalDouble("FUTURES_RANGE_DRIFT_REVERSAL_STOP_LOSS_PERCENT", defaultValue = 0.75),
            rangeDriftContinuationStopLossPercent =
                environment.optionalDouble("FUTURES_RANGE_DRIFT_CONTINUATION_STOP_LOSS_PERCENT", defaultValue = 0.9),
            ethBullishDriftBuyWeakFollowThroughProbationStopLossPercent =
                environment.optionalDouble(
                    "FUTURES_ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION_STOP_LOSS_PERCENT",
                    defaultValue = 0.6,
                ),
            bullishDriftBuyContinuationEnabled =
                environment.optionalBoolean(
                    "FUTURES_RANGE_BULLISH_DRIFT_BUY_CONTINUATION_STOP_ENABLED",
                    defaultValue = environment.optionalBoolean("FISP_BULL_BUY", defaultValue = false),
                ),
        )

    private fun Map<String, String>.required(key: String): String =
        this[key]?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Missing required environment variable: $key")

    private fun Map<String, String>.optionalDouble(
        key: String,
        defaultValue: Double,
    ): Double = this[key]?.takeIf { it.isNotBlank() }?.toDouble() ?: defaultValue

    private fun Map<String, String>.optionalString(
        key: String,
        defaultValue: String,
    ): String = this[key]?.takeIf { it.isNotBlank() } ?: defaultValue

    private fun Map<String, String>.optionalNullableString(key: String): String? = this[key]?.takeIf { it.isNotBlank() }

    /**
     * `FPE_WAIT` — minutes to rest an entry order before the venue expires it. Absent or `0` keeps
     * the market-order path every entry has used to date.
     *
     * Validated rather than merely parsed because both failure modes are silent and expensive. A
     * garbled value that fell back to a default would turn the experiment's one variable into a
     * coin toss nobody could see; an unbounded value would leave an entry resting long after the
     * signal that raised it stopped being true.
     */
    private fun Map<String, String>.passiveEntryWaitMinutes(): Long {
        val raw = this[PASSIVE_ENTRY_WAIT_KEY]?.takeIf { it.isNotBlank() } ?: return 0
        val minutes =
            raw.trim().toLongOrNull()
                ?: error("$PASSIVE_ENTRY_WAIT_KEY='$raw' is not a whole number of minutes.")
        require(minutes >= 0) { "$PASSIVE_ENTRY_WAIT_KEY='$raw' must not be negative. Use 0 to submit market orders." }
        require(minutes <= MAX_PASSIVE_ENTRY_WAIT_MINUTES) {
            "$PASSIVE_ENTRY_WAIT_KEY='$raw' exceeds the $MAX_PASSIVE_ENTRY_WAIT_MINUTES-minute ceiling. " +
                "An entry resting longer than that is acting on a signal that has already expired."
        }
        return minutes
    }

    private fun Map<String, String>.optionalLong(
        key: String,
        defaultValue: Long,
    ): Long = this[key]?.takeIf { it.isNotBlank() }?.toLong() ?: defaultValue

    private fun Map<String, String>.optionalInt(
        key: String,
        defaultValue: Int,
    ): Int = this[key]?.takeIf { it.isNotBlank() }?.toInt() ?: defaultValue

    private fun Map<String, String>.optionalBoolean(
        key: String,
        defaultValue: Boolean,
    ): Boolean = this[key]?.takeIf { it.isNotBlank() }?.toBooleanStrictOrNull() ?: defaultValue

    private inline fun <reified T : Enum<T>> Map<String, String>.optionalEnum(
        key: String,
        defaultValue: T,
    ): T {
        val rawValue = this[key]?.takeIf { it.isNotBlank() } ?: return defaultValue
        return runCatching { enumValueOf<T>(rawValue.trim().uppercase()) }
            .getOrElse {
                val allowedValues = enumValues<T>().joinToString(",") { enumValue -> enumValue.name }
                throw IllegalArgumentException("Invalid $key='$rawValue'. Expected one of: $allowedValues.")
            }
    }

    private fun Map<String, String>.optionalGuardianMode(
        key: String,
        fallbackKey: String,
        defaultValue: PositionGuardianMode,
    ): PositionGuardianMode {
        val rawValue =
            this[key]?.takeIf { it.isNotBlank() }
                ?: this[fallbackKey]?.takeIf { it.isNotBlank() }
                ?: return defaultValue
        return runCatching { enumValueOf<PositionGuardianMode>(rawValue.trim().uppercase()) }
            .getOrElse {
                val allowedValues = PositionGuardianMode.entries.joinToString(",") { mode -> mode.name }
                throw IllegalArgumentException("Invalid $key='$rawValue'. Expected one of: $allowedValues.")
            }
    }

    private companion object {
        val ENVIRONMENT_KEYS =
            listOf(
                "SYMBOL",
                "INTERVAL",
                "CANDLE_LIMIT",
                "VOLATILITY_THRESHOLD_PERCENT",
                "TRADE_ALLOCATION_PERCENT",
                "INITIAL_EUR_BALANCE",
                "PERSISTENCE_MODE",
                "STRATEGY_VERSION",
                "EXPERIMENT_NAME",
                "EXECUTION_MODE",
                "FUTURES_PRODUCT_ID",
                "TRADING_ENABLED",
                "KILL_SWITCH_ENABLED",
                "FUT_ALLOW_SHORT",
                "FUT_MAX_LEV",
                "FUT_MAX_NOTIONAL",
                "FUT_MAX_DAILY_LOSS",
                "FUTURES_STOP_LOSS_PERCENT",
                "FUTURES_CONTEXT_INITIAL_STOP_ENABLED",
                "FUTURES_RANGE_NEUTRAL_LOWER_EDGE_BUY_STOP_LOSS_PERCENT",
                "FUTURES_RANGE_DRIFT_REVERSAL_STOP_LOSS_PERCENT",
                "FUTURES_RANGE_DRIFT_CONTINUATION_STOP_LOSS_PERCENT",
                "FUTURES_ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION_STOP_LOSS_PERCENT",
                "COINBASE_FUTURES_RECONCILIATION_REQUIRED",
                "FUTURES_MIN_SIZE_POLICY",
                "FUTURES_LIFECYCLE_REGIME_INVALIDATION_PERSISTENCE_CYCLES",
                "FUTURES_LIFECYCLE_STALE_UNPROTECTED_EXIT_ENABLED",
                "FUTURES_LIFECYCLE_STALE_UNPROTECTED_MAX_HOLD_MINUTES",
                "FUTURES_LIFECYCLE_RANGE_DRIFT_THESIS_INVALIDATION_ENABLED",
                "FUTURES_LIFECYCLE_RANGE_DRIFT_THESIS_INVALIDATION_MIN_HOLD_MINUTES",
                "FUTURES_LIFECYCLE_RANGE_DRIFT_THESIS_INVALIDATION_MIN_ADVERSE_PNL_PERCENT",
                "FUTURES_LIFECYCLE_QUALITY_INVALIDATION_ENABLED",
                "FUTURES_LIFECYCLE_QUALITY_INVALIDATION_MIN_HOLD_MINUTES",
                "FUTURES_LIFECYCLE_QUALITY_INVALIDATION_MIN_ADVERSE_PNL_PERCENT",
                "FUTURES_LIFECYCLE_QUALITY_INVALIDATION_PERSISTENCE_CYCLES",
                "FLC_STALE_UNPROT_EXIT",
                "FLC_STALE_UNPROT_MAX_MIN",
                "FLC_STALE_UNPROT_MIN",
                "BEARISH_RANGE_BUY_FRESH_SETUP_RESET_ENABLED",
                "BEARISH_RANGE_BUY_FRESH_SETUP_RESET_MIN_LOSS_PERCENT",
                "FUTURES_TPSL_ENABLED",
                "FUTURES_TPSL_MODE",
                "FUTURES_TPSL_TP1_TRIGGER_PERCENT",
                "FUTURES_TPSL_PARTIAL_TP_FRACTION_PERCENT",
                "FUTURES_TPSL_BREAK_EVEN_ACTIVATION_OFFSET_PERCENT",
                "FUTURES_TPSL_PROFIT_LOCK_STOP_PERCENT",
                "TPSL_PRE_LOCK",
                "FUTURES_TPSL_PRE_TP1_TRIGGER_PERCENT",
                "FUTURES_TPSL_PRE_TP1_STOP_OFFSET_PERCENT",
                "TPSL_RN_LOCK",
                "TPSL_RN_LOCK_TRIG",
                "FUTURES_TPSL_RANGE_DRIFT_CONTINUATION_PRE_TP1_LOCK_ENABLED",
                "FUTURES_TPSL_RANGE_DRIFT_CONTINUATION_PRE_TP1_LOCK_TRIGGER_PERCENT",
                "FUTURES_TPSL_RANGE_DRIFT_REVERSAL_PRE_TP1_LOCK_ENABLED",
                "FUTURES_TPSL_RANGE_DRIFT_REVERSAL_PRE_TP1_LOCK_TRIGGER_PERCENT",
                "FUTURES_TPSL_RANGE_DRIFT_PRE_RUNNER_LOCK_ENABLED",
                "FUTURES_TPSL_RANGE_DRIFT_PRE_RUNNER_LOCK_TRIGGER_PERCENT",
                "FUTURES_TPSL_RANGE_DRIFT_PRE_RUNNER_LOCK_STOP_PERCENT",
                "FUTURES_TPSL_TRAILING_ENABLED_IN_TREND_UP",
                "FUTURES_TPSL_TRAILING_ENABLED_IN_TREND_DOWN",
                "FUTURES_TPSL_TRAILING_ENABLED_IN_RANGE",
                "FUTURES_TPSL_TRAILING_ENABLED_IN_HIGH_VOLATILITY",
                "FUTURES_TPSL_SKIP_PARTIAL_TP_WHEN_BELOW_MIN_SIZE",
                "FUTURES_TPSL_MIRROR_MANUAL_EDITS_WHEN_NEWER",
                "TPSL_SYNC_STOPS",
                "ENTRY_CONFIDENCE_VOLATILITY_THRESHOLD_PERCENT",
                "EC_VOL_T",
                "ENTRY_CONFIDENCE_SHADOW_PERSIST_ENABLED",
                "ENTRY_CONFIDENCE_V2_LIVE_GATE_ENABLED",
                "EC_V2_GATE",
                "ENTRY_CONFIDENCE_V2_LIVE_GATE_MIN_BAND",
                "EC_V2_MIN",
                "ENTRY_CONFIDENCE_V2_RANGE_NEUTRAL_BUY_EXPERIMENT_ENABLED",
                "EC_V2_RANGE_NEUTRAL_BUY_EXPERIMENT",
                "EC_RN_BUY",
                "ENTRY_CONFIDENCE_V2_RANGE_NEUTRAL_BUY_ALLOWED_CONTEXT",
                "EC_V2_RANGE_NEUTRAL_BUY_CONTEXT",
                "ENTRY_CONFIDENCE_V2_RANGE_NEUTRAL_SELL_EXPERIMENT_ENABLED",
                "EC_V2_RANGE_NEUTRAL_SELL_EXPERIMENT",
                "EC_RN_SELL",
                "ENTRY_CONFIDENCE_V2_RANGE_NEUTRAL_SELL_ALLOWED_CONTEXTS",
                "EC_V2_RANGE_NEUTRAL_SELL_CONTEXTS",
                "ENTRY_ARCHETYPE_POLICY_ENABLED",
                "ENTRY_ARCHETYPE_POLICY_LIVE_ENFORCEMENT_ENABLED",
                "COINBASE_FUTURES_EXPECTED_EUR_BALANCE",
                "COINBASE_FUTURES_EXPECTED_BTC_BALANCE",
                "COINBASE_FUTURES_EXPECTED_BASELINE_AT",
                "COINBASE_FUTURES_MAX_EUR_DRIFT",
                "COINBASE_FUTURES_MAX_BTC_DRIFT",
                "CANARY_MONITORING_WINDOW_HOURS",
                "CANARY_MAX_EXPECTED_DAILY_TRADES",
                "CANARY_MAX_EXPECTED_EXPOSURE_PERCENT",
                "MAX_BTC_EXPOSURE_PERCENT",
                "BUY_COOLDOWN_MINUTES",
                "TRADING_FEE_PERCENT",
                "SLIPPAGE_PERCENT",
                "TARGET_BTC_EXPOSURE_PERCENT",
                "SELL_EXPOSURE_BUFFER_PERCENT",
                "SELL_COOLDOWN_MINUTES",
                "RANGE_TARGET_BTC_EXPOSURE_PERCENT",
                "TREND_UP_TARGET_BTC_EXPOSURE_PERCENT",
                "TREND_DOWN_TARGET_BTC_EXPOSURE_PERCENT",
                "HIGH_VOLATILITY_TARGET_BTC_EXPOSURE_PERCENT",
                "EXPOSURE_BUFFER_PERCENT",
                "ABSOLUTE_MAX_BTC_EXPOSURE_PERCENT",
                "POSITION_REBALANCING_ENABLED",
                "REBALANCE_THRESHOLD_PERCENT",
                "REBALANCE_ALLOCATION_PERCENT",
                "REBALANCE_COOLDOWN_MINUTES",
                "STRATEGY_ROUTER_ENABLED",
                "TREND_UP_STRATEGY_ALLOCATION_PERCENT",
                "TREND_UP_MAX_SMA_PREMIUM_PERCENT",
                "TREND_UP_COOLDOWN_MINUTES",
                "TREND_UP_EXPOSURE_RETENTION_ENABLED",
                "TREND_UP_RETENTION_PARTIAL_SELL_ENABLED",
                "TREND_UP_RETENTION_PARTIAL_SELL_ALLOCATION_PERCENT",
                "TREND_UP_RETENTION_WINDOW_MINUTES",
                "TREND_UP_RETENTION_FLOOR_PERCENT",
                "TREND_UP_RETENTION_ALLOW_SELL_ABOVE_PERCENT",
                "TREND_UP_RETENTION_REQUIRE_ABOVE_SMA20",
                "TREND_UP_RETENTION_MAX_SMA_BREAK_PERCENT",
                "TREND_EPISODE_ENABLED",
                "TREND_EPISODE_EXIT_CONFIRM_CANDLES",
                "TREND_EPISODE_SINGLE_ENTRY_ENABLED",
                "TREND_EPISODE_ENTRY_ALLOCATION_PERCENT",
                "TREND_EPISODE_MAX_ENTRY_EXPOSURE_PERCENT",
                "TREND_EPISODE_RETENTION_ENABLED",
                "TREND_EPISODE_PARTIAL_SELL_ALLOCATION_PERCENT",
                "TREND_EPISODE_RETENTION_FLOOR_PERCENT",
                "TREND_EPISODE_RETENTION_ALLOW_SELL_ABOVE_PERCENT",
                "TREND_EPISODE_RETENTION_WINDOW_MINUTES",
                "TREND_CAMPAIGN_ENABLED",
                "TREND_CAMPAIGN_MIN_TREND_UP_CANDLES",
                "TREND_CAMPAIGN_EXIT_CONFIRM_CANDLES",
                "TREND_CAMPAIGN_COOLDOWN_MINUTES_AFTER_EXIT",
                "TREND_CAMPAIGN_SINGLE_ENTRY_ENABLED",
                "TREND_CAMPAIGN_ENTRY_ALLOCATION_PERCENT",
                "TREND_CAMPAIGN_MAX_ENTRY_EXPOSURE_PERCENT",
                "TREND_CAMPAIGN_RETENTION_ENABLED",
                "TREND_CAMPAIGN_PARTIAL_SELL_ALLOCATION_PERCENT",
                "TREND_CAMPAIGN_RETENTION_FLOOR_PERCENT",
                "TREND_CAMPAIGN_RETENTION_ALLOW_SELL_ABOVE_PERCENT",
                "TREND_CAMPAIGN_RETENTION_WINDOW_MINUTES",
                "CAMPAIGN_QUALITY_SCORING_ENABLED",
                "CAMPAIGN_QUALITY_MIN_SCORE",
                "CAMPAIGN_QUALITY_MAX_VOLATILITY_PERCENT",
                "CAMPAIGN_QUALITY_MAX_SMA20_PREMIUM_PERCENT",
                "CAMPAIGN_QUALITY_RECENT_HIGH_VOLATILITY_LOOKBACK_CANDLES",
                "ADAPTIVE_DOWNSIDE_RELEASE_ENABLED",
                "ADAPTIVE_DOWNSIDE_TIER1_PERSISTENCE_CANDLES",
                "ADAPTIVE_DOWNSIDE_TIER2_PERSISTENCE_CANDLES",
                "ADAPTIVE_DOWNSIDE_TIER1_TREND_DOWN_TARGET_BTC_EXPOSURE_PERCENT",
                "ADAPTIVE_DOWNSIDE_TIER2_TREND_DOWN_TARGET_BTC_EXPOSURE_PERCENT",
                "ADAPTIVE_DOWNSIDE_TIER1_SELL_COOLDOWN_MINUTES",
                "ADAPTIVE_DOWNSIDE_TIER2_SELL_COOLDOWN_MINUTES",
                "ADAPTIVE_DOWNSIDE_ALLOW_RELEASE_ON_HOLD",
                "ADAPTIVE_DOWNSIDE_TIER1_RELEASE_ALLOCATION_PERCENT",
                "ADAPTIVE_DOWNSIDE_TIER2_RELEASE_ALLOCATION_PERCENT",
                "ADAPTIVE_DOWNSIDE_REQUIRE_VOLATILITY_EXPANSION",
                "ADAPTIVE_DOWNSIDE_MAX_RELEASE_SIGNALS_PER_TREND_DOWN_WINDOW",
                "TREND_STABILITY_GUARD_ENABLED",
                "TREND_STABILITY_MIN_SCORE",
            )

        /**
         * Matches the deployed `VOLATILITY_THRESHOLD_PERCENT` so the scorer-only threshold ships
         * behaviour-neutral. Separate value by design - see
         * `plans/entry-confidence-volatility-rescale-v1.md`.
         */
        private const val DEFAULT_ENTRY_CONFIDENCE_VOLATILITY_THRESHOLD_PERCENT = 3.0

        /** Short by design: this system runs 84 environment variables against a 4KB Lambda ceiling. */
        private const val PASSIVE_ENTRY_WAIT_KEY = "FPE_WAIT"

        /**
         * Four hours. The measured fill table tops out at 60 minutes and the plan's timeout is 30, so
         * this is a guardrail against a typo rather than a tuning range — an entry resting for a
         * quarter of a day is acting on a signal built from a five-hour indicator window that has
         * long since moved.
         */
        private const val MAX_PASSIVE_ENTRY_WAIT_MINUTES = 240L
    }
}
