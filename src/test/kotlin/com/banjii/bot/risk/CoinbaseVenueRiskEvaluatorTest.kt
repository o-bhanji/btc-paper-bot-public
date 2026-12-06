package com.banjii.bot.risk

import com.banjii.bot.bot.orchestration.BotRunner
import com.banjii.bot.bot.track.TrackContext
import com.banjii.bot.bot.track.TrackExecutionRequest
import com.banjii.bot.bot.track.TrackRuntimeDependencies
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
import com.banjii.bot.strategy.adaptive.AdaptiveDownsideReleaseDecision
import com.banjii.bot.strategy.core.StrategyEngine
import com.banjii.bot.strategy.core.StrategyRouter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class CoinbaseVenueRiskEvaluatorTest {
    private val evaluator = CoinbaseVenueRiskEvaluator()

    @Test
    fun `evaluate uses coinbase snapshot balances for would-buy`() {
        val defaultBlocked = RiskDecision(approved = false, reason = "blocked on primary venue")
        val result =
            evaluator.evaluate(
                request = request(),
                dependencies = dependencies(snapshotAvailableBalance = 4000.0),
                trackContext = context(),
                strategyDecision = strategyDecision(),
                defaultRiskDecision = defaultBlocked,
                adaptiveReleaseDecision = passthroughAdaptiveDecision(),
            )

        assertThat(result.approved).isTrue()
    }

    @Test
    fun `evaluate falls back to default decision when snapshot fetch fails`() {
        val defaultBlocked = RiskDecision(approved = false, reason = "blocked on primary venue")
        val result =
            evaluator.evaluate(
                request = request(),
                dependencies = dependencies(snapshotError = IllegalStateException("snapshot unavailable")),
                trackContext = context(),
                strategyDecision = strategyDecision(),
                defaultRiskDecision = defaultBlocked,
                adaptiveReleaseDecision = passthroughAdaptiveDecision(),
            )

        assertThat(result).isEqualTo(defaultBlocked)
    }

    @Test
    fun `evaluate uses coinbase snapshot balances for would-sell`() {
        val defaultBlocked = RiskDecision(approved = false, reason = "blocked on primary venue")
        val result =
            evaluator.evaluate(
                request = request(),
                dependencies = dependencies(snapshotAvailableBalance = 4000.0, snapshotPositionAmt = 0.25),
                trackContext = context(),
                strategyDecision = strategyDecision(signal = TradeSignal.WOULD_SELL, reason = "sell"),
                defaultRiskDecision = defaultBlocked,
                adaptiveReleaseDecision = passthroughAdaptiveDecision(signal = TradeSignal.WOULD_SELL),
            )

        assertThat(result.approved).isTrue()
    }

    @Test
    fun `evaluate bypasses venue thresholds for lifecycle close candidate`() {
        val defaultAllowed = RiskDecision(approved = true, reason = "close-allowed")
        val result =
            evaluator.evaluate(
                request = request(),
                dependencies = dependencies(snapshotError = IllegalStateException("snapshot unavailable")),
                trackContext = context(),
                strategyDecision = strategyDecision(signal = TradeSignal.WOULD_SELL, reason = "sell"),
                defaultRiskDecision = defaultAllowed,
                adaptiveReleaseDecision = passthroughAdaptiveDecision(signal = TradeSignal.WOULD_SELL),
                lifecycleCloseCandidate = true,
            )

        assertThat(result).isEqualTo(defaultAllowed)
    }

    private fun request(): TrackExecutionRequest =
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
            indicators =
                MarketIndicators(
                    sma20 = 59_000.0,
                    volatilityPercent = 1.0,
                    recentHigh = 62_000.0,
                    recentLow = 58_000.0,
                ),
            currentTimestamp = Instant.now(),
            config = appConfig(),
            strategyConfig = appConfig().strategyConfig(),
            campaignConfig = appConfig().campaignConfig(),
        )

    private fun appConfig(): AppConfig =
        AppConfig(
            symbol = "BTC-USD",
            interval = "1m",
            candleLimit = 200,
            volatilityThresholdPercent = 2.0,
            tradeAllocationPercent = 5.0,
            initialEurBalance = 1000.0,
            persistenceMode = "LOCAL",
            executionMode = "FUTURES_LIVE",
            venueScopedRiskEnabled = true,
            futuresLiveEnabled = true,
            futuresLiveExecutionEnabled = true,
            rangeTargetBtcExposurePercent = 55.0,
            absoluteMaxBtcExposurePercent = 85.0,
        )

    private fun strategyDecision(
        signal: TradeSignal = TradeSignal.WOULD_BUY,
        reason: String = "buy",
    ): StrategyDecision =
        StrategyDecision(
            signal = signal,
            reason = reason,
            lowerZone = 58_500.0,
            upperZone = 61_500.0,
            rangePositionPercent = 20.0,
        )

    private fun context(): TrackContext =
        TrackContext(
            trackRecords = emptyList(),
            cooldownRecords = emptyList(),
            currentPortfolio =
                PaperPortfolio(
                    eurBalance = 100.0,
                    btcBalance = 2.0,
                    initialEurBalance = 100.0,
                    lastPrice = 60_000.0,
                    portfolioValue = 120_100.0,
                    pnl = 0.0,
                ),
        )

    private fun dependencies(
        snapshotAvailableBalance: Double = 0.0,
        snapshotPositionAmt: Double = 0.0,
        snapshotError: Throwable? = null,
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
                    ): PaperPortfolio = context().currentPortfolio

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
            futuresLiveExecutionService =
                object : FuturesLiveExecutionService {
                    override fun fetchAccountSnapshot(): FuturesLiveExecutionService.AccountSnapshot {
                        if (snapshotError != null) throw snapshotError
                        return FuturesLiveExecutionService.AccountSnapshot(
                            totalWalletBalance = snapshotAvailableBalance,
                            availableBalance = snapshotAvailableBalance,
                            positions =
                                listOf(
                                    FuturesLiveExecutionService.PositionSnapshot(
                                        symbol = "BTC-USD",
                                        positionAmt = snapshotPositionAmt,
                                        entryPrice = 59_000.0,
                                        unrealizedPnl = 0.0,
                                        leverage = 1,
                                    ),
                                ),
                        )
                    }

                    override fun applySignal(request: FuturesLiveExecutionService.Request): PaperTradeResult =
                        PaperTradeResult(portfolio = request.portfolio)
                },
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

    private fun passthroughAdaptiveDecision(signal: TradeSignal = TradeSignal.WOULD_BUY): AdaptiveDownsideReleaseDecision =
        AdaptiveDownsideReleaseDecision(
            signal = signal,
            allocationPercentOverride = null,
            trendDownTargetExposureOverride = null,
            sellCooldownMinutesOverride = null,
        )
}
