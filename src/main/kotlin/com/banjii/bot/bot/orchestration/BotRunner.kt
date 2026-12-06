package com.banjii.bot.bot.orchestration

import com.banjii.bot.bot.startup.BotStartupLogger
import com.banjii.bot.bot.startup.PreTradeReconciliationCoordinator
import com.banjii.bot.bot.startup.RuntimePortfolioSnapshotProvider
import com.banjii.bot.bot.track.FuturesTrackExecutionUseCase
import com.banjii.bot.bot.track.TrackContextLoader
import com.banjii.bot.bot.track.TrackExecutionRequest
import com.banjii.bot.bot.track.TrackPolicyRiskPreparationUseCase
import com.banjii.bot.bot.track.TrackRecordSelectors
import com.banjii.bot.bot.track.TrackRiskEvaluator
import com.banjii.bot.bot.track.TrackRuntimeDependencies
import com.banjii.bot.bot.track.TrackStrategyResolver
import com.banjii.bot.config.AppConfig
import com.banjii.bot.config.CampaignConfig
import com.banjii.bot.config.ConfigLoader
import com.banjii.bot.config.StrategyConfig
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.execution.futures.EquitySnapshotService
import com.banjii.bot.indicators.IndicatorCalculator
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.market.SignalCandleProviderFactory
import com.banjii.bot.model.BotExecutionResult
import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.ExposureModel
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.PortfolioKey
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.model.toExecutionModeOrDefault
import com.banjii.bot.performance.funding.FuturesFundingRateSnapshotCaptureService
import com.banjii.bot.persistence.RepositoryFactory
import com.banjii.bot.portfolio.PaperPortfolioService
import com.banjii.bot.portfolio.PaperTradeResult
import com.banjii.bot.regime.RegimeDetector
import com.banjii.bot.risk.CoinbaseVenueRiskEvaluator
import com.banjii.bot.risk.RangeBiasClassifier
import com.banjii.bot.risk.RegimeAwarePolicyShaper
import com.banjii.bot.risk.RiskEngine
import com.banjii.bot.risk.TrendStabilityScorer
import com.banjii.bot.risk.VenueRiskDecision
import com.banjii.bot.strategy.TrendCampaignState
import com.banjii.bot.strategy.TrendCampaignTracker
import com.banjii.bot.strategy.adaptive.AdaptiveDownsideReleaseDecider
import com.banjii.bot.strategy.campaign.CampaignQualityScoreInput
import com.banjii.bot.strategy.campaign.CampaignQualityScorer
import com.banjii.bot.strategy.core.StrategyEngine
import com.banjii.bot.strategy.core.StrategyRouter
import java.time.Instant
import kotlin.time.measureTimedValue

class BotRunner {
    private val campaignQualityScorer = CampaignQualityScorer()
    private val coinbaseVenueRiskEvaluator = CoinbaseVenueRiskEvaluator()
    private val futuresTrackExecutionUseCase = FuturesTrackExecutionUseCase(coinbaseVenueRiskEvaluator)
    private val trackPolicyRiskPreparationUseCase =
        TrackPolicyRiskPreparationUseCase(
            adaptiveDownsideReleaseDecider = AdaptiveDownsideReleaseDecider(),
            regimeAwarePolicyShaper = RegimeAwarePolicyShaper(),
        )

    fun run(): BotExecutionResult {
        val result =
            runCatching {
                measureTimedValue {
                    execute()
                }
            }

        return result
            .map { timedValue ->
                val durationMs = timedValue.duration.inWholeMilliseconds
                BotLogger.info("Bot execution completed in $durationMs ms")
                timedValue.value.copy(durationMs = durationMs)
            }
            .onFailure { exception ->
                BotLogger.error("Unexpected bot execution failure: ${exception.message ?: exception::class.simpleName}")
                throw exception
            }
            .getOrThrow()
    }

    private fun execute(): BotExecutionResult {
        val configLoader = ConfigLoader()
        val config = configLoader.load()
        val repositories = RepositoryFactory().create(config)
        val executionConfig =
            config.executionConfig().copy(
                futuresInitialStopConfig = configLoader.loadFuturesInitialStopConfig(),
                futuresTpSlConfig = configLoader.loadFuturesTpSlConfig(),
                futuresAllowShortFromFlat = configLoader.loadFuturesAllowShortFromFlat(),
            )
        val coinbaseConfig = config.coinbaseConfig()
        val symbolConfig = config.symbolConfig()
        val strategyConfig = config.strategyConfig()
        val campaignConfig = config.campaignConfig()
        val tradingCostConfig = config.tradingCostConfig()
        val executionMode = parseExecutionMode(executionConfig.executionMode)
        val paperPortfolioService = PaperPortfolioService()
        val futuresLiveExecutionService =
            FuturesLiveExecutionServiceFactory.create(
                appConfig = config,
                executionConfig = executionConfig,
                coinbaseConfig = coinbaseConfig,
                repositories = repositories,
            )
        val indicatorCalculator = IndicatorCalculator()
        val regimeDetector = RegimeDetector()
        val strategyEngine = StrategyEngine()
        val strategyRouter = StrategyRouter()
        val trendStabilityConfig = config.trendStabilityConfig()
        val riskEngine =
            RiskEngine(
                trendStabilityConfig = trendStabilityConfig,
                trendStabilityScorer = TrendStabilityScorer(trendStabilityConfig),
            )
        BotStartupLogger.logStartupSummary(
            config = config,
            executionMode = executionMode,
            strategyConfig = strategyConfig,
            campaignConfig = campaignConfig,
            executionConfig = executionConfig,
        )
        val signalCandleProvider =
            SignalCandleProviderFactory().create(
                executionConfig = executionConfig,
                coinbaseConfig = coinbaseConfig,
                futuresProductId = config.futuresProductId,
            )
        val candles = signalCandleProvider.fetchCandles(config.symbol, config.interval, config.candleLimit)
        BotStartupLogger.logExecutionModeState(
            executionMode = executionMode,
        )
        if (executionConfig.tradingEnabled && !executionConfig.killSwitchEnabled) {
            BotStartupLogger.logExecutableMode()
            PreTradeReconciliationCoordinator.run(
                request =
                    PreTradeReconciliationCoordinator.Request(
                        executionMode = executionMode,
                        executionConfig = executionConfig,
                        config = config,
                        symbolConfig = symbolConfig,
                        orderIntentRepository = repositories.orderIntentRepository,
                        reconciliationBaselineRepository = repositories.reconciliationBaselineRepository,
                        futuresLiveExecutionService = futuresLiveExecutionService,
                    ),
            )
        }
        if (executionMode == ExecutionMode.FUTURES_LIVE && executionConfig.futuresRealCostCaptureEnabled) {
            futuresLiveExecutionService.retryDeferredRealCostCapture(config.symbol)
        }
        captureFuturesFundingSnapshot(
            config = config,
            executionMode = executionMode,
            coinbaseConfig = coinbaseConfig,
            repositories = repositories,
        )
        captureEquitySnapshot(
            config = config,
            executionMode = executionMode,
            coinbaseConfig = coinbaseConfig,
            repositories = repositories,
        )

        val latestClose = candles.last().close
        val latestPrice = latestClose.toDouble()
        val rangeBias = RangeBiasClassifier.classify(candles)
        val indicators = indicatorCalculator.calculateIndicators(candles)
        val marketRegime =
            regimeDetector.detectRegime(
                latestClose = latestPrice,
                indicators = indicators,
                volatilityThresholdPercent = config.volatilityThresholdPercent,
            )
        val currentTimestamp = Instant.now()
        val allSymbolRecordsTimed =
            measureTimedValue {
                repositories.decisionRepository.findRecent(
                    symbol = config.symbol,
                    limit = LIVE_DECISION_HISTORY_RECENT_LIMIT,
                )
            }
        val allSymbolRecords = allSymbolRecordsTimed.value
        val decisionHistoryLoadMs = allSymbolRecordsTimed.duration.inWholeMilliseconds
        BotLogger.info(
            "Decision history loaded: symbol=${config.symbol}, records=${allSymbolRecords.size}, " +
                "limit=$LIVE_DECISION_HISTORY_RECENT_LIMIT, durationMs=$decisionHistoryLoadMs",
        )
        val tracks =
            buildTracks(
                config = config,
                strategyConfig = strategyConfig,
                campaignConfig = campaignConfig,
            )
        val outcomes =
            tracks.mapIndexed { trackIndex, track ->
                runTrack(
                    request =
                        TrackExecutionRequest(
                            track = track,
                            latestPrice = latestPrice,
                            executionMode = executionMode,
                            marketRegime = marketRegime,
                            rangeBias = rangeBias,
                            candles = candles,
                            indicators = indicators,
                            currentTimestamp = currentTimestamp.plusNanos(trackIndex.toLong()),
                            config = config,
                            futuresAllowShortFromFlat = executionConfig.futuresAllowShortFromFlat,
                            futuresInitialStopConfig = executionConfig.futuresInitialStopConfig,
                            futuresTpSlConfig = executionConfig.futuresTpSlConfig,
                            strategyConfig = strategyConfig,
                            campaignConfig = campaignConfig,
                        ),
                    dependencies =
                        TrackRuntimeDependencies(
                            tradingCostConfig = tradingCostConfig,
                            allSymbolRecords = allSymbolRecords,
                            portfolioRepository = repositories.portfolioRepository,
                            orderIntentRepository = repositories.orderIntentRepository,
                            decisionRepository = repositories.decisionRepository,
                            paperPortfolioService = paperPortfolioService,
                            futuresLiveExecutionService = futuresLiveExecutionService,
                            strategyEngine = strategyEngine,
                            strategyRouter = strategyRouter,
                            riskEngine = riskEngine,
                            reconciliationBaselineRepository = repositories.reconciliationBaselineRepository,
                            futuresLifecycleStateRepository = repositories.futuresLifecycleStateRepository,
                            positionGuardianStateRepository = repositories.positionGuardianStateRepository,
                            entryConfidenceShadowEventRepository = repositories.entryConfidenceShadowEventRepository,
                        ),
                )
            }
        val primaryOutcome = outcomes.first()
        return BotExecutionResult(
            symbol = config.symbol,
            latestPrice = latestPrice,
            marketRegime = marketRegime.name,
            tradeSignal = primaryOutcome.strategyDecision.signal.name,
            riskApproved = primaryOutcome.riskDecision.approved,
            riskReason = primaryOutcome.riskDecision.reason,
            portfolioValue = primaryOutcome.updatedPortfolio.portfolioValue,
            btcExposurePercent = primaryOutcome.updatedBtcExposurePercent,
            pnl = primaryOutcome.updatedPortfolio.pnl,
            totalEstimatedCostEur = primaryOutcome.tradeResult.totalEstimatedCostEur,
            durationMs = 0L,
        )
    }

    /** Records a daily account value snapshot from the venue. */
    private fun captureEquitySnapshot(
        config: AppConfig,
        executionMode: ExecutionMode,
        coinbaseConfig: com.banjii.bot.config.CoinbaseConfig,
        repositories: com.banjii.bot.persistence.Repositories,
    ) {
        if (executionMode != ExecutionMode.FUTURES_LIVE) return
        val portfolioUuid = config.intxPortfolioUuid?.takeIf { it.isNotBlank() } ?: return
        val readOnlyClient =
            CoinbaseReadOnlyClient(
                apiKey = coinbaseConfig.apiKey,
                rawSecret = coinbaseConfig.apiSecret,
                baseUrl = coinbaseConfig.baseUrl,
            )
        EquitySnapshotService(
            repository = repositories.equitySnapshotRepository,
            accountReader = {
                readOnlyClient.fetchIntxAccountValue(portfolioUuid)?.let { value ->
                    EquitySnapshotService.AccountValue(
                        totalBalance = value.totalBalance,
                        unrealizedPnl = value.unrealizedPnl,
                        openPositions =
                            runCatching { readOnlyClient.fetchIntxOpenPositionCount(portfolioUuid) }.getOrDefault(0),
                    )
                }
            },
        ).capture(portfolio = FUTURES_LIVE_PORTFOLIO)
    }

    private fun captureFuturesFundingSnapshot(
        config: AppConfig,
        executionMode: ExecutionMode,
        coinbaseConfig: com.banjii.bot.config.CoinbaseConfig,
        repositories: com.banjii.bot.persistence.Repositories,
    ) {
        if (!config.futuresFundingSnapshotCaptureEnabled || executionMode != ExecutionMode.FUTURES_LIVE) return
        val readOnlyClient =
            CoinbaseReadOnlyClient(
                apiKey = coinbaseConfig.apiKey,
                rawSecret = coinbaseConfig.apiSecret,
                baseUrl = coinbaseConfig.baseUrl,
            )
        FuturesFundingRateSnapshotCaptureService(
            enabled = config.futuresFundingSnapshotCaptureEnabled,
            readOnlyClient = readOnlyClient,
            repository = repositories.futuresFundingRateSnapshotRepository,
        ).capture(
            symbol = config.symbol,
            productId = config.futuresProductId,
            executionMode = executionMode,
        )
    }

    private fun runTrack(
        request: TrackExecutionRequest,
        dependencies: TrackRuntimeDependencies,
    ): TrackOutcome {
        val trackContext =
            TrackContextLoader.load(
                request =
                    TrackContextLoader.LoadRequest(
                        request = request,
                        dependencies = dependencies,
                    ),
                runtimePortfolioSnapshot = { trackRequest, fallback ->
                    RuntimePortfolioSnapshotProvider.snapshot(
                        executionMode = trackRequest.executionMode,
                        futuresLiveExecutionService = dependencies.futuresLiveExecutionService,
                        symbol = trackRequest.config.symbol,
                        latestPrice = trackRequest.latestPrice,
                        fallback = fallback,
                    )
                },
            )
        val trendCampaignState =
            if (request.track.trendCampaignEnabled) {
                restoreTrendCampaignState(
                    records = trackContext.trackRecords,
                    currentRegime = request.marketRegime,
                    currentTimestamp = request.currentTimestamp,
                    minTrendUpCandles = request.campaignConfig.trendCampaignMinTrendUpCandles,
                    exitConfirmCandles = request.campaignConfig.trendCampaignExitConfirmCandles,
                    cooldownMinutesAfterExit = request.campaignConfig.trendCampaignCooldownMinutesAfterExit,
                )
            } else {
                null
            }
        val effectiveTrendCampaignState =
            applyCampaignQualityGate(
                campaignState = trendCampaignState,
                request = request,
                historicalRecords = trackContext.trackRecords,
            )
        val strategyDecision =
            TrackStrategyResolver.resolve(
                request = request,
                currentPortfolio = trackContext.currentPortfolio,
                trendCampaignState = effectiveTrendCampaignState,
                dependencies = dependencies,
            )
        val prepared =
            trackPolicyRiskPreparationUseCase.prepare(
                request = request,
                trackContext = trackContext,
                strategyDecision = strategyDecision,
            )
        val riskDecision =
            TrackRiskEvaluator.evaluate(
                request = request,
                strategyDecision = prepared.strategyDecision,
                trackContext = trackContext,
                dependencies = dependencies,
                trendDownTargetBtcExposureOverride = prepared.adaptiveReleaseDecision.trendDownTargetExposureOverride,
                sellCooldownMinutesOverride = prepared.adaptiveReleaseDecision.sellCooldownMinutesOverride,
                buyCooldownMinutesOverride = prepared.policyOverrides.buyCooldownMinutesOverride,
                absoluteMaxBtcExposurePercentOverride = prepared.policyOverrides.absoluteMaxBtcExposurePercentOverride,
                policySellCooldownMinutesOverride = prepared.policyOverrides.sellCooldownMinutesOverride,
            )
        val executionOutcome =
            futuresTrackExecutionUseCase.execute(
                FuturesTrackExecutionUseCase.ExecuteRequest(
                    request = request,
                    dependencies = dependencies,
                    trackContext = trackContext,
                    strategyDecision = prepared.strategyDecision,
                    riskDecision = riskDecision,
                    adaptiveReleaseDecision = prepared.adaptiveReleaseDecision,
                    effectiveTradeAllocationPercent = prepared.effectiveTradeAllocationPercent,
                    runtimePortfolioSnapshot = { trackRequest, fallback ->
                        RuntimePortfolioSnapshotProvider.snapshot(
                            executionMode = trackRequest.executionMode,
                            futuresLiveExecutionService = dependencies.futuresLiveExecutionService,
                            symbol = trackRequest.config.symbol,
                            latestPrice = trackRequest.latestPrice,
                            fallback = fallback,
                        )
                    },
                    btcExposurePercent = ::btcExposurePercent,
                ),
            )

        return TrackOutcome(
            track = request.track,
            decisionRecord = executionOutcome.tradeExecution.decisionRecord,
            strategyDecision = prepared.strategyDecision,
            riskDecision = riskDecision,
            venueRiskDecisions = executionOutcome.venueRiskDecisions,
            tradeResult = executionOutcome.tradeExecution.tradeResult,
            updatedPortfolio = executionOutcome.tradeExecution.updatedPortfolio,
            updatedBtcExposurePercent = executionOutcome.tradeExecution.updatedBtcExposurePercent,
        )
    }

    private fun btcExposurePercent(portfolio: PaperPortfolio): Double {
        return ExposureModel.baseAssetExposurePercent(
            baseAssetBalance = portfolio.btcBalance,
            baseAssetPriceInQuote = portfolio.lastPrice,
            totalPortfolioValueInQuote = portfolio.portfolioValue,
        )
    }

    private fun parseExecutionMode(executionMode: String): ExecutionMode = executionMode.toExecutionModeOrDefault()

    private fun restoreTrendCampaignState(
        records: List<DecisionRecord>,
        currentRegime: MarketRegime,
        currentTimestamp: Instant,
        minTrendUpCandles: Int,
        exitConfirmCandles: Int,
        cooldownMinutesAfterExit: Long,
    ): TrendCampaignState {
        val tracker =
            TrendCampaignTracker(
                minTrendUpCandles = minTrendUpCandles,
                exitConfirmCandles = exitConfirmCandles,
                cooldownMinutesAfterExit = cooldownMinutesAfterExit,
            )

        records
            .sortedBy { Instant.parse(it.timestamp) }
            .forEach { record ->
                val regime =
                    runCatching { MarketRegime.valueOf(record.marketRegime) }.getOrNull()
                        ?: return@forEach
                tracker.update(
                    regime = regime,
                    currentTimestamp = Instant.parse(record.timestamp),
                )
                if (TrackRecordSelectors.isApprovedTrendCampaignBuy(record)) {
                    tracker.markEntryUsed()
                }
            }

        return tracker.update(
            regime = currentRegime,
            currentTimestamp = currentTimestamp,
        )
    }

    private fun buildTracks(
        config: AppConfig,
        strategyConfig: StrategyConfig,
        campaignConfig: CampaignConfig,
    ): List<StrategyTrack> {
        val activeTrack =
            StrategyTrack(
                strategyVersion = strategyConfig.strategyVersion,
                experimentName = strategyConfig.experimentName,
                strategyRouterEnabled = strategyConfig.strategyRouterEnabled,
                trendCampaignEnabled = campaignConfig.trendCampaignEnabled,
                campaignQualityScoringEnabled = campaignConfig.campaignQualityScoringEnabled,
                portfolioKey =
                    PortfolioKey(
                        symbol = config.symbol,
                        executionMode = config.executionMode,
                        strategyVersion = strategyConfig.strategyVersion,
                        experimentName = strategyConfig.experimentName,
                        trackType = "active",
                    ),
            )
        return listOf(activeTrack)
    }

    data class StrategyTrack(
        val strategyVersion: String,
        val experimentName: String?,
        val strategyRouterEnabled: Boolean,
        val trendCampaignEnabled: Boolean,
        val campaignQualityScoringEnabled: Boolean,
        val portfolioKey: PortfolioKey,
    ) {
        val portfolioId: String = portfolioKey.toLegacyPortfolioId()
    }

    private data class TrackOutcome(
        val track: StrategyTrack,
        val decisionRecord: DecisionRecord,
        val strategyDecision: StrategyDecision,
        val riskDecision: RiskDecision,
        val venueRiskDecisions: List<VenueRiskDecision>,
        val tradeResult: PaperTradeResult,
        val updatedPortfolio: PaperPortfolio,
        val updatedBtcExposurePercent: Double,
    )

    private fun applyCampaignQualityGate(
        campaignState: TrendCampaignState?,
        request: TrackExecutionRequest,
        historicalRecords: List<DecisionRecord>,
    ): TrendCampaignState? {
        val skipReason =
            when {
                campaignState?.active != true -> "campaign inactive"
                !request.track.campaignQualityScoringEnabled -> "track scoring disabled"
                !request.campaignConfig.campaignQualityScoringEnabled -> "config scoring disabled"
                else -> null
            }
        if (skipReason != null) {
            BotLogger.info("Campaign quality gate skipped: $skipReason")
            return campaignState
        }
        val activeCampaignState = campaignState ?: return null
        val score =
            campaignQualityScorer.score(
                CampaignQualityScoreInput(
                    latestPrice = request.latestPrice,
                    sma20 = request.indicators.sma20,
                    volatilityPercent = request.indicators.volatilityPercent,
                    minTrendUpCandles = request.campaignConfig.trendCampaignMinTrendUpCandles,
                    maxVolatilityPercent = request.campaignConfig.campaignQualityMaxVolatilityPercent,
                    maxSma20PremiumPercent = request.campaignConfig.campaignQualityMaxSma20PremiumPercent,
                    recentHighVolatilityLookbackCandles = request.campaignConfig.campaignQualityRecentHighVolatilityLookbackCandles,
                    historicalRecords = historicalRecords,
                ),
            )
        val threshold = request.campaignConfig.campaignQualityMinScore
        val premiumPercent =
            if (request.indicators.sma20 <= 0.0) {
                0.0
            } else {
                ((request.latestPrice - request.indicators.sma20) / request.indicators.sma20) * 100.0
            }
        val hasRecentHighVolatility =
            historicalRecords
                .takeLast(request.campaignConfig.campaignQualityRecentHighVolatilityLookbackCandles)
                .any { it.marketRegime == MarketRegime.HIGH_VOLATILITY.name }
        val passed = score >= threshold
        BotLogger.info(
            "Campaign quality gate: pass=$passed, " +
                "score=${"%.1f".format(score)}, threshold=${"%.1f".format(threshold)}, " +
                "vol=${"%.2f".format(request.indicators.volatilityPercent)}<=" +
                "${"%.2f".format(request.campaignConfig.campaignQualityMaxVolatilityPercent)}, " +
                "smaPremium=${"%.2f".format(premiumPercent)}<=" +
                "${"%.2f".format(request.campaignConfig.campaignQualityMaxSma20PremiumPercent)}, " +
                "recentHighVolatility=$hasRecentHighVolatility",
        )

        return if (passed) activeCampaignState else activeCampaignState.copy(active = false)
    }

    private companion object {
        /**
         * One shared INTX account backs all four assets, so the snapshot is keyed by account rather
         * than by symbol. Four Lambdas writing the same key each day is the point: whichever runs
         * last wins, and they all see the same balance.
         */
        const val FUTURES_LIVE_PORTFOLIO = "FUTURES_LIVE"
    }
}

private const val LIVE_DECISION_HISTORY_RECENT_LIMIT = 2000
