package com.banjii.bot.bot.track

import com.banjii.bot.bot.orchestration.BotRunner
import com.banjii.bot.config.AppConfig
import com.banjii.bot.config.TradingCostConfig
import com.banjii.bot.execution.futures.FuturesLiveExecutionService
import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.PortfolioKey
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.DecisionRepository
import com.banjii.bot.persistence.FuturesLifecycleState
import com.banjii.bot.persistence.FuturesLifecycleStateRepository
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.PortfolioRepository
import com.banjii.bot.persistence.ReconciliationBaseline
import com.banjii.bot.persistence.ReconciliationBaselineRepository
import com.banjii.bot.portfolio.PaperPortfolioService
import com.banjii.bot.portfolio.PaperTradeResult
import com.banjii.bot.risk.CoinbaseVenueRiskEvaluator
import com.banjii.bot.risk.RiskEngine
import com.banjii.bot.risk.VenueRiskTarget
import com.banjii.bot.strategy.adaptive.AdaptiveDownsideReleaseDecision
import com.banjii.bot.strategy.core.StrategyEngine
import com.banjii.bot.strategy.core.StrategyRouter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class FuturesTrackExecutionUseCaseTest {
    @Test
    fun `uses venue risk decision when venue scoped risk is enabled`() {
        val futuresService = CapturingFuturesService()
        val executeRequest = buildExecuteRequest(venueScopedRiskEnabled = true, futuresService = futuresService)
        val useCase = FuturesTrackExecutionUseCase(CoinbaseVenueRiskEvaluator())

        val result = useCase.execute(executeRequest)
        val coinbaseDecision =
            result.venueRiskDecisions.first { it.venue == VenueRiskTarget.COINBASE_FUTURES_LIVE }.decision

        assertThat(result.venueRiskDecisions).isNotEmpty
        assertThat(result.venueRiskDecisions.map { it.venue }).contains(VenueRiskTarget.COINBASE_FUTURES_LIVE)
        assertThat(futuresService.lastRiskDecision).isEqualTo(coinbaseDecision)
    }

    @Test
    fun `uses global risk decision when venue scoped risk is disabled`() {
        val futuresService = CapturingFuturesService()
        val executeRequest = buildExecuteRequest(venueScopedRiskEnabled = false, futuresService = futuresService)
        val useCase = FuturesTrackExecutionUseCase(CoinbaseVenueRiskEvaluator())

        val result = useCase.execute(executeRequest)

        assertThat(result.venueRiskDecisions).isEmpty()
        assertThat(futuresService.lastRiskDecision?.approved).isTrue()
    }

    @Test
    fun `keeps global risk decision for opposite-signal close candidate`() {
        val futuresService =
            CapturingFuturesService(
                availableBalance = 35.86,
                positionAmt = 0.0002,
            )
        val executeRequest =
            buildExecuteRequest(
                venueScopedRiskEnabled = true,
                futuresService = futuresService,
                signal = TradeSignal.WOULD_SELL,
            )
        val useCase = FuturesTrackExecutionUseCase(CoinbaseVenueRiskEvaluator())

        useCase.execute(executeRequest)

        assertThat(futuresService.lastRiskDecision?.approved).isTrue()
        assertThat(futuresService.lastRiskDecision?.reason).isEqualTo("global allow")
    }

    @Test
    fun `does not treat another product position as lifecycle close candidate`() {
        val futuresService =
            CapturingFuturesService(
                availableBalance = 35.86,
                positionSymbol = "BTC-PERP-INTX",
                positionAmt = 0.0002,
            )
        val appConfig =
            testAppConfig(venueScopedRiskEnabled = true).copy(
                symbol = "ETHEUR",
                futuresProductId = "ETH-PERP-INTX",
            )
        val executeRequest =
            buildExecuteRequest(
                venueScopedRiskEnabled = true,
                futuresService = futuresService,
                signal = TradeSignal.WOULD_SELL,
                appConfigOverride = appConfig,
            )
        val useCase = FuturesTrackExecutionUseCase(CoinbaseVenueRiskEvaluator())

        useCase.execute(executeRequest)

        assertThat(futuresService.lastRiskDecision?.reason).isNotEqualTo("global allow")
    }

    private fun buildExecuteRequest(
        venueScopedRiskEnabled: Boolean,
        futuresService: FuturesLiveExecutionService,
        signal: TradeSignal = TradeSignal.WOULD_BUY,
        appConfigOverride: AppConfig? = null,
    ): FuturesTrackExecutionUseCase.ExecuteRequest {
        val appConfig = appConfigOverride ?: testAppConfig(venueScopedRiskEnabled)
        val trackRequest = testTrackRequest(appConfig)
        val portfolio = testPortfolio()
        val strategyDecision = StrategyDecision(signal, signal.name.lowercase(), 58_500.0, 61_500.0, 20.0)
        return FuturesTrackExecutionUseCase.ExecuteRequest(
            request = trackRequest,
            dependencies = dependencies(futuresService),
            trackContext = TrackContext(trackRecords = emptyList(), cooldownRecords = emptyList(), currentPortfolio = portfolio),
            strategyDecision = strategyDecision,
            riskDecision = RiskDecision(approved = true, reason = "global allow"),
            adaptiveReleaseDecision =
                AdaptiveDownsideReleaseDecision(
                    signal = strategyDecision.signal,
                    allocationPercentOverride = null,
                    trendDownTargetExposureOverride = null,
                    sellCooldownMinutesOverride = null,
                ),
            effectiveTradeAllocationPercent = 5.0,
            runtimePortfolioSnapshot = { _, fallback -> fallback },
            btcExposurePercent = { 0.0 },
        )
    }

    private fun testAppConfig(venueScopedRiskEnabled: Boolean): AppConfig =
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
            futuresLiveEnabled = true,
            futuresLiveExecutionEnabled = true,
        )

    private fun testTrackRequest(appConfig: AppConfig): TrackExecutionRequest =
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

    private fun testPortfolio(): PaperPortfolio =
        PaperPortfolio(
            eurBalance = 1000.0,
            btcBalance = 0.0,
            initialEurBalance = 1000.0,
            lastPrice = 60_000.0,
            portfolioValue = 1000.0,
            pnl = 0.0,
        )

    private fun dependencies(futuresService: FuturesLiveExecutionService): TrackRuntimeDependencies =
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
            orderIntentRepository =
                object : OrderIntentRepository {
                    override fun save(intent: OrderIntent) = Unit

                    override fun findByIntentId(intentId: String): OrderIntent? = null

                    override fun findAll(symbol: String): List<OrderIntent> = emptyList()
                },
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
            futuresLifecycleStateRepository =
                object : FuturesLifecycleStateRepository {
                    override fun load(
                        trackId: String,
                        symbol: String,
                    ): FuturesLifecycleState? = null

                    override fun save(state: FuturesLifecycleState) = Unit

                    override fun delete(
                        trackId: String,
                        symbol: String,
                    ) = Unit
                },
        )

    private class CapturingFuturesService(
        private val availableBalance: Double = 0.0,
        private val positionSymbol: String = "BTC-PERP-INTX",
        private val positionAmt: Double = 0.0,
    ) : FuturesLiveExecutionService {
        var lastRiskDecision: RiskDecision? = null

        override fun fetchAccountSnapshot(): FuturesLiveExecutionService.AccountSnapshot =
            FuturesLiveExecutionService.AccountSnapshot(
                totalWalletBalance = availableBalance,
                availableBalance = availableBalance,
                positions =
                    if (positionAmt == 0.0) {
                        emptyList()
                    } else {
                        listOf(
                            FuturesLiveExecutionService.PositionSnapshot(
                                symbol = positionSymbol,
                                positionAmt = positionAmt,
                                entryPrice = 73_000.0,
                                unrealizedPnl = 0.0,
                                leverage = 1,
                            ),
                        )
                    },
            )

        override fun applySignal(request: FuturesLiveExecutionService.Request): PaperTradeResult {
            lastRiskDecision = request.riskDecision
            return PaperTradeResult(portfolio = request.portfolio)
        }
    }
}
