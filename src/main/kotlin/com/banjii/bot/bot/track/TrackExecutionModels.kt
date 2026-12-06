package com.banjii.bot.bot.track

import com.banjii.bot.bot.orchestration.BotRunner
import com.banjii.bot.config.AppConfig
import com.banjii.bot.config.CampaignConfig
import com.banjii.bot.config.FuturesInitialStopConfig
import com.banjii.bot.config.FuturesTpSlConfig
import com.banjii.bot.config.StrategyConfig
import com.banjii.bot.config.TradingCostConfig
import com.banjii.bot.execution.futures.FuturesLiveExecutionService
import com.banjii.bot.model.Candle
import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.persistence.DecisionRepository
import com.banjii.bot.persistence.EntryConfidenceShadowEventRepository
import com.banjii.bot.persistence.FuturesLifecycleStateRepository
import com.banjii.bot.persistence.NoOpEntryConfidenceShadowEventRepository
import com.banjii.bot.persistence.NoOpPositionGuardianStateRepository
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.PortfolioRepository
import com.banjii.bot.persistence.PositionGuardianStateRepository
import com.banjii.bot.persistence.ReconciliationBaselineRepository
import com.banjii.bot.portfolio.PaperPortfolioService
import com.banjii.bot.risk.RangeBias
import com.banjii.bot.risk.RiskEngine
import com.banjii.bot.strategy.core.StrategyEngine
import com.banjii.bot.strategy.core.StrategyRouter
import java.time.Instant

data class TrackRuntimeDependencies(
    val tradingCostConfig: TradingCostConfig,
    val allSymbolRecords: List<DecisionRecord>,
    val portfolioRepository: PortfolioRepository,
    val orderIntentRepository: OrderIntentRepository,
    val decisionRepository: DecisionRepository,
    val paperPortfolioService: PaperPortfolioService,
    val futuresLiveExecutionService: FuturesLiveExecutionService,
    val strategyEngine: StrategyEngine,
    val strategyRouter: StrategyRouter,
    val riskEngine: RiskEngine,
    val reconciliationBaselineRepository: ReconciliationBaselineRepository,
    val futuresLifecycleStateRepository: FuturesLifecycleStateRepository,
    val positionGuardianStateRepository: PositionGuardianStateRepository = NoOpPositionGuardianStateRepository(),
    val entryConfidenceShadowEventRepository: EntryConfidenceShadowEventRepository = NoOpEntryConfidenceShadowEventRepository(),
)

data class TrackContext(
    val trackRecords: List<DecisionRecord>,
    val cooldownRecords: List<DecisionRecord>,
    val currentPortfolio: PaperPortfolio,
)

data class TrackExecutionRequest(
    val track: BotRunner.StrategyTrack,
    val latestPrice: Double,
    val executionMode: ExecutionMode,
    val marketRegime: MarketRegime,
    val rangeBias: RangeBias? = null,
    val candles: List<Candle> = emptyList(),
    val indicators: MarketIndicators,
    val currentTimestamp: Instant,
    val config: AppConfig,
    val futuresAllowShortFromFlat: Boolean = false,
    val futuresInitialStopConfig: FuturesInitialStopConfig = FuturesInitialStopConfig(),
    val futuresTpSlConfig: FuturesTpSlConfig = FuturesTpSlConfig(),
    val strategyConfig: StrategyConfig,
    val campaignConfig: CampaignConfig,
)
