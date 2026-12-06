package com.banjii.bot.bot.track

import com.banjii.bot.config.AppConfig
import com.banjii.bot.config.TradingCostConfig
import com.banjii.bot.execution.futures.DisabledFuturesLiveExecutionService
import com.banjii.bot.model.Candle
import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.EntryConfidenceShadowEvent
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.FuturesExecutionApproval
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.PortfolioKey
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.DecisionRepository
import com.banjii.bot.persistence.EntryConfidenceShadowEventRepository
import com.banjii.bot.persistence.FuturesLifecycleState
import com.banjii.bot.persistence.FuturesLifecycleStateRepository
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.PortfolioRepository
import com.banjii.bot.persistence.ReconciliationBaseline
import com.banjii.bot.persistence.ReconciliationBaselineRepository
import com.banjii.bot.portfolio.PaperPortfolioService
import com.banjii.bot.research.RangeNeutralContext
import com.banjii.bot.research.RangeNeutralContextTelemetry
import com.banjii.bot.risk.RangeBias
import com.banjii.bot.risk.RiskEngine
import com.banjii.bot.strategy.core.StrategyEngine
import com.banjii.bot.strategy.core.StrategyRouter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import com.banjii.bot.bot.track.RangeNeutralLowerEdgeBuyConfirmationEvaluator.Outcome as RnleOutcome

class EntryConfidenceShadowRecorderTest {
    @Test
    fun `enabled persistence saves compact event`() {
        val repository = CapturingRepository()
        val recorder = EntryConfidenceShadowRecorder(repository = repository, ttl = Duration.ofDays(1))

        recorder.record(recordRequest(persistEnabled = true))

        val event = repository.saved.single()
        assertThat(event.trackId).isEqualTo("BTCEUR#FUTURES_LIVE")
        assertThat(event.signal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(event.band).isEqualTo("STRONG")
        assertThat(event.v1Band).isEqualTo("NEUTRAL")
        assertThat(event.v1BandDisagreesWithV0).isTrue()
        assertThat(event.v1DowngradedV0Strong).isTrue()
        assertThat(event.v1Reasons).contains("BUY_STRONG_GATE_FAILED_TREND_STABILITY")
        assertThat(event.v2Score).isNotNull()
        assertThat(event.v2Band).isNotBlank()
        assertThat(event.v2Reasons).contains("BUY_EMERGING_STRUCTURE_CREDIT")
        assertThat(event.v2RangeBias).isEqualTo(RangeBias.RANGE_BEARISH_DRIFT.name)
        assertThat(event.v2PriorDriftPercent).isNotNull
        assertThat(event.v2ShortDriftPercent).isNotNull
        assertThat(event.v3Score).isNotNull()
        assertThat(event.v3Band).isNotBlank()
        assertThat(event.v3Verdict).isNotBlank()
        assertThat(event.v3Reasons).contains("BUY_RANGE_BEARISH_DRIFT_ACTIONABLE")
        assertThat(event.v3SellLooserScore).isEqualTo(event.v3Score)
        assertThat(event.v3SellLooserBand).isEqualTo(event.v3Band)
        assertThat(event.v3SellLooserVerdict).isEqualTo(event.v3Verdict)
        assertThat(event.entryArchetypePolicyId).isEqualTo("BTC_RBD_BUY_EXTRA_CONFIRMATION")
        assertThat(event.entryArchetypePolicyMode).isEqualTo("LIVE_STRICT")
        assertThat(event.entryArchetypePolicyDecision).isEqualTo("BLOCK")
        assertThat(event.entryArchetypePolicyReasons).contains("BTC_RANGE_BEARISH_DRIFT_BUY_CONFIRMED")
        assertThat(event.rangeBearishDriftBuyConfirmationEligible).isTrue()
        assertThat(event.rangeBearishDriftBuyConfirmed).isTrue()
        assertThat(event.rangeBearishDriftBuyConfirmationReasons)
            .contains("CONFIRMED_REVERSAL_BEHAVIOR")
        assertThat(event.rangeBearishDriftBuyDistanceToRecentLowPercent).isNotNull()
        assertThat(event.rangeBearishDriftBuyShortDriftPercent).isEqualTo(0.24)
        assertThat(event.riskApproved).isFalse()
        assertThat(event.riskReason).isEqualTo("Trend stability guard blocked buy")
        assertThat(event.trendStabilityScore).isEqualTo(67.0)
        assertThat(event.trendContextPriorDriftPercent).isNotNull
        assertThat(event.trendContextShortDriftPercent).isNotNull
        assertThat(event.trendContextSmaDistancePercent).isEqualTo(0.0)
        assertThat(event.trendContextPullbackDepthPercent).isNull()
        assertThat(event.trendContextAgeCandles).isNull()
        assertThat(event.buyTrendStabilityShadowMinScore).isEqualTo(65.0)
        assertThat(event.buyTrendStabilityShadowWouldPass).isTrue()
        assertThat(event.buyTrendStabilityShadowAddedApprovalCandidate).isTrue()
        assertThat(event.entryApprovedForSubmission).isFalse()
        assertThat(event.expiresAt).isEqualTo(Instant.parse(TIMESTAMP).plus(Duration.ofDays(1)).epochSecond)
    }

    @Test
    fun `disabled persistence skips save`() {
        val repository = CapturingRepository()
        val recorder = EntryConfidenceShadowRecorder(repository = repository)

        recorder.record(recordRequest(persistEnabled = false))

        assertThat(repository.saved).isEmpty()
    }

    @Test
    fun `neutral range candidate records neutral context telemetry`() {
        val repository = CapturingRepository()
        val recorder = EntryConfidenceShadowRecorder(repository = repository, ttl = Duration.ofDays(1))

        recorder.record(recordRequest(persistEnabled = true, rangeBias = RangeBias.RANGE_NEUTRAL))

        val event = repository.saved.single()
        assertThat(event.rangeNeutralContext).isEqualTo("LOWER_EDGE_STABILIZING")
        assertThat(event.rangeNeutralDriftPercent).isNotNull()
        assertThat(event.rangeNeutralRedCandleCount).isEqualTo(0)
        assertThat(event.rangeNeutralGreenCandleCount).isEqualTo(0)
        assertThat(event.rangeNeutralVolumeExpansionRatio).isNotNull()
        assertThat(event.rangeNeutralRangePositionPercent).isEqualTo(10.0)
        assertThat(event.rangeNeutralLowerEdgeBuyConfirmationEligible).isTrue()
        assertThat(event.rangeNeutralLowerEdgeBuyConfirmed).isTrue()
        assertThat(event.rangeNeutralLowerEdgeBuyConfirmationReasons)
            .contains("CONFIRMED_RECOVERY_BEHAVIOR")
        assertThat(event.rangeNeutralLowerEdgeBuyDistanceToRecentLowPercent).isEqualTo(0.35)
        assertThat(event.rangeNeutralLowerEdgeBuyShortDriftPercent).isEqualTo(0.24)
        assertThat(event.rangeNeutralLowerEdgeBuyDriftPercent).isEqualTo(-0.05)
        assertThat(event.rangeNeutralLowerEdgeBuyRangePositionPercent).isEqualTo(10.0)
    }

    @Test
    fun `repository failure does not escape recorder`() {
        val recorder =
            EntryConfidenceShadowRecorder(
                repository =
                    object : EntryConfidenceShadowEventRepository {
                        override fun save(event: EntryConfidenceShadowEvent) {
                            error("boom")
                        }
                    },
            )

        recorder.record(recordRequest(persistEnabled = true))
    }

    private fun recordRequest(
        persistEnabled: Boolean,
        rangeBias: RangeBias = RangeBias.RANGE_BEARISH_DRIFT,
    ): EntryConfidenceShadowRecorder.RecordRequest {
        val outcome =
            EntryConfidenceEvaluator.evaluate(
                EntryConfidenceEvaluator.Input(
                    signal = TradeSignal.WOULD_BUY,
                    marketRegime = MarketRegime.RANGE,
                    indicators = indicators(),
                    latestPrice = 67_100.0,
                    volatilityThresholdPercent = 3.0,
                ),
            )
        val v1Outcome =
            EntryConfidenceV1Evaluator.evaluate(
                EntryConfidenceV1Evaluator.Input(
                    signal = TradeSignal.WOULD_BUY,
                    v0Outcome = outcome,
                    trendStabilityScore = 67.0,
                    trendStabilityMinScore = 70.0,
                ),
            )
        val v2Outcome =
            EntryConfidenceV2Evaluator.evaluate(
                EntryConfidenceV2Evaluator.Input(
                    signal = TradeSignal.WOULD_BUY,
                    marketRegime = MarketRegime.RANGE,
                    rangeBias = rangeBias,
                    v1Outcome = v1Outcome,
                    trendStabilityScore = 67.0,
                    priorDriftPercent = -1.0,
                    shortDriftPercent = -0.2,
                ),
            )
        val v3Outcome =
            EntryConfidenceV3Evaluator.evaluate(
                EntryConfidenceV3Evaluator.Input(
                    signal = TradeSignal.WOULD_BUY,
                    marketRegime = MarketRegime.RANGE,
                    rangeBias = rangeBias,
                    v2Outcome = v2Outcome,
                    priorDriftPercent = -1.0,
                    shortDriftPercent = 0.24,
                ),
            )
        val v3SellLooserOutcome =
            EntryConfidenceV3Evaluator.evaluate(
                input =
                    EntryConfidenceV3Evaluator.Input(
                        signal = TradeSignal.WOULD_BUY,
                        marketRegime = MarketRegime.RANGE,
                        rangeBias = rangeBias,
                        v2Outcome = v2Outcome,
                        priorDriftPercent = -1.0,
                        shortDriftPercent = 0.24,
                    ),
                profile = EntryConfidenceV3Evaluator.Profile.SELL_LOOSER_SHADOW,
            )
        return EntryConfidenceShadowRecorder.RecordRequest(
            executeRequest = executeRequest(persistEnabled = persistEnabled, rangeBias = rangeBias),
            signal = TradeSignal.WOULD_BUY,
            outcome = outcome,
            v1Outcome = v1Outcome,
            v2Outcome = v2Outcome,
            v3Outcome = v3Outcome,
            v3SellLooserOutcome = v3SellLooserOutcome,
            entryArchetypePolicy =
                EntryArchetypePolicyEvaluator.evaluate(
                    EntryArchetypePolicyEvaluator.Input(
                        enabled = true,
                        liveEnforcementEnabled = true,
                        symbol = "BTCEUR",
                        signal = TradeSignal.WOULD_BUY,
                        marketRegime = MarketRegime.RANGE,
                        rangeBias = rangeBias,
                        v2Outcome = v2Outcome,
                        v3Outcome = v3Outcome,
                        v3SellLooserOutcome = v3SellLooserOutcome,
                        rangeBearishDriftBuyConfirmation =
                            RangeBearishDriftBuyConfirmationEvaluator.evaluate(
                                RangeBearishDriftBuyConfirmationEvaluator.Input(
                                    signal = TradeSignal.WOULD_BUY,
                                    marketRegime = MarketRegime.RANGE,
                                    rangeBias = rangeBias,
                                    latestPrice = 67_200.0,
                                    indicators = indicators(),
                                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                                    shortDriftPercent = 0.24,
                                ),
                            ),
                    ),
                ),
            rangeBearishDriftBuyConfirmation =
                RangeBearishDriftBuyConfirmationEvaluator.evaluate(
                    RangeBearishDriftBuyConfirmationEvaluator.Input(
                        signal = TradeSignal.WOULD_BUY,
                        marketRegime = MarketRegime.RANGE,
                        rangeBias = rangeBias,
                        latestPrice = 67_200.0,
                        indicators = indicators(),
                        v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                        shortDriftPercent = 0.24,
                    ),
                ),
            rangeNeutralLowerEdgeBuyConfirmation =
                rangeNeutralLowerEdgeBuyConfirmation(rangeBias = rangeBias),
            riskDecision = RiskDecision(approved = false, reason = "Trend stability guard blocked buy"),
            trendStabilityScore = 67.0,
            executionIntent = FuturesExecutionIntent.NORMAL_ENTRY,
            executionApproval = FuturesExecutionApproval.ENTRY_REJECTED,
            entryApprovedForSubmission = false,
            futuresOrderSubmitted = false,
        )
    }

    private fun rangeNeutralLowerEdgeBuyConfirmation(rangeBias: RangeBias): RnleOutcome? {
        if (rangeBias != RangeBias.RANGE_NEUTRAL) return null
        return RangeNeutralLowerEdgeBuyConfirmationEvaluator.evaluate(
            RangeNeutralLowerEdgeBuyConfirmationEvaluator.Input(
                signal = TradeSignal.WOULD_BUY,
                marketRegime = MarketRegime.RANGE,
                rangeBias = rangeBias,
                rangeNeutralContext =
                    RangeNeutralContextTelemetry(
                        context = RangeNeutralContext.LOWER_EDGE_STABILIZING,
                        driftPercent = -0.05,
                        redCandleCount = 1,
                        greenCandleCount = 2,
                        upperWickPercent = 10.0,
                        lowerWickPercent = 42.0,
                        volumeExpansionRatio = 1.2,
                        distanceToRecentLowPercent = 0.35,
                        distanceToRecentHighPercent = 2.4,
                        rangePositionPercent = 10.0,
                    ),
                shortDriftPercent = 0.24,
            ),
        )
    }

    private fun executeRequest(
        persistEnabled: Boolean,
        rangeBias: RangeBias,
    ): TrackTradeExecutor.ExecuteRequest =
        TrackTradeExecutor.ExecuteRequest(
            request =
                TrackExecutionRequest(
                    track = botTrack,
                    latestPrice = 67_100.0,
                    executionMode = ExecutionMode.FUTURES_LIVE,
                    marketRegime = MarketRegime.RANGE,
                    rangeBias = rangeBias,
                    candles = candles(),
                    indicators = indicators(),
                    currentTimestamp = Instant.parse(TIMESTAMP),
                    config =
                        AppConfig(
                            symbol = "BTCEUR",
                            interval = "15m",
                            candleLimit = 100,
                            volatilityThresholdPercent = 3.0,
                            tradeAllocationPercent = 20.0,
                            initialEurBalance = 1000.0,
                            executionMode = ExecutionMode.FUTURES_LIVE.name,
                            entryConfidenceShadowPersistEnabled = persistEnabled,
                        ),
                    strategyConfig = baseConfig().strategyConfig(),
                    campaignConfig = baseConfig().campaignConfig(),
                ),
            dependencies = dependencies(),
            trackContext =
                TrackContext(
                    trackRecords = emptyList(),
                    cooldownRecords = emptyList(),
                    currentPortfolio = PaperPortfolio(1000.0, 0.0, 1000.0, 67_100.0, 1000.0, 0.0),
                ),
            strategyDecision =
                StrategyDecision(
                    signal = TradeSignal.WOULD_BUY,
                    reason = "buy",
                    lowerZone = 67_000.0,
                    upperZone = 70_000.0,
                    rangePositionPercent = 10.0,
                ),
            riskDecision = RiskDecision(approved = false, reason = "Trend stability guard blocked buy"),
            effectiveTradeAllocationPercent = 20.0,
        )

    private fun dependencies(): TrackRuntimeDependencies =
        TrackRuntimeDependencies(
            tradingCostConfig = TradingCostConfig(0.1, 0.05),
            allSymbolRecords = emptyList(),
            portfolioRepository = NoOpPortfolioRepository,
            orderIntentRepository = NoOpOrderIntentRepository,
            decisionRepository = NoOpDecisionRepository,
            paperPortfolioService = PaperPortfolioService(),
            futuresLiveExecutionService = DisabledFuturesLiveExecutionService(),
            strategyEngine = StrategyEngine(),
            strategyRouter = StrategyRouter(),
            riskEngine = RiskEngine(),
            reconciliationBaselineRepository = NoOpReconciliationBaselineRepository,
            futuresLifecycleStateRepository = NoOpFuturesLifecycleStateRepository,
        )

    private fun indicators(): MarketIndicators =
        MarketIndicators(
            sma20 = 67_100.0,
            volatilityPercent = 1.5,
            recentHigh = 70_000.0,
            recentLow = 67_000.0,
        )

    private fun candles(): List<Candle> {
        val start = Instant.parse("2026-06-13T00:00:00Z")
        return (0..48).map { index ->
            val close = 66_620.0 + (index * 10.0)
            val closeTime = start.plusSeconds(index * FIFTEEN_MINUTES_SECONDS).toEpochMilli()
            Candle(
                openTime = closeTime - FIFTEEN_MINUTES_MILLIS,
                open = BigDecimal.valueOf(close),
                high = BigDecimal.valueOf(close + 5.0),
                low = BigDecimal.valueOf(close - 5.0),
                close = BigDecimal.valueOf(close),
                volume = BigDecimal.ONE,
                closeTime = closeTime,
            )
        }
    }

    private class CapturingRepository : EntryConfidenceShadowEventRepository {
        val saved = mutableListOf<EntryConfidenceShadowEvent>()

        override fun save(event: EntryConfidenceShadowEvent) {
            saved += event
        }
    }

    private fun baseConfig(): AppConfig =
        AppConfig(
            symbol = "BTCEUR",
            interval = "15m",
            candleLimit = 100,
            volatilityThresholdPercent = 3.0,
            tradeAllocationPercent = 20.0,
            initialEurBalance = 1000.0,
        )

    private val botTrack =
        com.banjii.bot.bot.orchestration.BotRunner.StrategyTrack(
            strategyVersion = "C02",
            experimentName = "trend-campaign-c02",
            strategyRouterEnabled = true,
            trendCampaignEnabled = true,
            campaignQualityScoringEnabled = true,
            portfolioKey = PortfolioKey("BTCEUR", "FUTURES_LIVE", "C02", "trend-campaign-c02", "active"),
        )

    private object NoOpPortfolioRepository : PortfolioRepository {
        override fun loadOrCreate(
            initialEurBalance: Double,
            latestPrice: Double,
            portfolioId: String,
        ): PaperPortfolio =
            PaperPortfolio(
                eurBalance = initialEurBalance,
                btcBalance = 0.0,
                initialEurBalance = initialEurBalance,
                lastPrice = latestPrice,
                portfolioValue = initialEurBalance,
                pnl = 0.0,
            )

        override fun save(
            portfolio: PaperPortfolio,
            portfolioId: String,
        ) = Unit
    }

    private object NoOpOrderIntentRepository : OrderIntentRepository {
        override fun save(intent: OrderIntent) = Unit

        override fun findByIntentId(intentId: String): OrderIntent? = null

        override fun findAll(symbol: String): List<OrderIntent> = emptyList()
    }

    private object NoOpDecisionRepository : DecisionRepository {
        override fun save(record: DecisionRecord) = Unit

        override fun findAll(): List<DecisionRecord> = emptyList()

        override fun findAll(symbol: String): List<DecisionRecord> = emptyList()

        override fun findLatestApprovedBuy(symbol: String): DecisionRecord? = null

        override fun findLatestApprovedTrendUpBuy(symbol: String): DecisionRecord? = null

        override fun findLatestApprovedSell(symbol: String): DecisionRecord? = null
    }

    private object NoOpReconciliationBaselineRepository : ReconciliationBaselineRepository {
        override fun load(
            executionMode: ExecutionMode,
            symbol: String,
        ): ReconciliationBaseline? = null

        override fun save(baseline: ReconciliationBaseline) = Unit
    }

    private object NoOpFuturesLifecycleStateRepository : FuturesLifecycleStateRepository {
        override fun load(
            trackId: String,
            symbol: String,
        ): FuturesLifecycleState? = null

        override fun save(state: FuturesLifecycleState) = Unit

        override fun delete(
            trackId: String,
            symbol: String,
        ) = Unit
    }

    private companion object {
        const val TIMESTAMP = "2026-06-03T12:00:00Z"
        const val FIFTEEN_MINUTES_SECONDS = 15L * 60L
        const val FIFTEEN_MINUTES_MILLIS = FIFTEEN_MINUTES_SECONDS * 1000L
    }

    @Test
    fun `approval and actual submission are recorded as separate facts`() {
        // The bug this guards: the persisted flag meant "approved and not capped" while reading as
        // "an order was submitted". The live path silently skips a same-direction entry, so
        // approval must never be taken as evidence a trade happened.
        // See plans/research-method-invalidation-v1.md.
        val repository = CapturingRepository()

        EntryConfidenceShadowRecorder(repository = repository).record(
            recordRequest(persistEnabled = true)
                .copy(entryApprovedForSubmission = true, futuresOrderSubmitted = false),
        )

        val event = repository.saved.single()
        assertThat(event.entryApprovedForSubmission).isTrue()
        assertThat(event.futuresOrderSubmitted).isFalse()
    }

    @Test
    fun `an unknown submission outcome stays null rather than becoming false`() {
        // Rows written before the field existed must stay distinguishable from rows that genuinely
        // did not submit, otherwise historical data silently reads as "no trade".
        val repository = CapturingRepository()

        EntryConfidenceShadowRecorder(repository = repository).record(
            recordRequest(persistEnabled = true).copy(futuresOrderSubmitted = null),
        )

        assertThat(repository.saved.single().futuresOrderSubmitted).isNull()
    }
}
