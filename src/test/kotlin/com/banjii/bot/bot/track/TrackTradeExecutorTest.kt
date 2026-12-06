package com.banjii.bot.bot.track

import com.banjii.bot.bot.orchestration.BotRunner
import com.banjii.bot.config.AppConfig
import com.banjii.bot.config.FuturesTpSlConfig
import com.banjii.bot.config.FuturesTpSlMode
import com.banjii.bot.config.PositionGuardianConfig
import com.banjii.bot.config.TradingCostConfig
import com.banjii.bot.execution.futures.FuturesLiveExecutionService
import com.banjii.bot.model.Candle
import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.EntryConfidenceShadowEvent
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.FuturesExecutionApproval
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.PortfolioKey
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.DecisionRepository
import com.banjii.bot.persistence.EntryConfidenceShadowEventRepository
import com.banjii.bot.persistence.FuturesLifecycleState
import com.banjii.bot.persistence.FuturesLifecycleStateRepository
import com.banjii.bot.persistence.LocalPositionGuardianStateRepository
import com.banjii.bot.persistence.NoOpPositionGuardianStateRepository
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.PortfolioRepository
import com.banjii.bot.persistence.PositionGuardianStateRepository
import com.banjii.bot.persistence.ReconciliationBaseline
import com.banjii.bot.persistence.ReconciliationBaselineRepository
import com.banjii.bot.portfolio.PaperPortfolioService
import com.banjii.bot.portfolio.PaperTradeResult
import com.banjii.bot.risk.RangeBias
import com.banjii.bot.risk.RiskEngine
import com.banjii.bot.risk.VenueRiskDecision
import com.banjii.bot.risk.VenueRiskTarget
import com.banjii.bot.strategy.core.StrategyEngine
import com.banjii.bot.strategy.core.StrategyRouter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant

class TrackTradeExecutorTest {
    @Test
    fun `defers opposite close when lifecycle progress not reached`() {
        val futuresService =
            CapturingFuturesService(
                snapshot =
                    FuturesLiveExecutionService.AccountSnapshot(
                        totalWalletBalance = 50.0,
                        availableBalance = 35.0,
                        positions =
                            listOf(
                                FuturesLiveExecutionService.PositionSnapshot(
                                    symbol = "BTC-USD",
                                    positionAmt = -0.0002,
                                    entryPrice = 73000.0,
                                    unrealizedPnl = 0.0,
                                    leverage = 1,
                                ),
                            ),
                    ),
            )
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val lifecycleRepo =
            inMemoryLifecycleRepo(
                FuturesLifecycleState(
                    trackId = request.request.track.portfolioId,
                    symbol = "BTC-USD",
                    side = "SHORT",
                    entryPrice = 73000.0,
                    quantity = -0.0002,
                    partialTpTaken = false,
                    stopMovedToProfitLock = false,
                    suggestedStopPrice = null,
                    lastTpSlActionAt = null,
                    openedAt = Instant.now().minusSeconds(600),
                    updatedAt = Instant.now().minusSeconds(10),
                ),
            )

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    strategyDecision = request.strategyDecision.copy(signal = TradeSignal.WOULD_BUY),
                    dependencies = dependencies(futuresService, lifecycleRepo),
                    request = request.request.copy(config = request.request.config.copy(futuresLifecycleEnabled = true)),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        assertThat(futuresService.lastSignal).isEqualTo(TradeSignal.HOLD)
    }

    @Test
    fun `allows opposite close after profit lock progress`() {
        val futuresService =
            CapturingFuturesService(
                snapshot =
                    FuturesLiveExecutionService.AccountSnapshot(
                        totalWalletBalance = 50.0,
                        availableBalance = 35.0,
                        positions =
                            listOf(
                                FuturesLiveExecutionService.PositionSnapshot(
                                    symbol = "BTC-USD",
                                    positionAmt = -0.0002,
                                    entryPrice = 73000.0,
                                    unrealizedPnl = 0.0,
                                    leverage = 1,
                                ),
                            ),
                    ),
            )
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val lifecycleRepo =
            inMemoryLifecycleRepo(
                FuturesLifecycleState(
                    trackId = request.request.track.portfolioId,
                    symbol = "BTC-USD",
                    side = "SHORT",
                    entryPrice = 73000.0,
                    quantity = -0.0002,
                    partialTpTaken = true,
                    stopMovedToProfitLock = true,
                    suggestedStopPrice = null,
                    lastTpSlActionAt = null,
                    openedAt = Instant.now().minusSeconds(600),
                    updatedAt = Instant.now().minusSeconds(10),
                ),
            )

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    strategyDecision = request.strategyDecision.copy(signal = TradeSignal.WOULD_BUY),
                    dependencies = dependencies(futuresService, lifecycleRepo),
                    request = request.request.copy(config = request.request.config.copy(futuresLifecycleEnabled = true)),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        assertThat(futuresService.lastSignal).isEqualTo(TradeSignal.WOULD_BUY)
    }

    @Test
    fun `saves position guardian handoff after submitted normal entry`() {
        val guardianRepository = LocalPositionGuardianStateRepository()
        val futuresService =
            CapturingFuturesService(
                resultProvider = { signalRequest ->
                    PaperTradeResult(
                        portfolio = signalRequest.portfolio,
                        futuresOrderSubmitted = true,
                        futuresOrderId = "order-eth-1",
                        futuresPositionSide = "SHORT",
                        futuresEntryPrice = 1886.88,
                        futuresExecutedQuantity = 0.1052,
                        futuresInitialStopPrice = 1903.22,
                    )
                },
            )
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val enabledConfig =
            request.request.config.copy(
                symbol = "ETHEUR",
                futuresProductId = "ETH-PERP-INTX",
            )
        enabledConfig.positionGuardianRuntimeConfig = PositionGuardianConfig(enabled = true)
        val enabledRequest =
            request.copy(
                request =
                    request.request.copy(
                        config = enabledConfig,
                        latestPrice = 1886.88,
                    ),
                dependencies =
                    dependencies(
                        futuresService = futuresService,
                        positionGuardianStateRepository = guardianRepository,
                    ),
                strategyDecision = StrategyDecision(TradeSignal.WOULD_SELL, "sell", 1870.0, 1900.0, 80.0),
            )

        TrackTradeExecutor.execute(
            request = enabledRequest,
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        val activeStates = guardianRepository.loadActive()
        assertThat(activeStates).hasSize(1)
        val state = activeStates.single()
        assertThat(state.guardianId).isEqualTo("BTC-USD#FUTURES_LIVE#ETHEUR#order-eth-1")
        assertThat(state.symbol).isEqualTo("ETHEUR")
        assertThat(state.side).isEqualTo("SHORT")
        assertThat(state.entryPrice).isEqualTo(1886.88)
        assertThat(state.quantity).isEqualTo(0.1052)
        assertThat(state.sourceOrderId).isEqualTo("order-eth-1")
        assertThat(state.currentStopPrice).isEqualTo(1903.22)
    }

    @Test
    fun `allows opposite close before tp1 on regime invalidation`() {
        val futuresService =
            CapturingFuturesService(
                snapshot =
                    FuturesLiveExecutionService.AccountSnapshot(
                        totalWalletBalance = 50.0,
                        availableBalance = 35.0,
                        positions =
                            listOf(
                                FuturesLiveExecutionService.PositionSnapshot(
                                    symbol = "BTC-USD",
                                    positionAmt = -0.0002,
                                    entryPrice = 73000.0,
                                    unrealizedPnl = 0.0,
                                    leverage = 1,
                                ),
                            ),
                    ),
            )
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val lifecycleRepo =
            inMemoryLifecycleRepo(
                FuturesLifecycleState(
                    trackId = request.request.track.portfolioId,
                    symbol = "BTC-USD",
                    side = "SHORT",
                    entryPrice = 73000.0,
                    quantity = -0.0002,
                    partialTpTaken = false,
                    stopMovedToProfitLock = false,
                    suggestedStopPrice = null,
                    lastTpSlActionAt = null,
                    openedAt = Instant.now().minusSeconds(600),
                    updatedAt = Instant.now().minusSeconds(10),
                ),
            )

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    strategyDecision = request.strategyDecision.copy(signal = TradeSignal.WOULD_BUY),
                    dependencies = dependencies(futuresService, lifecycleRepo),
                    request =
                        request.request.copy(
                            config = request.request.config.copy(futuresLifecycleEnabled = true),
                            marketRegime = MarketRegime.TREND_UP,
                        ),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        assertThat(futuresService.lastSignal).isEqualTo(TradeSignal.WOULD_BUY)
    }

    @Test
    fun `allows opposite close before tp1 when max hold exceeded`() {
        val futuresService =
            CapturingFuturesService(
                snapshot =
                    FuturesLiveExecutionService.AccountSnapshot(
                        totalWalletBalance = 50.0,
                        availableBalance = 35.0,
                        positions =
                            listOf(
                                FuturesLiveExecutionService.PositionSnapshot(
                                    symbol = "BTC-USD",
                                    positionAmt = -0.0002,
                                    entryPrice = 73000.0,
                                    unrealizedPnl = 0.0,
                                    leverage = 1,
                                ),
                            ),
                    ),
            )
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val lifecycleRepo =
            inMemoryLifecycleRepo(
                FuturesLifecycleState(
                    trackId = request.request.track.portfolioId,
                    symbol = "BTC-USD",
                    side = "SHORT",
                    entryPrice = 73000.0,
                    quantity = -0.0002,
                    partialTpTaken = false,
                    stopMovedToProfitLock = false,
                    suggestedStopPrice = null,
                    lastTpSlActionAt = null,
                    openedAt = Instant.now().minusSeconds(240),
                    updatedAt = Instant.now().minusSeconds(10),
                ),
            )

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    strategyDecision = request.strategyDecision.copy(signal = TradeSignal.WOULD_BUY),
                    dependencies = dependencies(futuresService, lifecycleRepo),
                    request =
                        request.request.copy(
                            config =
                                request.request.config.copy(
                                    futuresLifecycleEnabled = true,
                                    futuresLifecycleMaxHoldMinutes = 2,
                                ),
                        ),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        assertThat(futuresService.lastSignal).isEqualTo(TradeSignal.WOULD_BUY)
    }

    @Test
    fun `flag on and would-buy uses coinbase venue risk decision for futures request`() {
        val futuresService = CapturingFuturesService()
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val globalRisk = RiskDecision(approved = false, reason = "global blocked")
        val coinbaseRisk = RiskDecision(approved = true, reason = "coinbase allowed")

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    strategyDecision = request.strategyDecision.copy(signal = TradeSignal.WOULD_BUY),
                    riskDecision = globalRisk,
                    venueRiskDecisions =
                        listOf(
                            VenueRiskDecision(VenueRiskTarget.COINBASE_FUTURES_LIVE, coinbaseRisk),
                        ),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        assertThat(futuresService.lastRiskDecision).isEqualTo(coinbaseRisk)
    }

    @Test
    fun `flag off uses global risk decision for futures request`() {
        val futuresService = CapturingFuturesService()
        val request = buildExecuteRequest(venueScopedRiskEnabled = false, futuresService = futuresService)
        val globalRisk = RiskDecision(approved = false, reason = "global blocked")
        val coinbaseRisk = RiskDecision(approved = true, reason = "coinbase allowed")

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    strategyDecision = request.strategyDecision.copy(signal = TradeSignal.WOULD_BUY),
                    riskDecision = globalRisk,
                    venueRiskDecisions =
                        listOf(
                            VenueRiskDecision(VenueRiskTarget.COINBASE_FUTURES_LIVE, coinbaseRisk),
                        ),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        assertThat(futuresService.lastRiskDecision).isEqualTo(globalRisk)
    }

    @Test
    fun `flag on and would-sell uses coinbase venue risk decision for futures request`() {
        val futuresService = CapturingFuturesService()
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val globalRisk = RiskDecision(approved = false, reason = "global blocked")
        val coinbaseRisk = RiskDecision(approved = true, reason = "coinbase allowed")

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    strategyDecision = request.strategyDecision.copy(signal = TradeSignal.WOULD_SELL),
                    riskDecision = globalRisk,
                    venueRiskDecisions =
                        listOf(
                            VenueRiskDecision(VenueRiskTarget.COINBASE_FUTURES_LIVE, coinbaseRisk),
                        ),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        assertThat(futuresService.lastRiskDecision).isEqualTo(coinbaseRisk)
    }

    @Test
    fun `lifecycle close overrides blocked entry risk decision`() {
        val futuresService =
            CapturingFuturesService(
                snapshot =
                    FuturesLiveExecutionService.AccountSnapshot(
                        totalWalletBalance = 50.0,
                        availableBalance = 35.0,
                        positions =
                            listOf(
                                FuturesLiveExecutionService.PositionSnapshot(
                                    symbol = "BTC-USD",
                                    positionAmt = -0.0002,
                                    entryPrice = 73000.0,
                                    unrealizedPnl = 0.0,
                                    leverage = 1,
                                ),
                            ),
                    ),
            )
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val blockedRisk = RiskDecision(approved = false, reason = "trend stability guard blocked buy")
        val lifecycleRepo =
            inMemoryLifecycleRepo(
                FuturesLifecycleState(
                    trackId = request.request.track.portfolioId,
                    symbol = "BTC-USD",
                    side = "SHORT",
                    entryPrice = 73000.0,
                    quantity = -0.0002,
                    partialTpTaken = true,
                    stopMovedToProfitLock = true,
                    suggestedStopPrice = null,
                    lastTpSlActionAt = null,
                    openedAt = Instant.now().minusSeconds(600),
                    updatedAt = Instant.now().minusSeconds(10),
                ),
            )

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    strategyDecision = request.strategyDecision.copy(signal = TradeSignal.WOULD_BUY),
                    riskDecision = blockedRisk,
                    dependencies = dependencies(futuresService, lifecycleRepo),
                    request = request.request.copy(config = request.request.config.copy(futuresLifecycleEnabled = true)),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        assertThat(futuresService.lastSignal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(futuresService.lastRiskDecision?.approved).isFalse()
        assertThat(futuresService.lastExecutionApproval).isEqualTo(FuturesExecutionApproval.LIFECYCLE_CLOSE_APPROVED)
    }

    @Test
    fun `partial tp overrides blocked entry risk decision`() {
        val futuresService =
            CapturingFuturesService(
                snapshot = snapshotWithShortPosition(),
            )
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val blockedRisk = RiskDecision(approved = false, reason = "trend stability guard blocked buy")
        val lifecycleRepo =
            inMemoryLifecycleRepo(
                shortLifecycleState(request),
            )

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    strategyDecision = request.strategyDecision.copy(signal = TradeSignal.WOULD_BUY),
                    riskDecision = blockedRisk,
                    dependencies = dependencies(futuresService, lifecycleRepo),
                    request =
                        request.request.copy(
                            latestPrice = 72000.0,
                            config = request.request.config.copy(futuresLifecycleEnabled = true),
                            futuresTpSlConfig =
                                FuturesTpSlConfig(
                                    enabled = true,
                                    tp1TriggerPercent = 0.6,
                                    partialTpFractionPercent = 50.0,
                                ),
                        ),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        assertThat(futuresService.lastSignal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(futuresService.lastRiskDecision?.approved).isFalse()
        assertThat(futuresService.lastExecutionIntent).isEqualTo(FuturesExecutionIntent.PARTIAL_TP)
        assertThat(futuresService.lastExecutionApproval).isEqualTo(FuturesExecutionApproval.LIFECYCLE_CLOSE_APPROVED)
        assertThat(futuresService.lastTradeAllocationPercent).isEqualTo(50.0)
    }

    @Test
    fun `successful partial tp applies post tp1 profit lock`() {
        val futuresService =
            CapturingFuturesService(
                snapshot = snapshotWithShortPosition(),
                resultProvider = { signalRequest ->
                    PaperTradeResult(
                        portfolio = signalRequest.portfolio,
                        futuresLifecycleCloseExecutedQty =
                            if (signalRequest.executionIntent == FuturesExecutionIntent.PARTIAL_TP) {
                                0.0001
                            } else {
                                null
                            },
                    )
                },
            )
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val lifecycleRepo =
            inMemoryLifecycleRepo(
                shortLifecycleState(request),
            )

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    strategyDecision = request.strategyDecision.copy(signal = TradeSignal.WOULD_BUY),
                    riskDecision = RiskDecision(approved = false, reason = "trend stability guard blocked buy"),
                    dependencies = dependencies(futuresService, lifecycleRepo),
                    request =
                        request.request.copy(
                            latestPrice = 72000.0,
                            config = request.request.config.copy(futuresLifecycleEnabled = true),
                            futuresTpSlConfig =
                                FuturesTpSlConfig(
                                    enabled = true,
                                    tp1TriggerPercent = 0.6,
                                    partialTpFractionPercent = 50.0,
                                ),
                        ),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        assertThat(futuresService.executionIntents)
            .containsExactly(FuturesExecutionIntent.PARTIAL_TP, FuturesExecutionIntent.STOP_UPDATE)
        assertThat(futuresService.stopTriggerPrices.last()).isEqualTo(72963.5)
        val lifecycleState = lifecycleRepo.load(request.request.track.portfolioId, request.request.config.symbol)
        assertThat(lifecycleState?.stopMovedToProfitLock)
            .isTrue()
    }

    @Test
    fun `pre tp1 profit lock is marked only after stop update succeeds`() {
        val futuresService =
            CapturingFuturesService(
                snapshot = snapshotWithShortPosition(),
                resultProvider = { signalRequest ->
                    PaperTradeResult(
                        portfolio = signalRequest.portfolio,
                        futuresProtectiveStopUpdated =
                            signalRequest.executionIntent == FuturesExecutionIntent.STOP_UPDATE,
                    )
                },
            )
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val lifecycleRepo = inMemoryLifecycleRepo(shortLifecycleState(request))

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    dependencies = dependencies(futuresService, lifecycleRepo),
                    request =
                        request.request.copy(
                            latestPrice = 72_500.0,
                            config = request.request.config.copy(futuresLifecycleEnabled = true),
                            futuresTpSlConfig =
                                FuturesTpSlConfig(
                                    enabled = true,
                                    tp1TriggerPercent = 1.2,
                                    preTp1ProfitLockEnabled = true,
                                    preTp1ProfitLockTriggerPercent = 0.6,
                                    preTp1ProfitLockStopOffsetPercent = 0.0,
                                ),
                        ),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        val state = lifecycleRepo.load(request.request.track.portfolioId, request.request.config.symbol)
        assertThat(futuresService.executionIntents).containsExactly(FuturesExecutionIntent.STOP_UPDATE)
        assertThat(futuresService.stopTriggerPrices.single()).isEqualTo(73_000.0)
        assertThat(state?.preTp1ProfitLockActivated).isTrue()
        assertThat(state?.preTp1ProfitLockStopPrice).isEqualTo(73_000.0)
        assertThat(state?.partialTpTaken).isFalse()
    }

    @Test
    fun `pre tp1 profit lock is retried when stop update does not complete`() {
        val futuresService =
            CapturingFuturesService(
                snapshot = snapshotWithShortPosition(),
                resultProvider = { signalRequest -> PaperTradeResult(portfolio = signalRequest.portfolio) },
            )
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val lifecycleRepo = inMemoryLifecycleRepo(shortLifecycleState(request))

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    dependencies = dependencies(futuresService, lifecycleRepo),
                    request =
                        request.request.copy(
                            latestPrice = 72_500.0,
                            config = request.request.config.copy(futuresLifecycleEnabled = true),
                            futuresTpSlConfig =
                                FuturesTpSlConfig(
                                    enabled = true,
                                    tp1TriggerPercent = 1.2,
                                    preTp1ProfitLockEnabled = true,
                                    preTp1ProfitLockTriggerPercent = 0.6,
                                ),
                        ),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        val state = lifecycleRepo.load(request.request.track.portfolioId, request.request.config.symbol)
        assertThat(futuresService.executionIntents).containsExactly(FuturesExecutionIntent.STOP_UPDATE)
        assertThat(state?.preTp1ProfitLockActivated).isFalse()
        assertThat(state?.preTp1ProfitLockStopPrice).isNull()
    }

    @Test
    fun `runner only protection is marked only after stop update succeeds`() {
        val futuresService =
            CapturingFuturesService(
                snapshot = snapshotWithShortPosition(),
                resultProvider = { signalRequest ->
                    PaperTradeResult(
                        portfolio = signalRequest.portfolio,
                        futuresProtectiveStopUpdated =
                            signalRequest.executionIntent == FuturesExecutionIntent.STOP_UPDATE,
                    )
                },
            )
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val lifecycleRepo = inMemoryLifecycleRepo(shortLifecycleState(request))

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    riskDecision = RiskDecision(approved = false, reason = "normal entry blocked"),
                    dependencies = dependencies(futuresService, lifecycleRepo),
                    request =
                        request.request.copy(
                            latestPrice = 72_500.0,
                            config = request.request.config.copy(futuresLifecycleEnabled = true),
                            futuresTpSlConfig =
                                FuturesTpSlConfig(
                                    enabled = true,
                                    mode = FuturesTpSlMode.RUNNER_ONLY,
                                    tp1TriggerPercent = 1.2,
                                    preTp1ProfitLockTriggerPercent = 0.6,
                                    preTp1ProfitLockStopOffsetPercent = 0.0,
                                ),
                        ),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        val state = lifecycleRepo.load(request.request.track.portfolioId, request.request.config.symbol)
        assertThat(futuresService.executionIntents).containsExactly(FuturesExecutionIntent.STOP_UPDATE)
        assertThat(futuresService.lastExecutionApproval).isEqualTo(FuturesExecutionApproval.LIFECYCLE_CLOSE_APPROVED)
        assertThat(futuresService.stopTriggerPrices.single()).isEqualTo(73_000.0)
        assertThat(state?.runnerProtectionActivated).isTrue()
        assertThat(state?.preTp1ProfitLockActivated).isTrue()
        assertThat(state?.partialTpTaken).isFalse()
        assertThat(state?.tp1Reached).isFalse()
    }

    @Test
    fun `entry confidence shadow does not change static max leverage`() {
        val futuresService = CapturingFuturesService()
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    request = request.request.copy(config = request.request.config.copy(futuresMaxLeverage = 1.1)),
                    strategyDecision = request.strategyDecision.copy(signal = TradeSignal.WOULD_BUY),
                    riskDecision = RiskDecision(approved = true, reason = "allowed"),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        assertThat(futuresService.lastMaxLeverage).isEqualTo(1.1)
    }

    @Test
    fun `trading disabled blocks normal live futures entries`() {
        val futuresService = CapturingFuturesService()
        val eventRepository = CapturingEntryConfidenceShadowEventRepository()
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    request =
                        request.request.copy(
                            config =
                                request.request.config.copy(
                                    tradingEnabled = false,
                                    entryConfidenceShadowPersistEnabled = true,
                                ),
                        ),
                    dependencies =
                        dependencies(
                            futuresService = futuresService,
                            entryConfidenceShadowEventRepository = eventRepository,
                        ),
                    strategyDecision = request.strategyDecision.copy(signal = TradeSignal.WOULD_BUY),
                    riskDecision = RiskDecision(approved = true, reason = "approved"),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        assertThat(futuresService.lastSignal).isEqualTo(TradeSignal.HOLD)
        assertThat(futuresService.lastExecutionIntent).isEqualTo(FuturesExecutionIntent.NORMAL_ENTRY)
        assertThat(futuresService.lastExecutionApproval).isEqualTo(FuturesExecutionApproval.ENTRY_REJECTED)
    }

    @Test
    fun `trading disabled still allows lifecycle stop update`() {
        val futuresService =
            CapturingFuturesService(
                snapshot = snapshotWithShortPosition(),
                resultProvider = { signalRequest ->
                    PaperTradeResult(
                        portfolio = signalRequest.portfolio,
                        futuresProtectiveStopUpdated =
                            signalRequest.executionIntent == FuturesExecutionIntent.STOP_UPDATE,
                    )
                },
            )
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val lifecycleRepo = inMemoryLifecycleRepo(shortLifecycleState(request))

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    dependencies = dependencies(futuresService, lifecycleRepo),
                    request =
                        request.request.copy(
                            latestPrice = 72_500.0,
                            config =
                                request.request.config.copy(
                                    tradingEnabled = false,
                                    futuresLifecycleEnabled = true,
                                ),
                            futuresTpSlConfig =
                                FuturesTpSlConfig(
                                    enabled = true,
                                    tp1TriggerPercent = 1.2,
                                    preTp1ProfitLockEnabled = true,
                                    preTp1ProfitLockTriggerPercent = 0.6,
                                ),
                        ),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        assertThat(futuresService.executionIntents).containsExactly(FuturesExecutionIntent.STOP_UPDATE)
        assertThat(futuresService.lastSignal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(futuresService.lastExecutionApproval).isEqualTo(FuturesExecutionApproval.LIFECYCLE_CLOSE_APPROVED)
    }

    @Test
    fun `snapshot sync uses entry intent context when lifecycle state is missing after delayed fill`() {
        val futuresService =
            CapturingFuturesService(
                snapshot =
                    FuturesLiveExecutionService.AccountSnapshot(
                        totalWalletBalance = 1000.0,
                        availableBalance = 850.0,
                        positions =
                            listOf(
                                FuturesLiveExecutionService.PositionSnapshot(
                                    symbol = "ETH-PERP-INTX",
                                    positionAmt = -0.0854,
                                    entryPrice = 1743.30,
                                    unrealizedPnl = 0.0,
                                    leverage = 1,
                                ),
                            ),
                    ),
            )
        val lifecycleRepo = inMemoryLifecycleRepo()
        val orderIntentRepository =
            InMemoryOrderIntentRepository(
                listOf(
                    OrderIntent(
                        intentId = "ETHEUR#2026-06-22T07:13:32Z#SELL",
                        sourceDecisionTimestamp = "2026-06-22T07:13:32Z",
                        symbol = "ETHEUR",
                        strategyVersion = "FUTURES_LIVE",
                        experimentName = null,
                        executionMode = ExecutionMode.FUTURES_LIVE,
                        side = OrderSide.SELL,
                        estimatedPrice = 1742.87,
                        requestedTradeAllocationPercent = 20.0,
                        estimatedNotionalEur = 148.92,
                        estimatedQuantityBtc = 0.0854,
                        riskApproved = true,
                        strategyReason = "futures signal=WOULD_SELL",
                        riskReason = "approved",
                        status = OrderIntentStatus.SUBMITTED,
                        statusReason = "submitted",
                        createdAt = "2026-06-22T07:13:32Z",
                        updatedAt = "2026-06-22T07:13:32Z",
                        entryRegime = MarketRegime.RANGE.name,
                        entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                        entryRangeNeutralContext = "UPPER_EDGE_BREAKOUT",
                    ),
                ),
            )
        val request = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)

        TrackTradeExecutor.execute(
            request =
                request.copy(
                    request =
                        request.request.copy(
                            latestPrice = 1732.80,
                            marketRegime = MarketRegime.RANGE,
                            rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                            config =
                                request.request.config.copy(
                                    symbol = "ETHEUR",
                                    futuresLifecycleEnabled = true,
                                ),
                        ),
                    dependencies =
                        dependencies(
                            futuresService = futuresService,
                            futuresLifecycleStateRepository = lifecycleRepo,
                            orderIntentRepository = orderIntentRepository,
                        ),
                    strategyDecision = request.strategyDecision.copy(signal = TradeSignal.WOULD_SELL),
                ),
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )

        val state = lifecycleRepo.load(request.request.track.portfolioId, "ETHEUR")
        assertThat(state?.side).isEqualTo("SHORT")
        assertThat(state?.entryRegime).isEqualTo(MarketRegime.RANGE.name)
        assertThat(state?.entryRangeBias).isEqualTo(RangeBias.RANGE_NEUTRAL.name)
        assertThat(state?.entryRangeNeutralContext).isEqualTo("UPPER_EDGE_BREAKOUT")
    }

    private fun buildExecuteRequest(
        venueScopedRiskEnabled: Boolean,
        futuresService: FuturesLiveExecutionService,
    ): TrackTradeExecutor.ExecuteRequest {
        val appConfig =
            AppConfig(
                symbol = "BTC-USD",
                interval = "1m",
                candleLimit = 200,
                volatilityThresholdPercent = 2.0,
                tradeAllocationPercent = 5.0,
                initialEurBalance = 1000.0,
                persistenceMode = "LOCAL",
                executionMode = "FUTURES_LIVE",
                venueScopedRiskEnabled = venueScopedRiskEnabled,
                tradingEnabled = true,
                futuresLiveEnabled = true,
                futuresLiveExecutionEnabled = true,
            )
        val trackRequest =
            TrackExecutionRequest(
                track =
                    BotRunner.StrategyTrack(
                        strategyVersion = "V1.2",
                        experimentName = null,
                        strategyRouterEnabled = false,
                        trendCampaignEnabled = false,
                        campaignQualityScoringEnabled = false,
                        portfolioKey = PortfolioKey("BTC-USD", "FUTURES_LIVE", "V1.2", null, "active"),
                    ),
                latestPrice = 60_000.0,
                executionMode = ExecutionMode.FUTURES_LIVE,
                marketRegime = MarketRegime.RANGE,
                indicators = MarketIndicators(59_000.0, 1.0, 62_000.0, 58_000.0),
                currentTimestamp = Instant.now(),
                config = appConfig,
                strategyConfig = appConfig.strategyConfig(),
                campaignConfig = appConfig.campaignConfig(),
            )
        val portfolio =
            PaperPortfolio(
                eurBalance = 1000.0,
                btcBalance = 0.0,
                initialEurBalance = 1000.0,
                lastPrice = 60_000.0,
                portfolioValue = 1000.0,
                pnl = 0.0,
            )
        return TrackTradeExecutor.ExecuteRequest(
            request = trackRequest,
            dependencies = dependencies(futuresService),
            trackContext = TrackContext(trackRecords = emptyList(), cooldownRecords = emptyList(), currentPortfolio = portfolio),
            strategyDecision = StrategyDecision(TradeSignal.WOULD_BUY, "buy", 58_500.0, 61_500.0, 20.0),
            riskDecision = RiskDecision(approved = true, reason = "default"),
            effectiveTradeAllocationPercent = 5.0,
        )
    }

    private fun lowerEdgeStabilizingCandles(): List<Candle> =
        listOf(
            candle(1, 60_300.0, 60_350.0, 60_100.0, 60_200.0, 10.0),
            candle(2, 60_200.0, 60_250.0, 60_000.0, 60_100.0, 10.0),
            candle(3, 60_100.0, 60_150.0, 59_900.0, 60_050.0, 10.0),
            candle(4, 60_050.0, 60_100.0, 59_800.0, 60_020.0, 10.0),
            candle(5, 60_050.0, 60_100.0, 59_700.0, 60_000.0, 10.0),
        )

    private fun upperEdgeRejectionCandles(): List<Candle> =
        listOf(
            candle(1, 59_900.0, 60_000.0, 59_850.0, 59_950.0, 10.0),
            candle(2, 59_950.0, 60_050.0, 59_900.0, 60_000.0, 10.0),
            candle(3, 60_000.0, 60_100.0, 59_950.0, 60_050.0, 10.0),
            candle(4, 60_050.0, 60_150.0, 60_000.0, 60_100.0, 10.0),
            candle(5, 60_100.0, 60_220.0, 60_050.0, 60_090.0, 10.0),
        )

    private fun confirmedRangeExpansionCandles(): List<Candle> =
        listOf(
            candle(1, 99.30, 99.40, 99.10, 99.35, 10.0),
            candle(2, 99.35, 99.55, 99.25, 99.50, 10.0),
            candle(3, 99.50, 99.70, 99.40, 99.65, 10.0),
            candle(4, 99.65, 99.90, 99.55, 99.82, 10.0),
            candle(5, 99.82, 100.10, 99.75, 100.00, 18.0),
        )

    private fun bearishFollowThroughCandles(): List<Candle> =
        listOf(
            candle(1, 60_600.0, 60_650.0, 60_550.0, 60_600.0, 10.0),
            candle(2, 60_400.0, 60_450.0, 60_350.0, 60_400.0, 10.0),
            candle(3, 60_200.0, 60_250.0, 60_150.0, 60_200.0, 10.0),
            candle(4, 60_100.0, 60_150.0, 60_050.0, 60_100.0, 10.0),
            candle(5, 60_050.0, 60_100.0, 60_000.0, 60_050.0, 10.0),
        )

    private fun candle(
        index: Long,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Double,
    ): Candle =
        Candle(
            openTime = index * 60_000,
            open = BigDecimal.valueOf(open),
            high = BigDecimal.valueOf(high),
            low = BigDecimal.valueOf(low),
            close = BigDecimal.valueOf(close),
            volume = BigDecimal.valueOf(volume),
            closeTime = index * 60_000 + 59_999,
        )

    private fun dependencies(
        futuresService: FuturesLiveExecutionService,
        futuresLifecycleStateRepository: FuturesLifecycleStateRepository = inMemoryLifecycleRepo(),
        entryConfidenceShadowEventRepository: EntryConfidenceShadowEventRepository = CapturingEntryConfidenceShadowEventRepository(),
        orderIntentRepository: OrderIntentRepository = InMemoryOrderIntentRepository(),
        positionGuardianStateRepository: PositionGuardianStateRepository = NoOpPositionGuardianStateRepository(),
    ): TrackRuntimeDependencies =
        TrackRuntimeDependencies(
            tradingCostConfig = TradingCostConfig(0.1, 0.05),
            allSymbolRecords = emptyList(),
            portfolioRepository =
                object : PortfolioRepository {
                    override fun loadOrCreate(
                        initialEurBalance: Double,
                        latestPrice: Double,
                        portfolioId: String,
                    ): PaperPortfolio = PaperPortfolio(initialEurBalance, 0.0, initialEurBalance, latestPrice, initialEurBalance, 0.0)

                    override fun save(
                        portfolio: PaperPortfolio,
                        portfolioId: String,
                    ) = Unit
                },
            orderIntentRepository = orderIntentRepository,
            decisionRepository =
                object : DecisionRepository {
                    override fun save(record: DecisionRecord) = Unit

                    override fun findAll(): List<DecisionRecord> = emptyList()

                    override fun findAll(symbol: String): List<DecisionRecord> = emptyList()

                    override fun findLatestApprovedBuy(symbol: String): DecisionRecord? = null

                    override fun findLatestApprovedTrendUpBuy(symbol: String): DecisionRecord? = null

                    override fun findLatestApprovedSell(symbol: String): DecisionRecord? = null
                },
            paperPortfolioService = PaperPortfolioService(),
            futuresLiveExecutionService = futuresService,
            strategyEngine = StrategyEngine(),
            strategyRouter = StrategyRouter(),
            riskEngine = RiskEngine(),
            reconciliationBaselineRepository =
                object : ReconciliationBaselineRepository {
                    override fun load(
                        executionMode: ExecutionMode,
                        symbol: String,
                    ): ReconciliationBaseline? = null

                    override fun save(baseline: ReconciliationBaseline) = Unit
                },
            futuresLifecycleStateRepository = futuresLifecycleStateRepository,
            positionGuardianStateRepository = positionGuardianStateRepository,
            entryConfidenceShadowEventRepository = entryConfidenceShadowEventRepository,
        )

    private fun snapshotWithShortPosition(): FuturesLiveExecutionService.AccountSnapshot =
        FuturesLiveExecutionService.AccountSnapshot(
            totalWalletBalance = 50.0,
            availableBalance = 35.0,
            positions =
                listOf(
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "BTC-USD",
                        positionAmt = -0.0002,
                        entryPrice = 73000.0,
                        unrealizedPnl = 0.0,
                        leverage = 1,
                    ),
                ),
        )

    private fun shortLifecycleState(request: TrackTradeExecutor.ExecuteRequest): FuturesLifecycleState =
        FuturesLifecycleState(
            trackId = request.request.track.portfolioId,
            symbol = "BTC-USD",
            side = "SHORT",
            entryPrice = 73000.0,
            quantity = -0.0002,
            partialTpTaken = false,
            stopMovedToProfitLock = false,
            suggestedStopPrice = null,
            lastTpSlActionAt = null,
            openedAt = Instant.now().minusSeconds(600),
            updatedAt = Instant.now().minusSeconds(10),
        )

    private class CapturingEntryConfidenceShadowEventRepository : EntryConfidenceShadowEventRepository {
        val saved = mutableListOf<EntryConfidenceShadowEvent>()

        override fun save(event: EntryConfidenceShadowEvent) {
            saved += event
        }
    }

    private fun inMemoryLifecycleRepo(initial: FuturesLifecycleState? = null): FuturesLifecycleStateRepository =
        object : FuturesLifecycleStateRepository {
            private val store = mutableMapOf<Pair<String, String>, FuturesLifecycleState>()

            init {
                if (initial != null) {
                    store[initial.trackId to initial.symbol] = initial
                }
            }

            override fun load(
                trackId: String,
                symbol: String,
            ): FuturesLifecycleState? = store[trackId to symbol]

            override fun save(state: FuturesLifecycleState) {
                store[state.trackId to state.symbol] = state
            }

            override fun delete(
                trackId: String,
                symbol: String,
            ) {
                store.remove(trackId to symbol)
            }
        }

    private class InMemoryOrderIntentRepository(
        initial: List<OrderIntent> = emptyList(),
    ) : OrderIntentRepository {
        private val intents = initial.toMutableList()

        override fun save(intent: OrderIntent) {
            intents.removeAll { it.intentId == intent.intentId }
            intents += intent
        }

        override fun findByIntentId(intentId: String): OrderIntent? = intents.firstOrNull { it.intentId == intentId }

        override fun findAll(symbol: String): List<OrderIntent> = intents.filter { it.symbol == symbol }
    }

    private class CapturingFuturesService(
        private val snapshot: FuturesLiveExecutionService.AccountSnapshot =
            FuturesLiveExecutionService.AccountSnapshot(0.0, 0.0, emptyList()),
        private val resultProvider: (FuturesLiveExecutionService.Request) -> PaperTradeResult = {
            PaperTradeResult(portfolio = it.portfolio)
        },
    ) : FuturesLiveExecutionService {
        var lastRiskDecision: RiskDecision? = null
        var lastSignal: TradeSignal? = null
        var lastExecutionApproval: FuturesExecutionApproval? = null
        var lastExecutionIntent: FuturesExecutionIntent? = null
        var lastTradeAllocationPercent: Double? = null
        var lastMaxLeverage: Double? = null
        val executionIntents = mutableListOf<FuturesExecutionIntent>()
        val stopTriggerPrices = mutableListOf<Double?>()

        override fun fetchAccountSnapshot(): FuturesLiveExecutionService.AccountSnapshot = snapshot

        override fun applySignal(request: FuturesLiveExecutionService.Request): PaperTradeResult {
            lastRiskDecision = request.riskDecision
            lastSignal = request.signal
            lastExecutionApproval = request.executionApproval
            lastExecutionIntent = request.executionIntent
            lastTradeAllocationPercent = request.tradeAllocationPercent
            lastMaxLeverage = request.maxLeverage
            executionIntents.add(request.executionIntent)
            stopTriggerPrices.add(request.stopTriggerPrice)
            return resultProvider(request)
        }
    }
}
