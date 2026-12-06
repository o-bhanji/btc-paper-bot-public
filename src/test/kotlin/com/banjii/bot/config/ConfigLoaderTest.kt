package com.banjii.bot.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path

class ConfigLoaderTest {
    @Test
    fun `loads V1_2 rollback defaults from environment`() {
        val config =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "STRATEGY_ROUTER_ENABLED" to "false",
                            "TREND_CAMPAIGN_ENABLED" to "false",
                            "STRATEGY_VERSION" to "V1.2",
                            "EXPERIMENT_NAME" to "",
                        )
                },
            ).load()

        assertThat(config.strategyRouterEnabled).isFalse()
        assertThat(config.trendCampaignEnabled).isFalse()
        assertThat(config.strategyVersion).isEqualTo("V1.2")
        assertThat(config.experimentName).isNull()
        assertThat(config.executionMode).isEqualTo("PAPER")
        assertThat(config.tradingEnabled).isFalse()
        assertThat(config.killSwitchEnabled).isTrue()
        assertThat(config.futuresLiveDryRunEnabled).isTrue()
        assertThat(config.futuresLifecycleRegimeInvalidationPersistenceCycles).isEqualTo(1)
        assertThat(config.coinbaseConfig().baseUrl).isEqualTo("https://api.coinbase.com")
    }

    @Test
    fun `resolves btc futures instrument metadata from default product`() {
        val config =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = { baseEnvironment() },
            ).load()

        val symbolConfig = config.symbolConfig()

        assertThat(symbolConfig.symbol).isEqualTo("BTCEUR")
        assertThat(symbolConfig.venueProductId).isEqualTo("BTC-PERP-INTX")
        assertThat(symbolConfig.baseAsset).isEqualTo("BTC")
        assertThat(symbolConfig.quoteAsset).isEqualTo("EUR")
    }

    @Test
    fun `resolves eth futures instrument metadata from configured product`() {
        val config =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "SYMBOL" to "ETHEUR",
                            "FUTURES_PRODUCT_ID" to "ETH-PERP-INTX",
                        )
                },
            ).load()

        val symbolConfig = config.symbolConfig()

        assertThat(symbolConfig.symbol).isEqualTo("ETHEUR")
        assertThat(symbolConfig.venueProductId).isEqualTo("ETH-PERP-INTX")
        assertThat(symbolConfig.baseAsset).isEqualTo("ETH")
        assertThat(symbolConfig.quoteAsset).isEqualTo("EUR")
    }

    @Test
    fun `resolves sol futures instrument metadata from configured product`() {
        val config =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "SYMBOL" to "SOLEUR",
                            "FUTURES_PRODUCT_ID" to "SOL-PERP-INTX",
                        )
                },
            ).load()

        val symbolConfig = config.symbolConfig()

        assertThat(symbolConfig.symbol).isEqualTo("SOLEUR")
        assertThat(symbolConfig.venueProductId).isEqualTo("SOL-PERP-INTX")
        assertThat(symbolConfig.baseAsset).isEqualTo("SOL")
        assertThat(symbolConfig.quoteAsset).isEqualTo("EUR")
    }

    @Test
    fun `resolves xrp futures instrument metadata from configured product`() {
        val config =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "SYMBOL" to "XRPEUR",
                            "FUTURES_PRODUCT_ID" to "XRP-PERP-INTX",
                        )
                },
            ).load()

        val symbolConfig = config.symbolConfig()

        assertThat(symbolConfig.symbol).isEqualTo("XRPEUR")
        assertThat(symbolConfig.venueProductId).isEqualTo("XRP-PERP-INTX")
        assertThat(symbolConfig.baseAsset).isEqualTo("XRP")
        assertThat(symbolConfig.quoteAsset).isEqualTo("EUR")
    }

    @Test
    fun `loads futures funding snapshot capture flag from environment`() {
        val config =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "FUTURES_FUNDING_SNAPSHOT_CAPTURE_ENABLED" to "true",
                        )
                },
            ).load()

        assertThat(config.futuresFundingSnapshotCaptureEnabled).isTrue()
        assertThat(config.executionConfig().futuresFundingSnapshotCaptureEnabled).isTrue()
    }

    @Test
    fun `loads futures multi asset exposure allocator config from environment`() {
        val config =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "FUTURES_MULTI_ASSET_ALLOCATOR_ENABLED" to "true",
                            "FUTURES_MULTI_ASSET_ALLOCATOR_ASSET_MULTIPLIERS" to "BTC:0.40,ETH:0.90,SOL:0.30",
                            "FAP" to "E:0.5:2",
                            "FUTURES_MULTI_ASSET_ALLOCATOR_POLICY_MULTIPLIERS" to
                                "ETH_RBD_BUY_EARLY_STABILIZATION_REVERSAL:0.50",
                            "FUTURES_MULTI_ASSET_ALLOCATOR_POLICY_MAX_LEVERAGE" to
                                "ETH_RBD_BUY_EARLY_STABILIZATION_REVERSAL:2.00",
                            "FMAA_EDGE" to "E:S:R:B:65:70:TC:1000:5",
                            "FUTURES_MULTI_ASSET_ALLOCATOR_TARGET_ALLOCATION_PERCENTS" to
                                "BTC:25.0,ETH:35.0,SOL:15.0",
                            "FUTURES_MULTI_ASSET_ALLOCATOR_SAME_DIRECTION_MULTIPLIER" to "0.35",
                            "FUTURES_MULTI_ASSET_ALLOCATOR_MAX_SAME_DIRECTION_EXPOSURE_PERCENT" to "45.0",
                            "FUTURES_MULTI_ASSET_ALLOCATOR_MAX_TOTAL_EXPOSURE_PERCENT" to "85.0",
                        )
                },
            ).load()

        val allocatorConfig = config.executionConfig().futuresMultiAssetExposureAllocatorConfig

        assertThat(config.futuresMultiAssetExposureAllocatorRuntimeConfig.enabled).isTrue()
        assertThat(allocatorConfig.enabled).isTrue()
        assertThat(allocatorConfig.assetMultipliers).isEqualTo("BTC:0.40,ETH:0.90,SOL:0.30")
        assertThat(allocatorConfig.policySizing)
            .isEqualTo("E:0.5:2")
        assertThat(allocatorConfig.policyMultipliers)
            .isEqualTo("ETH_RBD_BUY_EARLY_STABILIZATION_REVERSAL:0.50")
        assertThat(allocatorConfig.policyMaxLeverage)
            .isEqualTo("ETH_RBD_BUY_EARLY_STABILIZATION_REVERSAL:2.00")
        assertThat(allocatorConfig.edgeSizing)
            .isEqualTo("E:S:R:B:65:70:TC:1000:5")
        assertThat(allocatorConfig.targetAllocationPercents).isEqualTo("BTC:25.0,ETH:35.0,SOL:15.0")
        assertThat(allocatorConfig.sameDirectionExposureMultiplier).isEqualTo(0.35)
        assertThat(allocatorConfig.maxSameDirectionExposurePercent).isEqualTo(45.0)
        assertThat(allocatorConfig.maxTotalExposurePercent).isEqualTo(85.0)
    }

    @Test
    fun `loads position guardian config from environment`() {
        val config =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "PG_ENABLED" to "true",
                            "PG_MODE" to "ENFORCE",
                            "PG_TICK_SECONDS" to "15",
                            "PG_MAX_UPDATES" to "12",
                            "POSITION_GUARDIAN_MAX_ACTIVE_MINUTES" to "180",
                            "POSITION_GUARDIAN_MIN_STOP_IMPROVEMENT_PERCENT" to "0.08",
                            "POSITION_GUARDIAN_ERROR_COOLDOWN_SECONDS" to "45",
                            "PEP" to "true",
                            "PEP_T" to "0.22",
                            "PEP_N" to "900",
                            "PEP_L" to "5",
                        )
                },
            ).load()

        val guardianConfig = config.executionConfig().positionGuardianConfig

        assertThat(guardianConfig.enabled).isTrue()
        assertThat(guardianConfig.mode).isEqualTo(PositionGuardianMode.ENFORCE)
        assertThat(guardianConfig.tickSeconds).isEqualTo(15)
        assertThat(guardianConfig.maxActiveMinutes).isEqualTo(180)
        assertThat(guardianConfig.minStopImprovementPercent).isEqualTo(0.08)
        assertThat(guardianConfig.maxUpdatesPerPosition).isEqualTo(12)
        assertThat(guardianConfig.errorCooldownSeconds).isEqualTo(45)
        assertThat(guardianConfig.premiumEarlyProtectionEnabled).isTrue()
        assertThat(guardianConfig.premiumEarlyProtectionTriggerPercent).isEqualTo(0.22)
        assertThat(guardianConfig.premiumEarlyProtectionMinNotional).isEqualTo(900.0)
        assertThat(guardianConfig.premiumEarlyProtectionMinLeverage).isEqualTo(5.0)
    }

    @Test
    fun `loads safe position guardian defaults`() {
        val config =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = { baseEnvironment() },
            ).load()

        val guardianConfig = config.executionConfig().positionGuardianConfig

        assertThat(guardianConfig.enabled).isFalse()
        assertThat(guardianConfig.mode).isEqualTo(PositionGuardianMode.OBSERVE)
        assertThat(guardianConfig.tickSeconds).isEqualTo(30)
        assertThat(guardianConfig.maxActiveMinutes).isEqualTo(360)
        assertThat(guardianConfig.minStopImprovementPercent).isEqualTo(0.05)
        assertThat(guardianConfig.maxUpdatesPerPosition).isEqualTo(20)
        assertThat(guardianConfig.errorCooldownSeconds).isEqualTo(60)
        assertThat(guardianConfig.premiumEarlyProtectionEnabled).isFalse()
        assertThat(guardianConfig.premiumEarlyProtectionTriggerPercent).isEqualTo(0.22)
        assertThat(guardianConfig.premiumEarlyProtectionMinNotional).isEqualTo(900.0)
        assertThat(guardianConfig.premiumEarlyProtectionMinLeverage).isEqualTo(5.0)
    }

    @Test
    fun `rejects mismatched symbol and futures product metadata`() {
        val loader =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "SYMBOL" to "ETHEUR",
                            "FUTURES_PRODUCT_ID" to "BTC-PERP-INTX",
                        )
                },
            )

        val exception = org.junit.jupiter.api.assertThrows<IllegalStateException> { loader.load() }

        assertThat(exception.message)
            .contains("Configured SYMBOL='ETHEUR' does not match FUTURES_PRODUCT_ID='BTC-PERP-INTX'")
    }

    @Test
    fun `loads futures lifecycle regime invalidation persistence override from environment`() {
        val config =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "FUTURES_LIFECYCLE_REGIME_INVALIDATION_PERSISTENCE_CYCLES" to "2",
                        )
                },
            ).load()

        assertThat(config.futuresLifecycleRegimeInvalidationPersistenceCycles).isEqualTo(2)
    }

    @Test
    fun `loads futures lifecycle stale unprotected exit defaults and overrides from environment`() {
        val defaultConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = { baseEnvironment() },
            ).load()

        assertThat(defaultConfig.futuresLifecycleStaleUnprotectedExitEnabled).isFalse()
        assertThat(defaultConfig.futuresLifecycleStaleUnprotectedMaxHoldMinutes).isEqualTo(0)

        val overriddenConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "FUTURES_LIFECYCLE_STALE_UNPROTECTED_EXIT_ENABLED" to "true",
                            "FUTURES_LIFECYCLE_STALE_UNPROTECTED_MAX_HOLD_MINUTES" to "480",
                        )
                },
            ).load()

        assertThat(overriddenConfig.futuresLifecycleStaleUnprotectedExitEnabled).isTrue()
        assertThat(overriddenConfig.futuresLifecycleStaleUnprotectedMaxHoldMinutes).isEqualTo(480)

        val compactAliasConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "FLC_STALE_UNPROT_EXIT" to "true",
                            "FLC_STALE_UNPROT_MAX_MIN" to "480",
                        )
                },
            ).load()

        assertThat(compactAliasConfig.futuresLifecycleStaleUnprotectedExitEnabled).isTrue()
        assertThat(compactAliasConfig.futuresLifecycleStaleUnprotectedMaxHoldMinutes).isEqualTo(480)

        val singleAliasConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "FLC_STALE_UNPROT_MIN" to "480",
                        )
                },
            ).load()

        assertThat(singleAliasConfig.futuresLifecycleStaleUnprotectedExitEnabled).isTrue()
        assertThat(singleAliasConfig.futuresLifecycleStaleUnprotectedMaxHoldMinutes).isEqualTo(480)
    }

    @Test
    fun `loads futures lifecycle quality invalidation defaults and overrides from environment`() {
        val defaultConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = { baseEnvironment() },
            ).load()

        assertThat(defaultConfig.futuresLifecycleQualityInvalidationEnabled).isFalse()
        assertThat(defaultConfig.futuresLifecycleQualityInvalidationMinHoldMinutes).isEqualTo(45)
        assertThat(defaultConfig.futuresLifecycleQualityInvalidationMinAdversePnlPercent).isEqualTo(0.35)
        assertThat(defaultConfig.futuresLifecycleQualityInvalidationPersistenceCycles).isEqualTo(3)

        val overriddenConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "FUTURES_LIFECYCLE_QUALITY_INVALIDATION_ENABLED" to "true",
                            "FUTURES_LIFECYCLE_QUALITY_INVALIDATION_MIN_HOLD_MINUTES" to "30",
                            "FUTURES_LIFECYCLE_QUALITY_INVALIDATION_MIN_ADVERSE_PNL_PERCENT" to "0.25",
                            "FUTURES_LIFECYCLE_QUALITY_INVALIDATION_PERSISTENCE_CYCLES" to "3",
                        )
                },
            ).load()

        assertThat(overriddenConfig.futuresLifecycleQualityInvalidationEnabled).isTrue()
        assertThat(overriddenConfig.futuresLifecycleQualityInvalidationMinHoldMinutes).isEqualTo(30)
        assertThat(overriddenConfig.futuresLifecycleQualityInvalidationMinAdversePnlPercent).isEqualTo(0.25)
        assertThat(overriddenConfig.futuresLifecycleQualityInvalidationPersistenceCycles).isEqualTo(3)
    }

    @Test
    fun `loads futures lifecycle range drift thesis invalidation defaults and overrides from environment`() {
        val defaultTpSlConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = { baseEnvironment() },
            ).loadFuturesTpSlConfig()

        assertThat(defaultTpSlConfig.rangeDriftThesisInvalidationEnabled).isFalse()
        assertThat(defaultTpSlConfig.rangeDriftThesisInvalidationMinHoldMinutes).isEqualTo(45)
        assertThat(defaultTpSlConfig.rangeDriftThesisInvalidationMinAdversePnlPercent).isEqualTo(0.35)

        val overriddenTpSlConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "FUTURES_LIFECYCLE_RANGE_DRIFT_THESIS_INVALIDATION_ENABLED" to "true",
                            "FUTURES_LIFECYCLE_RANGE_DRIFT_THESIS_INVALIDATION_MIN_HOLD_MINUTES" to "30",
                            "FUTURES_LIFECYCLE_RANGE_DRIFT_THESIS_INVALIDATION_MIN_ADVERSE_PNL_PERCENT" to "0.25",
                        )
                },
            ).loadFuturesTpSlConfig()

        assertThat(overriddenTpSlConfig.rangeDriftThesisInvalidationEnabled).isTrue()
        assertThat(overriddenTpSlConfig.rangeDriftThesisInvalidationMinHoldMinutes).isEqualTo(30)
        assertThat(overriddenTpSlConfig.rangeDriftThesisInvalidationMinAdversePnlPercent).isEqualTo(0.25)
    }

    @Test
    fun `loads trend stability buy challenger defaults and overrides from environment`() {
        val defaultConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = { baseEnvironment() },
            ).load()

        assertThat(defaultConfig.trendStabilityBuyChallengerEnabled).isFalse()
        assertThat(defaultConfig.trendStabilityBuyChallengerMinScore).isEqualTo(65.0)
        assertThat(defaultConfig.trendStabilityBuyChallengerMaxScore).isEqualTo(70.0)

        val overriddenConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "TREND_STABILITY_BUY_CHALLENGER_ENABLED" to "true",
                            "TREND_STABILITY_BUY_CHALLENGER_MIN_SCORE" to "64.5",
                            "TREND_STABILITY_BUY_CHALLENGER_MAX_SCORE" to "69.5",
                        )
                },
            ).load()

        assertThat(overriddenConfig.trendStabilityBuyChallengerEnabled).isTrue()
        assertThat(overriddenConfig.trendStabilityBuyChallengerMinScore).isEqualTo(64.5)
        assertThat(overriddenConfig.trendStabilityBuyChallengerMaxScore).isEqualTo(69.5)
    }

    @Test
    fun `loads bearish range buy fresh setup reset defaults and overrides from environment`() {
        val defaultConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = { baseEnvironment() },
            ).load()

        assertThat(defaultConfig.bearishRangeBuyFreshSetupResetEnabled).isFalse()
        assertThat(defaultConfig.bearishRangeBuyFreshSetupResetMinLossPercent).isEqualTo(0.20)

        val overriddenConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "BEARISH_RANGE_BUY_FRESH_SETUP_RESET_ENABLED" to "true",
                            "BEARISH_RANGE_BUY_FRESH_SETUP_RESET_MIN_LOSS_PERCENT" to "0.35",
                        )
                },
            ).load()

        assertThat(overriddenConfig.bearishRangeBuyFreshSetupResetEnabled).isTrue()
        assertThat(overriddenConfig.bearishRangeBuyFreshSetupResetMinLossPercent).isEqualTo(0.35)
    }

    @Test
    fun `loads entry confidence v2 live gate defaults and overrides from environment`() {
        val defaultConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = { baseEnvironment() },
            ).load()

        assertThat(defaultConfig.entryConfidenceV2LiveGateEnabled).isFalse()
        assertThat(defaultConfig.entryConfidenceV2LiveGateMinBand).isEqualTo("NEUTRAL")
        assertThat(defaultConfig.entryConfidenceV2RangeNeutralBuyExperimentEnabled).isFalse()
        assertThat(defaultConfig.entryConfidenceV2RangeNeutralBuyAllowedContext).isEqualTo("LOWER_EDGE_STABILIZING")
        assertThat(defaultConfig.entryConfidenceV2RangeNeutralSellExperimentEnabled).isFalse()
        assertThat(defaultConfig.entryConfidenceV2RangeNeutralSellAllowedContexts)
            .isEqualTo("UPPER_EDGE_REJECTION,UPPER_EDGE_BREAKOUT")
        assertThat(defaultConfig.entryArchetypePolicyEnabled).isFalse()
        assertThat(defaultConfig.entryArchetypePolicyLiveEnforcementEnabled).isFalse()

        val overriddenConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "ENTRY_CONFIDENCE_V2_LIVE_GATE_ENABLED" to "true",
                            "ENTRY_CONFIDENCE_V2_LIVE_GATE_MIN_BAND" to "STRONG",
                            "ENTRY_ARCHETYPE_POLICY_ENABLED" to "true",
                            "ENTRY_ARCHETYPE_POLICY_LIVE_ENFORCEMENT_ENABLED" to "true",
                        )
                },
            ).load()

        assertThat(overriddenConfig.entryConfidenceV2LiveGateEnabled).isTrue()
        assertThat(overriddenConfig.entryConfidenceV2LiveGateMinBand).isEqualTo("STRONG")
        assertThat(overriddenConfig.entryArchetypePolicyEnabled).isTrue()
        assertThat(overriddenConfig.entryArchetypePolicyLiveEnforcementEnabled).isTrue()

        val v3ModeConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "EC_V2_GATE" to "true",
                            "EC_V2_MIN" to "V3_CLEAN_ONLY",
                        )
                },
            ).load()

        assertThat(v3ModeConfig.entryConfidenceV2LiveGateEnabled).isTrue()
        assertThat(v3ModeConfig.entryConfidenceV2LiveGateMinBand).isEqualTo("V3_CLEAN_ONLY")

        val compactAliasConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "EC_V2_GATE" to "true",
                            "EC_V2_MIN" to "STRONG",
                            "EC_RN_BUY" to "true",
                            "EC_V2_RANGE_NEUTRAL_BUY_CONTEXT" to "LOWER_EDGE_STABILIZING",
                            "EC_RN_SELL" to "true",
                            "EC_V2_RANGE_NEUTRAL_SELL_CONTEXTS" to "UPPER_EDGE_REJECTION,UPPER_EDGE_BREAKOUT",
                        )
                },
            ).load()

        assertThat(compactAliasConfig.entryConfidenceV2LiveGateEnabled).isTrue()
        assertThat(compactAliasConfig.entryConfidenceV2LiveGateMinBand).isEqualTo("STRONG")
        assertThat(compactAliasConfig.entryConfidenceV2RangeNeutralBuyExperimentEnabled).isTrue()
        assertThat(compactAliasConfig.entryConfidenceV2RangeNeutralBuyAllowedContext)
            .isEqualTo("LOWER_EDGE_STABILIZING")
        assertThat(compactAliasConfig.entryConfidenceV2RangeNeutralSellExperimentEnabled).isTrue()
        assertThat(compactAliasConfig.entryConfidenceV2RangeNeutralSellAllowedContexts)
            .isEqualTo("UPPER_EDGE_REJECTION,UPPER_EDGE_BREAKOUT")
    }

    @Test
    fun `loads context-aware futures initial stop defaults and overrides from environment`() {
        val defaultConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = { baseEnvironment() },
            ).loadFuturesInitialStopConfig()

        assertThat(defaultConfig.enabled).isFalse()
        assertThat(defaultConfig.rangeNeutralLowerEdgeBuyStopLossPercent).isEqualTo(0.8)
        assertThat(defaultConfig.rangeDriftReversalStopLossPercent).isEqualTo(0.75)
        assertThat(defaultConfig.rangeDriftContinuationStopLossPercent).isEqualTo(0.9)
        assertThat(defaultConfig.ethBullishDriftBuyWeakFollowThroughProbationStopLossPercent).isEqualTo(0.6)

        val overriddenConfig =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "FUTURES_CONTEXT_INITIAL_STOP_ENABLED" to "true",
                            "FUTURES_RANGE_NEUTRAL_LOWER_EDGE_BUY_STOP_LOSS_PERCENT" to "0.75",
                            "FUTURES_RANGE_DRIFT_REVERSAL_STOP_LOSS_PERCENT" to "0.85",
                            "FUTURES_RANGE_DRIFT_CONTINUATION_STOP_LOSS_PERCENT" to "0.95",
                            "FUTURES_ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION_STOP_LOSS_PERCENT" to
                                "0.55",
                        )
                },
            ).loadFuturesInitialStopConfig()

        assertThat(overriddenConfig.enabled).isTrue()
        assertThat(overriddenConfig.rangeNeutralLowerEdgeBuyStopLossPercent).isEqualTo(0.75)
        assertThat(overriddenConfig.rangeDriftReversalStopLossPercent).isEqualTo(0.85)
        assertThat(overriddenConfig.rangeDriftContinuationStopLossPercent).isEqualTo(0.95)
        assertThat(overriddenConfig.ethBullishDriftBuyWeakFollowThroughProbationStopLossPercent).isEqualTo(0.55)
    }

    @Test
    fun `loads C02 paper canary switch from environment`() {
        val config =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "STRATEGY_ROUTER_ENABLED" to "true",
                            "TREND_CAMPAIGN_ENABLED" to "true",
                            "STRATEGY_VERSION" to "C02",
                            "EXPERIMENT_NAME" to "trend-campaign-c02",
                            "EXECUTION_MODE" to "PAPER",
                            "TRADING_ENABLED" to "false",
                            "KILL_SWITCH_ENABLED" to "true",
                            "TREND_CAMPAIGN_MIN_TREND_UP_CANDLES" to "6",
                            "TREND_CAMPAIGN_RETENTION_ENABLED" to "true",
                        )
                },
            ).load()

        assertThat(config.strategyRouterEnabled).isTrue()
        assertThat(config.trendCampaignEnabled).isTrue()
        assertThat(config.strategyVersion).isEqualTo("C02")
        assertThat(config.experimentName).isEqualTo("trend-campaign-c02")
        assertThat(config.executionMode).isEqualTo("PAPER")
        assertThat(config.tradingEnabled).isFalse()
        assertThat(config.killSwitchEnabled).isTrue()
        assertThat(config.trendCampaignMinTrendUpCandles).isEqualTo(6)
        assertThat(config.trendCampaignRetentionEnabled).isTrue()
    }

    @Test
    fun `loads coinbase credentials from environment`() {
        val config =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "COINBASE_API_KEY" to "coinbase-key",
                            "COINBASE_API_SECRET" to "coinbase-secret",
                        )
                },
            ).load()

        assertThat(config.coinbaseApiKey).isEqualTo("coinbase-key")
        assertThat(config.coinbaseApiSecret).isEqualTo("coinbase-secret")
    }

    @Test
    fun `loads futures TP-SL defaults and overrides from environment`() {
        val defaultLoader =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = { baseEnvironment() },
            )
        val defaultConfig = defaultLoader.loadFuturesTpSlConfig()
        assertThat(defaultConfig.enabled).isFalse()
        assertThat(defaultConfig.mode).isEqualTo(FuturesTpSlMode.PARTIAL_TP)
        assertThat(defaultConfig.tp1TriggerPercent).isEqualTo(0.6)
        assertThat(defaultConfig.partialTpFractionPercent).isEqualTo(40.0)
        assertThat(defaultConfig.breakEvenActivationOffsetPercent).isEqualTo(0.2)
        assertThat(defaultConfig.preTp1ProfitLockEnabled).isFalse()
        assertThat(defaultConfig.preTp1ProfitLockTriggerPercent).isEqualTo(0.6)
        assertThat(defaultConfig.preTp1ProfitLockStopOffsetPercent).isEqualTo(0.08)
        assertThat(defaultConfig.rangeNeutralPreTp1ProfitLockEnabled).isFalse()
        assertThat(defaultConfig.rangeNeutralPreTp1ProfitLockTriggerPercent).isEqualTo(0.35)
        assertThat(defaultConfig.rangeDriftContinuationPreTp1ProfitLockEnabled).isFalse()
        assertThat(defaultConfig.rangeDriftContinuationPreTp1ProfitLockTriggerPercent).isEqualTo(0.40)
        assertThat(defaultConfig.rangeDriftReversalPreTp1ProfitLockEnabled).isFalse()
        assertThat(defaultConfig.rangeDriftReversalPreTp1ProfitLockTriggerPercent).isEqualTo(0.40)
        assertThat(defaultConfig.rangeDriftPreRunnerProfitLockEnabled).isFalse()
        assertThat(defaultConfig.rangeDriftPreRunnerProfitLockTriggerPercent).isEqualTo(0.75)
        assertThat(defaultConfig.rangeDriftPreRunnerProfitLockStopPercent).isEqualTo(0.25)
        assertThat(defaultLoader.loadFuturesAllowShortFromFlat()).isFalse()

        val overriddenLoader =
            ConfigLoader(
                configFile = Path.of("unused-config.json"),
                environmentProvider = {
                    baseEnvironment() +
                        mapOf(
                            "FUTURES_TPSL_ENABLED" to "true",
                            "FUTURES_TPSL_MODE" to "RUNNER_ONLY",
                            "FUTURES_TPSL_TP1_TRIGGER_PERCENT" to "0.7",
                            "FUTURES_TPSL_PARTIAL_TP_FRACTION_PERCENT" to "35.0",
                            "FUTURES_TPSL_BREAK_EVEN_ACTIVATION_OFFSET_PERCENT" to "0.25",
                            "FUTURES_TPSL_PROFIT_LOCK_STOP_PERCENT" to "0.08",
                            "TPSL_PRE_LOCK" to "true",
                            "FUTURES_TPSL_PRE_TP1_TRIGGER_PERCENT" to "0.55",
                            "FUTURES_TPSL_PRE_TP1_STOP_OFFSET_PERCENT" to "0.02",
                            "TPSL_RN_LOCK" to "true",
                            "TPSL_RN_LOCK_TRIG" to "0.33",
                            "FUTURES_TPSL_RANGE_DRIFT_CONTINUATION_PRE_TP1_LOCK_ENABLED" to "true",
                            "FUTURES_TPSL_RANGE_DRIFT_CONTINUATION_PRE_TP1_LOCK_TRIGGER_PERCENT" to "0.41",
                            "FUTURES_TPSL_RANGE_DRIFT_REVERSAL_PRE_TP1_LOCK_ENABLED" to "true",
                            "FUTURES_TPSL_RANGE_DRIFT_REVERSAL_PRE_TP1_LOCK_TRIGGER_PERCENT" to "0.34",
                            "FUTURES_TPSL_RANGE_DRIFT_PRE_RUNNER_LOCK_ENABLED" to "true",
                            "FUTURES_TPSL_RANGE_DRIFT_PRE_RUNNER_LOCK_TRIGGER_PERCENT" to "0.76",
                            "FUTURES_TPSL_RANGE_DRIFT_PRE_RUNNER_LOCK_STOP_PERCENT" to "0.26",
                            "FUTURES_TPSL_TRAILING_ENABLED_IN_RANGE" to "true",
                            "TPSL_SYNC_STOPS" to "true",
                            "FUT_ALLOW_SHORT" to "true",
                        )
                },
            )
        val overriddenConfig = overriddenLoader.loadFuturesTpSlConfig()
        val overriddenShortFromFlat = overriddenLoader.loadFuturesAllowShortFromFlat()

        assertThat(overriddenConfig.enabled).isTrue()
        assertThat(overriddenConfig.mode).isEqualTo(FuturesTpSlMode.RUNNER_ONLY)
        assertThat(overriddenConfig.tp1TriggerPercent).isEqualTo(0.7)
        assertThat(overriddenConfig.partialTpFractionPercent).isEqualTo(35.0)
        assertThat(overriddenConfig.breakEvenActivationOffsetPercent).isEqualTo(0.25)
        assertThat(overriddenConfig.profitLockStopPercent).isEqualTo(0.08)
        assertThat(overriddenConfig.preTp1ProfitLockEnabled).isTrue()
        assertThat(overriddenConfig.preTp1ProfitLockTriggerPercent).isEqualTo(0.55)
        assertThat(overriddenConfig.preTp1ProfitLockStopOffsetPercent).isEqualTo(0.02)
        assertThat(overriddenConfig.rangeNeutralPreTp1ProfitLockEnabled).isTrue()
        assertThat(overriddenConfig.rangeNeutralPreTp1ProfitLockTriggerPercent).isEqualTo(0.33)
        assertThat(overriddenConfig.rangeDriftContinuationPreTp1ProfitLockEnabled).isTrue()
        assertThat(overriddenConfig.rangeDriftContinuationPreTp1ProfitLockTriggerPercent).isEqualTo(0.41)
        assertThat(overriddenConfig.rangeDriftReversalPreTp1ProfitLockEnabled).isTrue()
        assertThat(overriddenConfig.rangeDriftReversalPreTp1ProfitLockTriggerPercent).isEqualTo(0.34)
        assertThat(overriddenConfig.rangeDriftPreRunnerProfitLockEnabled).isTrue()
        assertThat(overriddenConfig.rangeDriftPreRunnerProfitLockTriggerPercent).isEqualTo(0.76)
        assertThat(overriddenConfig.rangeDriftPreRunnerProfitLockStopPercent).isEqualTo(0.26)
        assertThat(overriddenConfig.trailingEnabledInRange).isTrue()
        assertThat(overriddenConfig.syncStopOrdersEnabled).isTrue()
        assertThat(overriddenShortFromFlat).isTrue()
    }

    private fun baseEnvironment(): Map<String, String> =
        mapOf(
            "SYMBOL" to "BTCEUR",
            "INTERVAL" to "15m",
            "CANDLE_LIMIT" to "100",
            "VOLATILITY_THRESHOLD_PERCENT" to "3.0",
            "TRADE_ALLOCATION_PERCENT" to "20.0",
            "INITIAL_EUR_BALANCE" to "1000.0",
            "PERSISTENCE_MODE" to "LOCAL",
            "MAX_BTC_EXPOSURE_PERCENT" to "50.0",
            "BUY_COOLDOWN_MINUTES" to "60",
        )
}
