package com.banjii.bot.bot.track

import com.banjii.bot.config.AppConfig
import com.banjii.bot.execution.futures.FuturesLiveExecutionService
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.FuturesLifecycleState
import com.banjii.bot.risk.RangeBias
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class OppositeCloseEligibilityEvaluatorTest {
    @Test
    fun `defer close when confidence is strong and feature enabled`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    marketRegime = MarketRegime.TREND_UP,
                    volatilityPercent = 1.0,
                    lifecycleState = baseLifecycleState(),
                    config = baseConfig().copy(participationConfidenceEnabled = true),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.DEFER_CLOSE)
        assertThat(outcome.reason).isEqualTo(OppositeCloseEligibilityEvaluator.Reason.CONFIDENCE_STRONG_DEFER)
        assertThat(outcome.confidence).isNotNull
        assertThat(outcome.confidence?.reasons).contains(
            ParticipationConfidenceEvaluator.ReasonCode.REGIME_ALIGNED_TREND,
            ParticipationConfidenceEvaluator.ReasonCode.VOLATILITY_CLEAN,
        )
    }

    @Test
    fun `allow close when confidence collapses and persistence is satisfied`() {
        val now = Instant.parse("2026-05-30T12:00:00Z")
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    marketRegime = MarketRegime.HIGH_VOLATILITY,
                    volatilityPercent = 7.0,
                    lifecycleState = baseLifecycleState(),
                    latestPrice = 68000.0,
                    now = now,
                    trackRecords =
                        listOf(
                            decisionRecord("WOULD_SELL", "2026-05-30T11:59:00Z"),
                        ),
                    config =
                        baseConfig().copy(
                            participationConfidenceEnabled = true,
                            participationConfidenceSoftCollapseScore = 45.0,
                            participationConfidenceCollapsePersistenceCycles = 2,
                        ),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.ALLOW_CLOSE)
        assertThat(outcome.reason).isEqualTo(OppositeCloseEligibilityEvaluator.Reason.CONFIDENCE_COLLAPSE_ALLOWED)
        assertThat(outcome.confidence?.band).isEqualTo(ParticipationConfidenceEvaluator.Band.COLLAPSE)
        assertThat(outcome.confidence?.reasons).contains(
            ParticipationConfidenceEvaluator.ReasonCode.REGIME_HIGH_VOL_DEFENSIVE,
            ParticipationConfidenceEvaluator.ReasonCode.VOLATILITY_STRESSED,
        )
    }

    @Test
    fun `defer close when confidence collapses but persistence is not satisfied`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    marketRegime = MarketRegime.HIGH_VOLATILITY,
                    volatilityPercent = 7.0,
                    lifecycleState = baseLifecycleState(),
                    latestPrice = 68000.0,
                    trackRecords = emptyList(),
                    config =
                        baseConfig().copy(
                            participationConfidenceEnabled = true,
                            participationConfidenceSoftCollapseScore = 45.0,
                            participationConfidenceCollapsePersistenceCycles = 3,
                        ),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.DEFER_CLOSE)
        assertThat(outcome.reason).isEqualTo(OppositeCloseEligibilityEvaluator.Reason.CONFIDENCE_COLLAPSE_PENDING_PERSISTENCE)
    }

    @Test
    fun `recognizes opposite position when config symbol and venue symbol differ by format`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                OppositeCloseEligibilityEvaluator.EvaluateInput(
                    executionIntent = com.banjii.bot.model.FuturesExecutionIntent.NORMAL_ENTRY,
                    signal = TradeSignal.WOULD_SELL,
                    symbol = "BTCEUR",
                    snapshot =
                        FuturesLiveExecutionService.AccountSnapshot(
                            totalWalletBalance = 100.0,
                            availableBalance = 90.0,
                            positions =
                                listOf(
                                    FuturesLiveExecutionService.PositionSnapshot(
                                        symbol = "BTC-PERP-INTX",
                                        positionAmt = 0.0002,
                                        entryPrice = 70000.0,
                                        unrealizedPnl = 0.0,
                                        leverage = 1,
                                    ),
                                ),
                        ),
                    lifecycleState = baseLifecycleState(),
                    marketRegime = MarketRegime.TREND_UP,
                    indicators =
                        MarketIndicators(
                            sma20 = 70000.0,
                            volatilityPercent = 1.0,
                            recentHigh = 71000.0,
                            recentLow = 69000.0,
                        ),
                    trackRecords = emptyList(),
                    latestPrice = 70000.0,
                    config = baseConfig().copy(symbol = "BTCEUR"),
                    now = Instant.parse("2026-05-30T12:00:00Z"),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.DEFER_CLOSE)
        assertThat(outcome.reason).isNotEqualTo(OppositeCloseEligibilityEvaluator.Reason.NOT_OPPOSITE_SIGNAL)
    }

    @Test
    fun `defers post tp1 runner close while profit lock is not active`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    marketRegime = MarketRegime.RANGE,
                    volatilityPercent = 1.0,
                    lifecycleState = baseLifecycleState().copy(partialTpTaken = true, stopMovedToProfitLock = false),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.DEFER_CLOSE)
        assertThat(outcome.reason)
            .isEqualTo(OppositeCloseEligibilityEvaluator.Reason.POST_TP1_RUNNER_AWAITING_PROFIT_LOCK)
    }

    @Test
    fun `allows post tp1 runner close after profit lock is active`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    marketRegime = MarketRegime.TREND_UP,
                    volatilityPercent = 1.0,
                    lifecycleState =
                        baseLifecycleState().copy(
                            entryRegime = MarketRegime.TREND_UP.name,
                            partialTpTaken = true,
                            stopMovedToProfitLock = true,
                        ),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.ALLOW_CLOSE)
        assertThat(outcome.reason).isEqualTo(OppositeCloseEligibilityEvaluator.Reason.LIFECYCLE_PROGRESS_REACHED)
    }

    @Test
    fun `allows post tp1 runner close when confidence collapses and persistence is satisfied`() {
        val now = Instant.parse("2026-05-30T12:00:00Z")
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    marketRegime = MarketRegime.HIGH_VOLATILITY,
                    volatilityPercent = 7.0,
                    lifecycleState = baseLifecycleState().copy(partialTpTaken = true, stopMovedToProfitLock = false),
                    latestPrice = 68000.0,
                    now = now,
                    trackRecords =
                        listOf(
                            decisionRecord("WOULD_SELL", "2026-05-30T11:59:00Z"),
                        ),
                    config =
                        baseConfig().copy(
                            participationConfidenceEnabled = true,
                            participationConfidenceSoftCollapseScore = 45.0,
                            participationConfidenceCollapsePersistenceCycles = 2,
                        ),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.ALLOW_CLOSE)
        assertThat(outcome.reason).isEqualTo(OppositeCloseEligibilityEvaluator.Reason.CONFIDENCE_COLLAPSE_ALLOWED)
    }

    @Test
    fun `allows bullish drift range short tactical close after tp1 on ordinary buy signal`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    positionAmt = -0.0002,
                    marketRegime = MarketRegime.RANGE,
                    volatilityPercent = 1.0,
                    lifecycleState =
                        baseLifecycleState()
                            .copy(
                                side = "SHORT",
                                entryRegime = MarketRegime.RANGE.name,
                                entryRangeBias = RangeBias.RANGE_BULLISH_DRIFT.name,
                                tp1Reached = true,
                                partialTpTaken = false,
                                stopMovedToProfitLock = false,
                            ),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.ALLOW_CLOSE)
        assertThat(outcome.reason)
            .isEqualTo(OppositeCloseEligibilityEvaluator.Reason.RANGE_SELL_TACTICAL_EXIT_AFTER_TP1)
    }

    @Test
    fun `allows legacy range short tactical close after tp1 when entry range bias is missing`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    positionAmt = -0.0002,
                    marketRegime = MarketRegime.RANGE,
                    volatilityPercent = 1.0,
                    lifecycleState =
                        baseLifecycleState()
                            .copy(
                                side = "SHORT",
                                entryRegime = MarketRegime.RANGE.name,
                                entryRangeBias = null,
                                tp1Reached = true,
                                stopMovedToProfitLock = false,
                            ),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.ALLOW_CLOSE)
        assertThat(outcome.reason)
            .isEqualTo(OppositeCloseEligibilityEvaluator.Reason.RANGE_SELL_TACTICAL_EXIT_AFTER_TP1)
    }

    @Test
    fun `allows bullish drift range short tactical close after runner protection`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    positionAmt = -0.0002,
                    marketRegime = MarketRegime.RANGE,
                    volatilityPercent = 1.0,
                    lifecycleState =
                        baseLifecycleState()
                            .copy(
                                side = "SHORT",
                                entryRegime = MarketRegime.RANGE.name,
                                entryRangeBias = RangeBias.RANGE_BULLISH_DRIFT.name,
                                tp1Reached = false,
                                partialTpTaken = false,
                                partialTpSkippedSmallPosition = false,
                                runnerProtectionActivated = true,
                                stopMovedToProfitLock = false,
                            ),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.ALLOW_CLOSE)
        assertThat(outcome.reason)
            .isEqualTo(OppositeCloseEligibilityEvaluator.Reason.RANGE_SELL_TACTICAL_EXIT_AFTER_TP1)
    }

    @Test
    fun `does not use range short tactical close for bearish drift entry range bias`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    positionAmt = -0.0002,
                    marketRegime = MarketRegime.RANGE,
                    volatilityPercent = 1.0,
                    lifecycleState =
                        baseLifecycleState()
                            .copy(
                                side = "SHORT",
                                entryRegime = MarketRegime.RANGE.name,
                                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                                tp1Reached = true,
                                stopMovedToProfitLock = false,
                            ),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.DEFER_CLOSE)
        assertThat(outcome.reason)
            .isEqualTo(OppositeCloseEligibilityEvaluator.Reason.PROTECTED_RANGE_RUNNER_TRAILING_GOVERNS)
    }

    @Test
    fun `does not use range short tactical close for neutral entry range bias`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    positionAmt = -0.0002,
                    marketRegime = MarketRegime.RANGE,
                    volatilityPercent = 1.0,
                    lifecycleState =
                        baseLifecycleState()
                            .copy(
                                side = "SHORT",
                                entryRegime = MarketRegime.RANGE.name,
                                entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                                tp1Reached = true,
                                stopMovedToProfitLock = false,
                            ),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.DEFER_CLOSE)
        assertThat(outcome.reason)
            .isEqualTo(OppositeCloseEligibilityEvaluator.Reason.PROTECTED_RANGE_RUNNER_TRAILING_GOVERNS)
    }

    @Test
    fun `defers protected bearish drift range short opposite close so trailing governs`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    positionAmt = -0.0002,
                    marketRegime = MarketRegime.RANGE,
                    volatilityPercent = 1.0,
                    lifecycleState =
                        baseLifecycleState()
                            .copy(
                                side = "SHORT",
                                entryRegime = MarketRegime.RANGE.name,
                                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                                runnerProtectionActivated = true,
                                stopMovedToProfitLock = true,
                            ),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.DEFER_CLOSE)
        assertThat(outcome.reason)
            .isEqualTo(OppositeCloseEligibilityEvaluator.Reason.PROTECTED_RANGE_RUNNER_TRAILING_GOVERNS)
    }

    @Test
    fun `defers protected range long opposite close so trailing governs`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_SELL,
                    positionAmt = 0.0002,
                    marketRegime = MarketRegime.RANGE,
                    volatilityPercent = 1.0,
                    lifecycleState =
                        baseLifecycleState()
                            .copy(
                                side = "LONG",
                                entryRegime = MarketRegime.RANGE.name,
                                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                                runnerProtectionActivated = true,
                                stopMovedToProfitLock = true,
                            ),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.DEFER_CLOSE)
        assertThat(outcome.reason)
            .isEqualTo(OppositeCloseEligibilityEvaluator.Reason.PROTECTED_RANGE_RUNNER_TRAILING_GOVERNS)
    }

    @Test
    fun `does not use range short tactical close before tp1`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    positionAmt = -0.0002,
                    marketRegime = MarketRegime.RANGE,
                    volatilityPercent = 1.0,
                    lifecycleState =
                        baseLifecycleState()
                            .copy(
                                side = "SHORT",
                                entryRegime = MarketRegime.RANGE.name,
                                entryRangeBias = RangeBias.RANGE_BULLISH_DRIFT.name,
                                tp1Reached = false,
                                stopMovedToProfitLock = false,
                            ),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.DEFER_CLOSE)
        assertThat(outcome.reason)
            .isEqualTo(OppositeCloseEligibilityEvaluator.Reason.AWAITING_LIFECYCLE_OR_DETERIORATION)
    }

    @Test
    fun `does not use range short tactical close for trend down entry`() {
        val outcome =
            OppositeCloseEligibilityEvaluator.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    positionAmt = -0.0002,
                    marketRegime = MarketRegime.RANGE,
                    volatilityPercent = 1.0,
                    lifecycleState =
                        baseLifecycleState()
                            .copy(
                                side = "SHORT",
                                entryRegime = MarketRegime.TREND_DOWN.name,
                                tp1Reached = true,
                                stopMovedToProfitLock = false,
                            ),
                ),
            )

        assertThat(outcome.decision).isEqualTo(OppositeCloseEligibilityEvaluator.Decision.DEFER_CLOSE)
        assertThat(outcome.reason)
            .isEqualTo(OppositeCloseEligibilityEvaluator.Reason.AWAITING_LIFECYCLE_OR_DETERIORATION)
    }

    private fun baseInput(
        signal: TradeSignal = TradeSignal.WOULD_SELL,
        positionAmt: Double = 0.0002,
        marketRegime: MarketRegime,
        volatilityPercent: Double,
        lifecycleState: FuturesLifecycleState?,
        now: Instant = Instant.parse("2026-05-30T12:00:00Z"),
        trackRecords: List<com.banjii.bot.model.DecisionRecord> = emptyList(),
        latestPrice: Double = 70000.0,
        config: AppConfig = baseConfig(),
    ): OppositeCloseEligibilityEvaluator.EvaluateInput =
        OppositeCloseEligibilityEvaluator.EvaluateInput(
            executionIntent = com.banjii.bot.model.FuturesExecutionIntent.NORMAL_ENTRY,
            signal = signal,
            symbol = "BTC-USD",
            snapshot =
                FuturesLiveExecutionService.AccountSnapshot(
                    totalWalletBalance = 100.0,
                    availableBalance = 90.0,
                    positions =
                        listOf(
                            FuturesLiveExecutionService.PositionSnapshot(
                                symbol = "BTC-USD",
                                positionAmt = positionAmt,
                                entryPrice = 70000.0,
                                unrealizedPnl = 0.0,
                                leverage = 1,
                            ),
                        ),
                ),
            lifecycleState = lifecycleState,
            marketRegime = marketRegime,
            indicators =
                MarketIndicators(
                    sma20 = 70000.0,
                    volatilityPercent = volatilityPercent,
                    recentHigh = 71000.0,
                    recentLow = 69000.0,
                ),
            latestPrice = latestPrice,
            trackRecords = trackRecords,
            config = config,
            now = now,
        )

    private fun baseConfig(): AppConfig =
        AppConfig(
            symbol = "BTC-USD",
            interval = "15m",
            candleLimit = 100,
            volatilityThresholdPercent = 3.0,
            tradeAllocationPercent = 20.0,
            initialEurBalance = 1000.0,
            persistenceMode = "LOCAL",
        )

    private fun baseLifecycleState(): FuturesLifecycleState =
        FuturesLifecycleState(
            trackId = "track",
            symbol = "BTC-USD",
            side = "LONG",
            entryPrice = 70000.0,
            quantity = 0.0002,
            partialTpTaken = false,
            stopMovedToProfitLock = false,
            bestFavorablePrice = 70000.0,
            suggestedStopPrice = null,
            lastTpSlActionAt = null,
            openedAt = Instant.parse("2026-05-30T11:30:00Z"),
            updatedAt = Instant.parse("2026-05-30T11:59:00Z"),
        )

    private fun decisionRecord(
        signal: String,
        timestamp: String,
    ): com.banjii.bot.model.DecisionRecord =
        com.banjii.bot.model.DecisionRecord(
            timestamp = timestamp,
            symbol = "BTC-USD",
            latestPrice = 70000.0,
            sma20 = 70000.0,
            volatilityPercent = 4.0,
            recentHigh = 71000.0,
            recentLow = 69000.0,
            marketRegime = MarketRegime.HIGH_VOLATILITY.name,
            tradeSignal = signal,
            riskApproved = true,
            riskReason = "ok",
            eurBalance = 1000.0,
            btcBalance = 0.0,
            portfolioValue = 1000.0,
            pnl = 0.0,
        )
}
