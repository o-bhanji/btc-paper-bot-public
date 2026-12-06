package com.banjii.bot.config

import com.banjii.bot.exchange.coinbase.CoinbaseApi
import com.banjii.bot.model.FuturesLifecycleConfig
import com.banjii.bot.model.RuntimeDefaults
import com.banjii.bot.model.TradingPair
import com.banjii.bot.risk.DEFAULT_BEARISH_RANGE_BUY_FRESH_SETUP_RESET_MIN_LOSS_PERCENT
import com.banjii.bot.risk.RegimeAwarePolicyConfig
import com.banjii.bot.risk.RiskEngineConfig
import com.banjii.bot.risk.TrendStabilityConfig

data class AppConfig(
    val symbol: String,
    val activeSymbols: List<String> = listOf(symbol),
    val interval: String,
    val candleLimit: Int,
    val volatilityThresholdPercent: Double,
    val tradeAllocationPercent: Double,
    val initialEurBalance: Double,
    val persistenceMode: String = "LOCAL",
    val strategyVersion: String = RuntimeDefaults.STRATEGY_V1_2,
    val experimentName: String? = null,
    val executionMode: String = "PAPER",
    val futuresLiveProvider: String = "COINBASE_PERP_INTX",
    val futuresProductId: String = "BTC-PERP-INTX",
    val venueScopedRiskEnabled: Boolean = false,
    val tradingEnabled: Boolean = false,
    val killSwitchEnabled: Boolean = true,
    val futuresLiveEnabled: Boolean = false,
    val futuresLiveExecutionEnabled: Boolean = false,
    val futuresLiveDryRunEnabled: Boolean = true,
    val futuresLiveOrderSubmitEnabled: Boolean = false,
    val futuresRealCostCaptureEnabled: Boolean = false,
    val futuresLifecycleEnabled: Boolean = false,
    val futuresLifecycleMaxLossPercent: Double = 0.0,
    val futuresLifecycleMaxHoldMinutes: Long = 0,
    val futuresLifecycleStaleUnprotectedExitEnabled: Boolean = false,
    val futuresLifecycleStaleUnprotectedMaxHoldMinutes: Long = 0,
    val futuresLifecycleLongInvalidationOnTrendDown: Boolean = true,
    val futuresLifecycleShortInvalidationOnTrendUp: Boolean = true,
    val futuresLifecycleRegimeInvalidationPersistenceCycles: Int = 1,
    val participationConfidenceEnabled: Boolean = false,
    val participationConfidenceStrongScore: Double = 75.0,
    val participationConfidenceSoftCollapseScore: Double = 35.0,
    val participationConfidenceCollapsePersistenceCycles: Int = 2,
    /**
     * Threshold used only by `EntryConfidenceEvaluator.volatilityScore`. Deliberately separate from
     * [volatilityThresholdPercent], which also drives `RegimeDetector` and therefore sizing, runner
     * protection and trailing enablement. See
     * `plans/entry-confidence-volatility-rescale-v1.md`; default matches the deployed 3.0 so this
     * is behaviour-neutral until changed.
     */
    val entryConfidenceVolatilityThresholdPercent: Double = 3.0,
    val entryConfidenceShadowPersistEnabled: Boolean = false,
    val entryConfidenceV2LiveGateEnabled: Boolean = false,
    val entryConfidenceV2LiveGateMinBand: String = "NEUTRAL",
    /**
     * Lets weak follow-through lower the V3 score without also vetoing the candidate outright.
     *
     * Off by default: absent means today's double punishment. Temporary — deleted with
     * `plans/follow-through-veto-removal-v1.md`.
     */
    val entryConfidenceFollowThroughSoftEnabled: Boolean = false,
    val entryConfidenceV2RangeNeutralBuyExperimentEnabled: Boolean = false,
    val entryConfidenceV2RangeNeutralBuyAllowedContext: String = "LOWER_EDGE_STABILIZING",
    val entryConfidenceV2RangeNeutralSellExperimentEnabled: Boolean = false,
    val entryConfidenceV2RangeNeutralSellAllowedContexts: String = "UPPER_EDGE_REJECTION,UPPER_EDGE_BREAKOUT",
    val intxPortfolioUuid: String? = null,
    val intxAllocateEnabled: Boolean = false,
    val intxAllocateCurrency: String = "USD",
    val futuresMinSizePolicy: String = "SKIP",
    /** Minutes to rest an entry order; 0 submits a market order. From `FPE_WAIT`. */
    val passiveEntryWaitMinutes: Long = 0,
    val coinbaseFuturesReconciliationRequired: Boolean = true,
    val futuresMaxLeverage: Double = 1.10,
    val futuresMaxNotionalEuro: Double = 200.0,
    val futuresMaxDailyLossEuro: Double = 25.0,
    val futuresRequireExchangeStopLoss: Boolean = true,
    val futuresStopLossPercent: Double = 1.5,
    val coinbaseApiKey: String = "",
    val coinbaseApiSecret: String = "",
    val coinbaseBaseUrl: String = CoinbaseApi.BASE_URL,
    val canaryMonitoringWindowHours: Long = 24L,
    val canaryMaxExpectedDailyTrades: Int = 8,
    val canaryMaxExpectedExposurePercent: Double = 75.0,
    val coinbaseFuturesExpectedEurBalance: Double? = null,
    val coinbaseFuturesExpectedBtcBalance: Double? = null,
    val coinbaseFuturesExpectedBaselineAt: String? = null,
    val coinbaseFuturesMaxEurDrift: Double = 5.0,
    val coinbaseFuturesMaxBtcDrift: Double = 0.0001,
    val maxBtcExposurePercent: Double = 50.0,
    val buyCooldownMinutes: Long = 60,
    val tradingFeePercent: Double = 0.10,
    val slippagePercent: Double = 0.05,
    val targetBtcExposurePercent: Double = 50.0,
    val sellExposureBufferPercent: Double = 10.0,
    val sellCooldownMinutes: Long = 60,
    val rangeTargetBtcExposurePercent: Double = 55.0,
    val trendUpTargetBtcExposurePercent: Double = 70.0,
    val trendDownTargetBtcExposurePercent: Double = 35.0,
    val highVolatilityTargetBtcExposurePercent: Double = 25.0,
    val exposureBufferPercent: Double = 5.0,
    val absoluteMaxBtcExposurePercent: Double = 85.0,
    val adaptiveExposureGeometryEnabled: Boolean = false,
    val adaptiveBuyThresholdOffsetPercent: Double = 0.0,
    val adaptiveSellThresholdOffsetPercent: Double = 0.0,
    val exposureBandModelEnabled: Boolean = false,
    val exposureBandBuyThresholdOffsetPercent: Double = -2.0,
    val exposureBandSellThresholdOffsetPercent: Double = 7.0,
    val exposureBandRangeBuyThresholdOffsetPercent: Double? = null,
    val exposureBandRangeSellThresholdOffsetPercent: Double? = null,
    val exposureBandTrendUpBuyThresholdOffsetPercent: Double? = null,
    val exposureBandTrendUpSellThresholdOffsetPercent: Double? = null,
    val exposureBandTrendDownBuyThresholdOffsetPercent: Double? = null,
    val exposureBandTrendDownSellThresholdOffsetPercent: Double? = null,
    val exposureBandHighVolBuyThresholdOffsetPercent: Double? = null,
    val exposureBandHighVolSellThresholdOffsetPercent: Double? = null,
    val positionRebalancingEnabled: Boolean = false,
    val rebalanceThresholdPercent: Double = 10.0,
    val rebalanceAllocationPercent: Double = 15.0,
    val rebalanceCooldownMinutes: Long = 240,
    val strategyRouterEnabled: Boolean = false,
    val trendUpStrategyAllocationPercent: Double = 5.0,
    val trendUpMaxSmaPremiumPercent: Double = 1.5,
    val trendUpCooldownMinutes: Long = 240,
    val trendUpExposureRetentionEnabled: Boolean = true,
    val trendUpRetentionPartialSellEnabled: Boolean = true,
    val trendUpRetentionPartialSellAllocationPercent: Double = 5.0,
    val trendUpRetentionWindowMinutes: Long = 1440,
    val trendUpRetentionFloorPercent: Double = 60.0,
    val trendUpRetentionAllowSellAbovePercent: Double = 70.0,
    val trendUpRetentionRequireAboveSma20: Boolean = true,
    val trendUpRetentionMaxSmaBreakPercent: Double = 1.0,
    val trendEpisodeEnabled: Boolean = false,
    val trendEpisodeExitConfirmCandles: Int = 4,
    val trendEpisodeSingleEntryEnabled: Boolean = true,
    val trendEpisodeEntryAllocationPercent: Double = 5.0,
    val trendEpisodeMaxEntryExposurePercent: Double = 70.0,
    val trendEpisodeRetentionEnabled: Boolean = false,
    val trendEpisodePartialSellAllocationPercent: Double = 3.0,
    val trendEpisodeRetentionFloorPercent: Double = 60.0,
    val trendEpisodeRetentionAllowSellAbovePercent: Double = 70.0,
    val trendEpisodeRetentionWindowMinutes: Long = 1440,
    val trendCampaignEnabled: Boolean = false,
    val trendCampaignMinTrendUpCandles: Int = 6,
    val trendCampaignExitConfirmCandles: Int = 12,
    val trendCampaignCooldownMinutesAfterExit: Long = 1440,
    val trendCampaignSingleEntryEnabled: Boolean = true,
    val trendCampaignEntryAllocationPercent: Double = 5.0,
    val trendCampaignMaxEntryExposurePercent: Double = 70.0,
    val trendCampaignRetentionEnabled: Boolean = true,
    val trendCampaignPartialSellAllocationPercent: Double = 3.0,
    val trendCampaignRetentionFloorPercent: Double = 60.0,
    val trendCampaignRetentionAllowSellAbovePercent: Double = 70.0,
    val trendCampaignRetentionWindowMinutes: Long = 1440,
    val campaignQualityScoringEnabled: Boolean = false,
    val campaignQualityMinScore: Double = 0.0,
    val campaignQualityMaxVolatilityPercent: Double = 4.0,
    val campaignQualityMaxSma20PremiumPercent: Double = 3.0,
    val campaignQualityRecentHighVolatilityLookbackCandles: Int = 8,
    val adaptiveDownsideReleaseEnabled: Boolean = false,
    val adaptiveDownsideTier1PersistenceCandles: Int = 3,
    val adaptiveDownsideTier2PersistenceCandles: Int = 6,
    val adaptiveDownsideTier1TrendDownTargetBtcExposurePercent: Double = 32.0,
    val adaptiveDownsideTier2TrendDownTargetBtcExposurePercent: Double = 30.0,
    val adaptiveDownsideTier1SellCooldownMinutes: Long = 45,
    val adaptiveDownsideTier2SellCooldownMinutes: Long = 30,
    val adaptiveDownsideAllowReleaseOnHold: Boolean = true,
    val adaptiveDownsideTier1ReleaseAllocationPercent: Double = 2.0,
    val adaptiveDownsideTier2ReleaseAllocationPercent: Double = 6.0,
    val adaptiveDownsideRequireVolatilityExpansion: Boolean = true,
    val adaptiveDownsideMaxReleaseSignalsPerTrendDownWindow: Int = 2,
    val trendStabilityGuardEnabled: Boolean = false,
    val trendStabilityMinScore: Double = 70.0,
    val trendStabilityBuyChallengerEnabled: Boolean = false,
    val trendStabilityBuyChallengerMinScore: Double = 65.0,
    val trendStabilityBuyChallengerMaxScore: Double = 70.0,
    /**
     * Grouped rather than flat because [AppConfig]'s constructor is at the JVM's 255-slot limit -
     * see `plans/app-config-slot-limit-v1.md` and `AppConfigSlotLimitTest`. Nineteen properties
     * became one slot here. Prefer nesting for any new cluster.
     */
    val regimeAware: RegimeAwareSettings = RegimeAwareSettings(),
) {
    /** See [com.banjii.bot.risk.RiskEngineConfig.longNeutralBiasOnlyEnabled]. */
    var longNeutralBiasOnlyEnabled: Boolean = false
        internal set

    var bearishRangeBuyFreshSetupResetEnabled: Boolean = false
        internal set

    var bearishRangeBuyFreshSetupResetMinLossPercent: Double =
        DEFAULT_BEARISH_RANGE_BUY_FRESH_SETUP_RESET_MIN_LOSS_PERCENT
        internal set

    var futuresLifecycleQualityInvalidationEnabled: Boolean = false
        internal set

    var futuresLifecycleQualityInvalidationMinHoldMinutes: Long = 45
        internal set

    var futuresLifecycleQualityInvalidationMinAdversePnlPercent: Double = 0.35
        internal set

    var futuresLifecycleQualityInvalidationPersistenceCycles: Int = 3
        internal set

    var futuresFundingSnapshotCaptureEnabled: Boolean = false
        internal set

    var entryArchetypePolicyEnabled: Boolean = false
        internal set

    var entryArchetypePolicyLiveEnforcementEnabled: Boolean = false
        internal set

    var futuresMultiAssetExposureAllocatorRuntimeConfig: FuturesMultiAssetExposureAllocatorConfig =
        FuturesMultiAssetExposureAllocatorConfig()
        internal set

    var positionGuardianRuntimeConfig: PositionGuardianConfig =
        PositionGuardianConfig()
        internal set

    fun strategyConfig(): StrategyConfig =
        StrategyConfig(
            strategyVersion = strategyVersion,
            experimentName = experimentName,
            strategyRouterEnabled = strategyRouterEnabled,
            tradeAllocationPercent = tradeAllocationPercent,
            trendUpStrategyAllocationPercent = trendUpStrategyAllocationPercent,
            trendUpMaxSmaPremiumPercent = trendUpMaxSmaPremiumPercent,
            trendUpTargetBtcExposurePercent = trendUpTargetBtcExposurePercent,
        )

    fun campaignConfig(): CampaignConfig =
        CampaignConfig(
            trendCampaignEnabled = trendCampaignEnabled,
            trendCampaignMinTrendUpCandles = trendCampaignMinTrendUpCandles,
            trendCampaignExitConfirmCandles = trendCampaignExitConfirmCandles,
            trendCampaignCooldownMinutesAfterExit = trendCampaignCooldownMinutesAfterExit,
            trendCampaignSingleEntryEnabled = trendCampaignSingleEntryEnabled,
            trendCampaignEntryAllocationPercent = trendCampaignEntryAllocationPercent,
            trendCampaignMaxEntryExposurePercent = trendCampaignMaxEntryExposurePercent,
            trendCampaignRetentionEnabled = trendCampaignRetentionEnabled,
            trendCampaignRetentionFloorPercent = trendCampaignRetentionFloorPercent,
            trendCampaignRetentionAllowSellAbovePercent = trendCampaignRetentionAllowSellAbovePercent,
            trendCampaignPartialSellAllocationPercent = trendCampaignPartialSellAllocationPercent,
            trendCampaignRetentionWindowMinutes = trendCampaignRetentionWindowMinutes,
            campaignQualityScoringEnabled = campaignQualityScoringEnabled,
            campaignQualityMinScore = campaignQualityMinScore,
            campaignQualityMaxVolatilityPercent = campaignQualityMaxVolatilityPercent,
            campaignQualityMaxSma20PremiumPercent = campaignQualityMaxSma20PremiumPercent,
            campaignQualityRecentHighVolatilityLookbackCandles = campaignQualityRecentHighVolatilityLookbackCandles,
            adaptiveDownsideReleaseEnabled = adaptiveDownsideReleaseEnabled,
            adaptiveDownsideTier1PersistenceCandles = adaptiveDownsideTier1PersistenceCandles,
            adaptiveDownsideTier2PersistenceCandles = adaptiveDownsideTier2PersistenceCandles,
            adaptiveDownsideTier1TrendDownTargetBtcExposurePercent = adaptiveDownsideTier1TrendDownTargetBtcExposurePercent,
            adaptiveDownsideTier2TrendDownTargetBtcExposurePercent = adaptiveDownsideTier2TrendDownTargetBtcExposurePercent,
            adaptiveDownsideTier1SellCooldownMinutes = adaptiveDownsideTier1SellCooldownMinutes,
            adaptiveDownsideTier2SellCooldownMinutes = adaptiveDownsideTier2SellCooldownMinutes,
            adaptiveDownsideAllowReleaseOnHold = adaptiveDownsideAllowReleaseOnHold,
            adaptiveDownsideTier1ReleaseAllocationPercent = adaptiveDownsideTier1ReleaseAllocationPercent,
            adaptiveDownsideTier2ReleaseAllocationPercent = adaptiveDownsideTier2ReleaseAllocationPercent,
            adaptiveDownsideRequireVolatilityExpansion = adaptiveDownsideRequireVolatilityExpansion,
            adaptiveDownsideMaxReleaseSignalsPerTrendDownWindow = adaptiveDownsideMaxReleaseSignalsPerTrendDownWindow,
            trendEpisodeEnabled = trendEpisodeEnabled,
            trendEpisodeExitConfirmCandles = trendEpisodeExitConfirmCandles,
            trendEpisodeSingleEntryEnabled = trendEpisodeSingleEntryEnabled,
            trendEpisodeEntryAllocationPercent = trendEpisodeEntryAllocationPercent,
            trendEpisodeMaxEntryExposurePercent = trendEpisodeMaxEntryExposurePercent,
            trendEpisodeRetentionEnabled = trendEpisodeRetentionEnabled,
            trendEpisodePartialSellAllocationPercent = trendEpisodePartialSellAllocationPercent,
            trendEpisodeRetentionFloorPercent = trendEpisodeRetentionFloorPercent,
            trendEpisodeRetentionAllowSellAbovePercent = trendEpisodeRetentionAllowSellAbovePercent,
            trendEpisodeRetentionWindowMinutes = trendEpisodeRetentionWindowMinutes,
        )

    fun executionConfig(): ExecutionConfig =
        ExecutionConfig(
            executionMode = executionMode,
            futuresLiveProvider = futuresLiveProvider,
            futuresProductId = futuresProductId,
            venueScopedRiskEnabled = venueScopedRiskEnabled,
            tradingEnabled = tradingEnabled,
            killSwitchEnabled = killSwitchEnabled,
            futuresLiveEnabled = futuresLiveEnabled,
            futuresLiveExecutionEnabled = futuresLiveExecutionEnabled,
            futuresLiveDryRunEnabled = futuresLiveDryRunEnabled,
            futuresLiveOrderSubmitEnabled = futuresLiveOrderSubmitEnabled,
            futuresRealCostCaptureEnabled = futuresRealCostCaptureEnabled,
            futuresFundingSnapshotCaptureEnabled = futuresFundingSnapshotCaptureEnabled,
            futuresLifecycleEnabled = futuresLifecycleEnabled,
            futuresLifecycleMaxLossPercent = futuresLifecycleMaxLossPercent,
            futuresLifecycleMaxHoldMinutes = futuresLifecycleMaxHoldMinutes,
            futuresLifecycleStaleUnprotectedExitEnabled = futuresLifecycleStaleUnprotectedExitEnabled,
            futuresLifecycleStaleUnprotectedMaxHoldMinutes = futuresLifecycleStaleUnprotectedMaxHoldMinutes,
            futuresLifecycleLongInvalidationOnTrendDown = futuresLifecycleLongInvalidationOnTrendDown,
            futuresLifecycleShortInvalidationOnTrendUp = futuresLifecycleShortInvalidationOnTrendUp,
            futuresLifecycleQualityInvalidationEnabled = futuresLifecycleQualityInvalidationEnabled,
            futuresLifecycleQualityInvalidationMinHoldMinutes = futuresLifecycleQualityInvalidationMinHoldMinutes,
            futuresLifecycleQualityInvalidationMinAdversePnlPercent = futuresLifecycleQualityInvalidationMinAdversePnlPercent,
            futuresLifecycleQualityInvalidationPersistenceCycles = futuresLifecycleQualityInvalidationPersistenceCycles,
            intxPortfolioUuid = intxPortfolioUuid,
            intxAllocateEnabled = intxAllocateEnabled,
            intxAllocateCurrency = intxAllocateCurrency,
            futuresMinSizePolicy = futuresMinSizePolicy,
            passiveEntryWaitMinutes = passiveEntryWaitMinutes,
            futuresMaxLeverage = futuresMaxLeverage,
            futuresMaxNotionalEuro = futuresMaxNotionalEuro,
            futuresMultiAssetExposureAllocatorConfig = futuresMultiAssetExposureAllocatorRuntimeConfig,
            positionGuardianConfig = positionGuardianRuntimeConfig,
            futuresMaxDailyLossEuro = futuresMaxDailyLossEuro,
            futuresRequireExchangeStopLoss = futuresRequireExchangeStopLoss,
            futuresStopLossPercent = futuresStopLossPercent,
        )

    fun coinbaseConfig(): CoinbaseConfig =
        CoinbaseConfig(
            apiKey = coinbaseApiKey,
            apiSecret = coinbaseApiSecret,
            baseUrl = coinbaseBaseUrl,
        )

    fun symbolConfig(): SymbolConfig =
        resolveCoinbaseIntxFuturesInstrument(
            symbol = activeSymbols.firstOrNull() ?: symbol,
            productId = futuresProductId,
        ).let { instrument ->
            SymbolConfig(
                tradingPair =
                    TradingPair(
                        symbol = instrument.internalSymbol,
                        baseAsset = instrument.baseAsset.code,
                        quoteAsset = instrument.quoteAsset.code,
                    ),
                venueProductId = instrument.productId,
            )
        }

    fun tradingCostConfig(): TradingCostConfig =
        TradingCostConfig(
            tradingFeePercent = tradingFeePercent,
            slippagePercent = slippagePercent,
        )

    fun reportingConfig(): ReportingConfig =
        ReportingConfig(
            canaryMonitoringWindowHours = canaryMonitoringWindowHours,
            canaryMaxExpectedDailyTrades = canaryMaxExpectedDailyTrades,
            canaryMaxExpectedExposurePercent = canaryMaxExpectedExposurePercent,
        )

    fun riskConfig(): RiskConfig =
        RiskConfig(
            maxBtcExposurePercent = maxBtcExposurePercent,
            buyCooldownMinutes = buyCooldownMinutes,
            longNeutralBiasOnlyEnabled = longNeutralBiasOnlyEnabled,
            bearishRangeBuyFreshSetupResetEnabled = bearishRangeBuyFreshSetupResetEnabled,
            bearishRangeBuyFreshSetupResetMinLossPercent = bearishRangeBuyFreshSetupResetMinLossPercent,
            trendUpCooldownMinutes = trendUpCooldownMinutes,
            targetBtcExposurePercent = targetBtcExposurePercent,
            sellExposureBufferPercent = sellExposureBufferPercent,
            sellCooldownMinutes = sellCooldownMinutes,
            rangeTargetBtcExposurePercent = rangeTargetBtcExposurePercent,
            trendUpTargetBtcExposurePercent = trendUpTargetBtcExposurePercent,
            trendDownTargetBtcExposurePercent = trendDownTargetBtcExposurePercent,
            highVolatilityTargetBtcExposurePercent = highVolatilityTargetBtcExposurePercent,
            exposureBufferPercent = exposureBufferPercent,
            absoluteMaxBtcExposurePercent = absoluteMaxBtcExposurePercent,
            adaptiveExposureGeometryEnabled = adaptiveExposureGeometryEnabled,
            adaptiveBuyThresholdOffsetPercent = adaptiveBuyThresholdOffsetPercent,
            adaptiveSellThresholdOffsetPercent = adaptiveSellThresholdOffsetPercent,
            exposureBandModelEnabled = exposureBandModelEnabled,
            exposureBandBuyThresholdOffsetPercent = exposureBandBuyThresholdOffsetPercent,
            exposureBandSellThresholdOffsetPercent = exposureBandSellThresholdOffsetPercent,
            exposureBandRangeBuyThresholdOffsetPercent = exposureBandRangeBuyThresholdOffsetPercent,
            exposureBandRangeSellThresholdOffsetPercent = exposureBandRangeSellThresholdOffsetPercent,
            exposureBandTrendUpBuyThresholdOffsetPercent = exposureBandTrendUpBuyThresholdOffsetPercent,
            exposureBandTrendUpSellThresholdOffsetPercent = exposureBandTrendUpSellThresholdOffsetPercent,
            exposureBandTrendDownBuyThresholdOffsetPercent = exposureBandTrendDownBuyThresholdOffsetPercent,
            exposureBandTrendDownSellThresholdOffsetPercent = exposureBandTrendDownSellThresholdOffsetPercent,
            exposureBandHighVolBuyThresholdOffsetPercent = exposureBandHighVolBuyThresholdOffsetPercent,
            exposureBandHighVolSellThresholdOffsetPercent = exposureBandHighVolSellThresholdOffsetPercent,
            volatilityThresholdPercent = volatilityThresholdPercent,
            trendUpExposureRetentionEnabled = trendUpExposureRetentionEnabled,
            trendUpRetentionPartialSellEnabled = trendUpRetentionPartialSellEnabled,
            trendUpRetentionPartialSellAllocationPercent = trendUpRetentionPartialSellAllocationPercent,
            trendUpRetentionWindowMinutes = trendUpRetentionWindowMinutes,
            trendUpRetentionFloorPercent = trendUpRetentionFloorPercent,
            trendUpRetentionAllowSellAbovePercent = trendUpRetentionAllowSellAbovePercent,
            trendUpRetentionRequireAboveSma20 = trendUpRetentionRequireAboveSma20,
            trendUpRetentionMaxSmaBreakPercent = trendUpRetentionMaxSmaBreakPercent,
            trendEpisodeRetentionEnabled = trendEpisodeRetentionEnabled,
            trendEpisodePartialSellAllocationPercent = trendEpisodePartialSellAllocationPercent,
            trendEpisodeRetentionWindowMinutes = trendEpisodeRetentionWindowMinutes,
            trendEpisodeRetentionFloorPercent = trendEpisodeRetentionFloorPercent,
            trendEpisodeRetentionAllowSellAbovePercent = trendEpisodeRetentionAllowSellAbovePercent,
            trendCampaignRetentionEnabled = trendCampaignRetentionEnabled,
            trendCampaignPartialSellAllocationPercent = trendCampaignPartialSellAllocationPercent,
            trendCampaignRetentionWindowMinutes = trendCampaignRetentionWindowMinutes,
            trendCampaignRetentionFloorPercent = trendCampaignRetentionFloorPercent,
            trendCampaignRetentionAllowSellAbovePercent = trendCampaignRetentionAllowSellAbovePercent,
        )

    fun riskEngineConfig(): RiskEngineConfig = riskConfig().asRiskEngineConfig()

    fun trendStabilityConfig(): TrendStabilityConfig =
        TrendStabilityConfig(
            enabled = trendStabilityGuardEnabled,
            minScore = trendStabilityMinScore,
            buyChallengerEnabled = trendStabilityBuyChallengerEnabled,
            buyChallengerMinScore = trendStabilityBuyChallengerMinScore,
            buyChallengerMaxScore = trendStabilityBuyChallengerMaxScore,
        )

    fun futuresLifecycleConfig(): FuturesLifecycleConfig =
        FuturesLifecycleConfig(
            enabled = futuresLifecycleEnabled,
            maxLossPercent = futuresLifecycleMaxLossPercent,
            maxHoldMinutes = futuresLifecycleMaxHoldMinutes,
            longInvalidationOnTrendDown = futuresLifecycleLongInvalidationOnTrendDown,
            shortInvalidationOnTrendUp = futuresLifecycleShortInvalidationOnTrendUp,
        )

    fun regimeAwarePolicyConfig(): RegimeAwarePolicyConfig =
        RegimeAwarePolicyConfig(
            enabled = regimeAware.policyEnabled,
            logOnly = regimeAware.policyLogOnly,
            applyRegimes =
                regimeAware.applyRegimes
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .mapNotNull { raw ->
                        runCatching { com.banjii.bot.model.MarketRegime.valueOf(raw.uppercase()) }.getOrNull()
                    }
                    .toSet()
                    .ifEmpty { setOf(com.banjii.bot.model.MarketRegime.RANGE, com.banjii.bot.model.MarketRegime.HIGH_VOLATILITY) },
            applyExposureCap = regimeAware.applyExposureCap,
            applyBuyCooldown = regimeAware.applyBuyCooldown,
            applySellCooldown = regimeAware.applySellCooldown,
            volatilityWeight = regimeAware.volatilityWeight,
            trendInstabilityWeight = regimeAware.trendInstabilityWeight,
            smaDislocationWeight = regimeAware.smaDislocationWeight,
            downsideWeight = regimeAware.downsideWeight,
            volatilityPressureAtPercent = regimeAware.volatilityPressureAtPercent,
            smaDislocationAtPercent = regimeAware.smaDislocationAtPercent,
            trendInstabilityAtStreak = regimeAware.trendInstabilityAtStreak,
            downsidePressureAtRejectedSells = regimeAware.downsidePressureAtRejectedSells,
            pressureDecayPerCycle = regimeAware.pressureDecayPerCycle,
            maxExposureCapTightening = regimeAware.maxExposureCapTightening,
            maxSellCooldownIncrease = regimeAware.maxSellCooldownIncrease,
            maxBuyCooldownIncrease = regimeAware.maxBuyCooldownIncrease,
            maxTrendStabilityScoreIncrease = regimeAware.maxTrendStabilityScoreIncrease,
        )
}

private fun resolveCoinbaseIntxFuturesInstrument(
    symbol: String,
    productId: String,
): CoinbaseIntxFuturesInstrument =
    CoinbaseIntxFuturesInstrument.resolve(
        symbol = symbol,
        productId = productId,
    )

/**
 * Regime-aware policy inputs, grouped out of [AppConfig]'s primary constructor to stay under the
 * JVM's 255-slot limit. Values, defaults and env-var names are unchanged; only the nesting moved.
 */
data class RegimeAwareSettings(
    val policyEnabled: Boolean = false,
    val policyLogOnly: Boolean = true,
    val applyRegimes: String = "RANGE,HIGH_VOLATILITY",
    val applyExposureCap: Boolean = true,
    val applyBuyCooldown: Boolean = false,
    val applySellCooldown: Boolean = false,
    val volatilityWeight: Double = 0.35,
    val trendInstabilityWeight: Double = 0.25,
    val smaDislocationWeight: Double = 0.20,
    val downsideWeight: Double = 0.20,
    val volatilityPressureAtPercent: Double = 4.0,
    val smaDislocationAtPercent: Double = 2.5,
    val trendInstabilityAtStreak: Int = 6,
    val downsidePressureAtRejectedSells: Int = 3,
    val pressureDecayPerCycle: Double = 0.08,
    val maxExposureCapTightening: Double = 0.40,
    val maxSellCooldownIncrease: Double = 2.0,
    val maxBuyCooldownIncrease: Double = 1.5,
    val maxTrendStabilityScoreIncrease: Double = 12.0,
)
