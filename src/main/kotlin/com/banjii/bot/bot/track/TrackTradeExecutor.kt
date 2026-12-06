package com.banjii.bot.bot.track

import com.banjii.bot.execution.futures.FuturesInitialStopPolicy
import com.banjii.bot.execution.futures.FuturesLifecycleManager
import com.banjii.bot.execution.futures.FuturesLiveExecutionService
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.FuturesExecutionApproval
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.portfolio.PaperTradeResult
import com.banjii.bot.research.RangeNeutralContextTelemetryCalculator
import com.banjii.bot.research.TrendContextTelemetryCalculator
import com.banjii.bot.risk.RangeBias
import com.banjii.bot.risk.TrendStabilityScorer
import com.banjii.bot.risk.VenueRiskDecision
import com.banjii.bot.risk.VenueRiskTarget

object TrackTradeExecutor {
    data class ExecuteRequest(
        val request: TrackExecutionRequest,
        val dependencies: TrackRuntimeDependencies,
        val trackContext: TrackContext,
        val strategyDecision: StrategyDecision,
        val riskDecision: RiskDecision,
        val venueRiskDecisions: List<VenueRiskDecision> = emptyList(),
        val effectiveTradeAllocationPercent: Double,
    )

    data class ExecuteResult(
        val decisionRecord: DecisionRecord,
        val tradeResult: PaperTradeResult,
        val updatedPortfolio: PaperPortfolio,
        val updatedBtcExposurePercent: Double,
    )

    fun execute(
        request: ExecuteRequest,
        runtimePortfolioSnapshot: (TrackExecutionRequest, PaperPortfolio) -> PaperPortfolio,
        btcExposurePercent: (PaperPortfolio) -> Double,
    ): ExecuteResult {
        val futuresLiveEnabled = request.request.config.futuresLiveEnabled
        val futuresLiveExecutionEnabled = futuresLiveEnabled && request.request.config.futuresLiveExecutionEnabled
        val venueScopedRiskEnabled = request.request.config.venueScopedRiskEnabled
        val futuresRiskDecision =
            selectFuturesRiskDecision(
                venueScopedRiskEnabled = venueScopedRiskEnabled,
                signal = request.strategyDecision.signal,
                fallback = request.riskDecision,
                venueRiskDecisions = request.venueRiskDecisions,
            )
        var effectiveFuturesRiskDecision = futuresRiskDecision
        var effectiveSignal = request.strategyDecision.signal
        var lifecycleExitReason: String? = null
        var executionIntent = FuturesExecutionIntent.NORMAL_ENTRY
        var effectiveTradeAllocationPercent = request.effectiveTradeAllocationPercent
        var replaceProtectiveStopBeforeSubmit = false
        var oppositeCloseOutcome: OppositeCloseEligibilityEvaluator.Outcome? = null
        var stopTriggerPrice: Double? = null
        var protectionConfirmationDirective: FuturesLifecycleManager.TpSlDirective? = null
        var futuresLifecycleManager: FuturesLifecycleManager? = null
        val entryConfidenceSignal = effectiveSignal
        val entryConfidenceShadow =
            evaluateEntryConfidenceShadow(
                futuresLiveExecutionEnabled = futuresLiveExecutionEnabled,
                request = request,
                signal = entryConfidenceSignal,
                executionIntent = executionIntent,
                riskDecision = futuresRiskDecision,
            )
        val missedRangeExpansionOpportunityOutcome =
            evaluateMissedRangeExpansionOpportunityShadow(request)
        val missedRangeExpansionOpportunityShadow =
            missedRangeExpansionOpportunityOutcome?.let { outcome ->
                evaluateEntryConfidenceShadow(
                    futuresLiveExecutionEnabled = futuresLiveExecutionEnabled,
                    request = request,
                    signal = TradeSignal.WOULD_BUY,
                    executionIntent = executionIntent,
                    riskDecision = futuresRiskDecision,
                    missedRangeExpansionOpportunity = outcome,
                )
            }
        val entryArchetypePolicy =
            evaluateEntryArchetypePolicy(
                request = request,
                signal = missedRangeExpansionOpportunityShadow?.let { TradeSignal.WOULD_BUY } ?: entryConfidenceSignal,
                shadow = missedRangeExpansionOpportunityShadow ?: entryConfidenceShadow,
            )
        // The archetype policy's signal-promotion path was removed on 2026-08-17. It did not merely
        // permit an entry, it manufactured one and stamped it risk-approved, bypassing the risk
        // decision entirely — and unlike the blocking paths it was never measured. Removing the
        // measured vetoes while keeping an unmeasured accelerator was the wrong way round.
        if (futuresLiveExecutionEnabled && request.request.config.futuresLifecycleEnabled) {
            futuresLifecycleManager =
                FuturesLifecycleManager(
                    stateRepository = request.dependencies.futuresLifecycleStateRepository,
                )
            val snapshot = request.dependencies.futuresLiveExecutionService.fetchAccountSnapshot()
            val snapshotSyncContext = resolveSnapshotSyncContext(request, snapshot)
            futuresLifecycleManager.syncFromSnapshot(
                trackId = request.request.track.portfolioId,
                symbol = request.request.config.symbol,
                venueProductId = request.request.config.futuresProductId,
                snapshot = snapshot,
                context = snapshotSyncContext,
                now = request.request.currentTimestamp,
            )
            val lifecycleEval =
                futuresLifecycleManager.evaluate(
                    trackId = request.request.track.portfolioId,
                    symbol = request.request.config.symbol,
                    venueProductId = request.request.config.futuresProductId,
                    snapshot = snapshot,
                    regime = request.request.marketRegime,
                    latestPrice = request.request.latestPrice,
                    config = request.request.config,
                    tpSlConfig = request.request.futuresTpSlConfig,
                    currentSignal = effectiveSignal,
                    qualityContext = entryConfidenceShadow.toLifecycleQualityContext(effectiveFuturesRiskDecision),
                )
            if (lifecycleEval.overrideSignal != null && lifecycleEval.overrideSignal != effectiveSignal) {
                BotLogger.info(
                    "FUTURES_LIFECYCLE override: track=${request.request.track.portfolioId}, " +
                        "from=${effectiveSignal.name}, to=${lifecycleEval.overrideSignal.name}, " +
                        "reason=${lifecycleEval.exitReason}",
                )
                effectiveSignal = lifecycleEval.overrideSignal
                lifecycleExitReason = lifecycleEval.exitReason?.name
                executionIntent = FuturesExecutionIntent.LIFECYCLE_CLOSE
            }
            if (executionIntent != FuturesExecutionIntent.LIFECYCLE_CLOSE) {
                val tpSlDirective =
                    futuresLifecycleManager.evaluateTpSl(
                        trackId = request.request.track.portfolioId,
                        symbol = request.request.config.symbol,
                        venueProductId = request.request.config.futuresProductId,
                        snapshot = snapshot,
                        regime = request.request.marketRegime,
                        latestPrice = request.request.latestPrice,
                        tpSlConfig = request.request.futuresTpSlConfig,
                        now = request.request.currentTimestamp,
                    )
                if (tpSlDirective != null) {
                    BotLogger.info(
                        "FUTURES_TPSL directive: track=${request.request.track.portfolioId}, " +
                            "from=${effectiveSignal.name}, to=${tpSlDirective.overrideSignal.name}, " +
                            "intent=${tpSlDirective.executionIntent.name}, note=${tpSlDirective.note}, " +
                            "allocationPct=${"%.2f".format(tpSlDirective.tradeAllocationPercentOverride)}",
                    )
                    effectiveSignal = tpSlDirective.overrideSignal
                    executionIntent = tpSlDirective.executionIntent
                    effectiveTradeAllocationPercent = tpSlDirective.tradeAllocationPercentOverride
                    lifecycleExitReason = "TPSL_${tpSlDirective.note.uppercase()}"
                    stopTriggerPrice = tpSlDirective.stopPrice
                    replaceProtectiveStopBeforeSubmit = tpSlDirective.replaceProtectiveStopBeforeSubmit
                    protectionConfirmationDirective =
                        tpSlDirective.takeIf {
                            it.confirmPreTp1ProfitLockOnSuccess || it.confirmRunnerProtectionOnSuccess
                        }
                }
            }
            oppositeCloseOutcome =
                OppositeCloseEligibilityEvaluator.evaluate(
                    OppositeCloseEligibilityEvaluator.EvaluateInput(
                        executionIntent = executionIntent,
                        signal = effectiveSignal,
                        symbol = request.request.config.symbol,
                        snapshot = snapshot,
                        lifecycleState =
                            request.dependencies.futuresLifecycleStateRepository.load(
                                trackId = request.request.track.portfolioId,
                                symbol = request.request.config.symbol,
                            ),
                        marketRegime = request.request.marketRegime,
                        indicators = request.request.indicators,
                        latestPrice = request.request.latestPrice,
                        trackRecords = request.trackContext.trackRecords,
                        config = request.request.config,
                        now = request.request.currentTimestamp,
                    ),
                )
            val outcome = oppositeCloseOutcome
            when (outcome.decision) {
                OppositeCloseEligibilityEvaluator.Decision.DEFER_CLOSE -> {
                    val confidence = outcome.confidence?.summary ?: "n/a"
                    BotLogger.info(
                        "FUTURES_LIFECYCLE opposite-signal close deferred: " +
                            "track=${request.request.track.portfolioId}, signal=${effectiveSignal.name}, " +
                            "reason=${outcome.reason.name}, confidence=$confidence",
                    )
                    effectiveSignal = TradeSignal.HOLD
                    lifecycleExitReason = "OPPOSITE_CLOSE_DEFERRED_${outcome.reason.name}"
                }
                OppositeCloseEligibilityEvaluator.Decision.ALLOW_CLOSE -> {
                    val confidence = outcome.confidence?.summary ?: "n/a"
                    BotLogger.info(
                        "FUTURES_LIFECYCLE opposite-signal close allowed: " +
                            "track=${request.request.track.portfolioId}, signal=${effectiveSignal.name}, " +
                            "reason=${outcome.reason.name}, confidence=$confidence",
                    )
                    executionIntent = FuturesExecutionIntent.LIFECYCLE_CLOSE
                }
                OppositeCloseEligibilityEvaluator.Decision.NOT_APPLICABLE -> Unit
            }
        }
        var effectiveExecutionApproval =
            when {
                isRiskReducingCloseIntent(executionIntent) ||
                    oppositeCloseOutcome?.decision == OppositeCloseEligibilityEvaluator.Decision.ALLOW_CLOSE -> {
                    BotLogger.info(
                        "FUTURES_LIFECYCLE close-approval selected: track=${request.request.track.portfolioId}, " +
                            "signal=${effectiveSignal.name}, intent=${executionIntent.name}",
                    )
                    FuturesExecutionApproval.LIFECYCLE_CLOSE_APPROVED
                }
                effectiveFuturesRiskDecision.approved -> FuturesExecutionApproval.ENTRY_APPROVED
                else -> FuturesExecutionApproval.ENTRY_REJECTED
            }
        // The entry-confidence gates were removed on 2026-08-17. Measured over 63,126 stored decisions,
        // they kept candidates that lost (-0.053%) and discarded candidates that won (+0.061%), with a
        // 50.9% win rate on what they kept against 60.6% on what they threw away — harmful at every
        // horizon from 30 minutes to 12 hours. See plans/decision-layer-v2.md, step 3.
        if (shouldBlockNormalEntryByTradingFlag(request, executionIntent, effectiveSignal)) {
            BotLogger.info(
                "FUTURES_LIVE normal entry blocked because TRADING_ENABLED=false: " +
                    "track=${request.request.track.portfolioId}, symbol=${request.request.config.symbol}, " +
                    "signal=${effectiveSignal.name}, intent=${executionIntent.name}",
            )
            effectiveSignal = TradeSignal.HOLD
            effectiveExecutionApproval = FuturesExecutionApproval.ENTRY_REJECTED
            lifecycleExitReason = "TRADING_DISABLED_ENTRY_BLOCKED"
        }

        val tradeResult =
            if (futuresLiveExecutionEnabled) {
                val initialStopDecision =
                    resolveInitialStopDecision(
                        request = request,
                        signal = effectiveSignal,
                        executionIntent = executionIntent,
                        entryArchetypePolicy = entryArchetypePolicy,
                    )
                val entryContext =
                    resolveEntryContextForOrderIntent(
                        request = request,
                        signal = effectiveSignal,
                        executionIntent = executionIntent,
                    )
                request.dependencies.futuresLiveExecutionService.applySignal(
                    FuturesLiveExecutionService.Request(
                        symbol = request.request.config.symbol,
                        dryRunEnabled = request.request.config.futuresLiveDryRunEnabled,
                        portfolio = request.trackContext.currentPortfolio,
                        signal = effectiveSignal,
                        riskDecision = effectiveFuturesRiskDecision,
                        latestPrice = request.request.latestPrice,
                        tradeAllocationPercent = effectiveTradeAllocationPercent,
                        tradingFeePercent = request.dependencies.tradingCostConfig.tradingFeePercent,
                        slippagePercent = request.dependencies.tradingCostConfig.slippagePercent,
                        maxLeverage = request.request.config.futuresMaxLeverage,
                        requireExchangeStopLoss = request.request.config.futuresRequireExchangeStopLoss,
                        stopLossPercent = initialStopDecision.stopLossPercent,
                        stopTriggerPrice = stopTriggerPrice,
                        tpSlExchangeSyncEnabled = request.request.futuresTpSlConfig.syncStopOrdersEnabled,
                        replaceProtectiveStopBeforeSubmit = replaceProtectiveStopBeforeSubmit,
                        maxNotionalEuro = request.request.config.futuresMaxNotionalEuro,
                        maxDailyLossEuro = request.request.config.futuresMaxDailyLossEuro,
                        entryRegime = entryContext?.regime,
                        entryRangeBias = entryContext?.rangeBias,
                        entryRangeNeutralContext = entryContext?.rangeNeutralContext,
                        initialStopLossPercent = initialStopDecision.stopLossPercent,
                        initialStopReason = initialStopDecision.reason.name,
                        entryArchetypePolicyId = entryArchetypePolicy?.policyId?.name,
                        entryConfidenceV3Verdict = entryConfidenceShadow?.v3Outcome?.verdict?.name,
                        entryTrendStabilityScore = entryConfidenceShadow?.trendStabilityScore,
                        executionIntent = executionIntent,
                        executionApproval = effectiveExecutionApproval,
                    ),
                )
            } else if (futuresLiveEnabled) {
                BotLogger.info(
                    "FUTURES_LIVE execution is disabled by config; returning no-op result " +
                        "(futuresLiveEnabled=true, futuresLiveExecutionEnabled=false).",
                )
                PaperTradeResult(portfolio = request.trackContext.currentPortfolio)
            } else {
                request.dependencies.paperPortfolioService.applySignal(
                    portfolio = request.trackContext.currentPortfolio,
                    signal = request.strategyDecision.signal,
                    riskDecision = request.riskDecision,
                    latestPrice = request.request.latestPrice,
                    tradeAllocationPercent = request.effectiveTradeAllocationPercent,
                    tradingFeePercent = request.dependencies.tradingCostConfig.tradingFeePercent,
                    slippagePercent = request.dependencies.tradingCostConfig.slippagePercent,
                )
            }
        recordPositionGuardianHandoffIfNeeded(
            request = request,
            signal = effectiveSignal,
            executionIntent = executionIntent,
            executionApproval = effectiveExecutionApproval,
            tradeResult = tradeResult,
            stopTriggerPrice = stopTriggerPrice,
        )
        if (tradeResult.futuresPartialTpSkippedSmallPosition && futuresLifecycleManager != null) {
            applySmallPositionProfitLockAfterSkippedPartialTp(
                request = request,
                futuresLifecycleManager = futuresLifecycleManager,
            )
            lifecycleExitReason = "TPSL_SMALL_POSITION_PROFIT_LOCK"
        }
        if (protectionConfirmationDirective?.confirmPreTp1ProfitLockOnSuccess == true && futuresLifecycleManager != null) {
            confirmPreTp1ProfitLockIfStopUpdated(
                request = request,
                futuresLifecycleManager = futuresLifecycleManager,
                directive = protectionConfirmationDirective,
                tradeResult = tradeResult,
            )
        }
        if (protectionConfirmationDirective?.confirmRunnerProtectionOnSuccess == true && futuresLifecycleManager != null) {
            confirmRunnerProtectionIfStopUpdated(
                request = request,
                futuresLifecycleManager = futuresLifecycleManager,
                directive = protectionConfirmationDirective,
                tradeResult = tradeResult,
            )
        }
        if (executionIntent == FuturesExecutionIntent.PARTIAL_TP &&
            !tradeResult.futuresPartialTpSkippedSmallPosition &&
            (tradeResult.futuresLifecycleCloseExecutedQty ?: 0.0) > 0.0 &&
            futuresLifecycleManager != null
        ) {
            applyProfitLockAfterPartialTp(
                request = request,
                futuresLifecycleManager = futuresLifecycleManager,
            )
            lifecycleExitReason = "TPSL_POST_PARTIAL_PROFIT_LOCK"
        }
        if (futuresLiveEnabled) {
            BotLogger.info(
                "Futures paper telemetry: stopTriggered=${tradeResult.futuresStopTriggered}, " +
                    "leveragedAllocation=${"%.2f".format(tradeResult.futuresLeveragedAllocationPercent ?: 0.0)}%, " +
                    "notionalCapHit=${tradeResult.futuresNotionalCapHit}, " +
                    "dailyLossBlocked=${tradeResult.futuresDailyLossBlocked}, " +
                    "signal=${effectiveSignal.name}, executionApproval=${effectiveExecutionApproval.name}",
            )
        }
        val finalTradeAllocationPercent =
            request.riskDecision.tradeAllocationPercentOverride
                ?: effectiveTradeAllocationPercent
        val updatedPortfolio = tradeResult.portfolio
        val updatedBtcExposurePercent = btcExposurePercent(updatedPortfolio)
        val persistedPortfolio = runtimePortfolioSnapshot(request.request, updatedPortfolio)
        val effectiveStrategyDecision =
            request.strategyDecision.copy(
                signal = effectiveSignal,
                reason = request.strategyDecision.reason,
            )
        val decisionRecord =
            TrackDecisionPersister.persist(
                TrackDecisionPersister.PersistRequest(
                    request = request.request,
                    strategyDecision = effectiveStrategyDecision,
                    riskDecision = effectiveFuturesRiskDecision,
                    tradeResult = tradeResult,
                    finalTradeAllocationPercent = finalTradeAllocationPercent,
                    updatedPortfolio = updatedPortfolio,
                    persistedPortfolio = persistedPortfolio,
                    dependencies = request.dependencies,
                    btcExposurePercent = btcExposurePercent,
                    futuresLifecycleExitReason = lifecycleExitReason,
                ),
            )

        return ExecuteResult(
            decisionRecord = decisionRecord,
            tradeResult = tradeResult,
            updatedPortfolio = updatedPortfolio,
            updatedBtcExposurePercent = updatedBtcExposurePercent,
        )
    }

    private data class EntryConfidenceShadow(
        val outcome: EntryConfidenceEvaluator.Outcome,
        val v1Outcome: EntryConfidenceV1Evaluator.Outcome,
        val v2Outcome: EntryConfidenceV2Evaluator.Outcome,
        val v3Outcome: EntryConfidenceV3Evaluator.Outcome?,
        val v3SellLooserOutcome: EntryConfidenceV3Evaluator.Outcome?,
        val rangeBearishDriftBuyConfirmation: RangeBearishDriftBuyConfirmationEvaluator.Outcome?,
        val rangeNeutralLowerEdgeBuyConfirmation: RangeNeutralLowerEdgeBuyConfirmationEvaluator.Outcome?,
        val missedRangeExpansionOpportunity: MissedRangeExpansionOpportunityEvaluator.Outcome?,
        val longReclaimExpansionOpportunity: LongReclaimExpansionOpportunityEvaluator.Outcome?,
        val trendStabilityScore: Double,
        val priorDriftPercent: Double?,
        val shortDriftPercent: Double?,
    )

    private data class EntryContext(
        val regime: String?,
        val rangeBias: String?,
        val rangeNeutralContext: String?,
    )

    private fun recordPositionGuardianHandoffIfNeeded(
        request: ExecuteRequest,
        signal: TradeSignal,
        executionIntent: FuturesExecutionIntent,
        executionApproval: FuturesExecutionApproval,
        tradeResult: PaperTradeResult,
        stopTriggerPrice: Double?,
    ) {
        val guardianConfig = request.request.config.positionGuardianRuntimeConfig
        if (!guardianConfig.enabled) return
        if (executionIntent != FuturesExecutionIntent.NORMAL_ENTRY) return
        if (executionApproval != FuturesExecutionApproval.ENTRY_APPROVED) return
        if (!tradeResult.futuresOrderSubmitted) return

        val side = tradeResult.futuresPositionSide ?: positionSide(signal) ?: return
        val quantity = tradeResult.futuresExecutedQuantity?.let { kotlin.math.abs(it) } ?: return
        if (quantity <= 0.0) return

        val entryPrice = tradeResult.futuresEntryPrice ?: request.request.latestPrice
        if (entryPrice <= 0.0) return

        val now = request.request.currentTimestamp
        val orderId = tradeResult.futuresOrderId
        val guardianId =
            listOfNotNull(
                request.request.track.portfolioId,
                request.request.config.symbol,
                orderId ?: now.toString(),
            ).joinToString(separator = "#")
        val currentStopPrice = tradeResult.futuresInitialStopPrice ?: stopTriggerPrice
        val guardianState =
            PositionGuardianState(
                guardianId = guardianId,
                trackId = request.request.track.portfolioId,
                symbol = request.request.config.symbol,
                side = side,
                entryPrice = entryPrice,
                quantity = quantity,
                openedAt = now,
                sourceOrderId = orderId,
                currentStopPrice = currentStopPrice,
                lastSubmittedStopPrice = currentStopPrice,
                updatedAt = now,
            )
        request.dependencies.positionGuardianStateRepository.save(guardianState)
        BotLogger.info(
            "POSITION_GUARDIAN handoff saved: guardianId=$guardianId, track=${request.request.track.portfolioId}, " +
                "symbol=${request.request.config.symbol}, side=$side, entry=${"%.2f".format(entryPrice)}, " +
                "qty=${"%.8f".format(quantity)}, stop=${currentStopPrice ?: "unknown"}, orderId=${orderId ?: "unknown"}",
        )
    }

    private fun positionSide(signal: TradeSignal): String? =
        when (signal) {
            TradeSignal.WOULD_BUY -> "LONG"
            TradeSignal.WOULD_SELL -> "SHORT"
            else -> null
        }

    private fun EntryConfidenceShadow?.toLifecycleQualityContext(riskDecision: RiskDecision): FuturesLifecycleManager.QualityContext? {
        if (this == null && riskDecision.approved) return null
        return FuturesLifecycleManager.QualityContext(
            riskApproved = riskDecision.approved,
            riskReason = riskDecision.reason.takeIf { it.isNotBlank() },
            v3Verdict = this?.v3Outcome?.verdict?.name,
            v3Band = this?.v3Outcome?.band?.name,
        )
    }

    private data class EntryConfidenceShadowPersistenceRequest(
        val executeRequest: ExecuteRequest,
        val signal: TradeSignal,
        val shadow: EntryConfidenceShadow,
        val entryArchetypePolicy: EntryArchetypePolicyEvaluator.Outcome?,
        val riskDecision: RiskDecision,
        val executionIntent: FuturesExecutionIntent,
        val executionApproval: FuturesExecutionApproval,
        val tradeResult: PaperTradeResult,
        val orderSubmittedOverride: Boolean? = null,
    )

    private fun evaluateEntryConfidenceShadow(
        futuresLiveExecutionEnabled: Boolean,
        request: ExecuteRequest,
        signal: TradeSignal,
        executionIntent: FuturesExecutionIntent,
        riskDecision: RiskDecision,
        missedRangeExpansionOpportunity: MissedRangeExpansionOpportunityEvaluator.Outcome? = null,
    ): EntryConfidenceShadow? {
        val eligible =
            futuresLiveExecutionEnabled &&
                executionIntent == FuturesExecutionIntent.NORMAL_ENTRY &&
                (signal == TradeSignal.WOULD_BUY || signal == TradeSignal.WOULD_SELL || request.isHighVolatilityPauseGrid())
        if (!eligible) return null
        val outcome =
            EntryConfidenceEvaluator.evaluate(
                EntryConfidenceEvaluator.Input(
                    signal = signal,
                    marketRegime = request.request.marketRegime,
                    indicators = request.request.indicators,
                    latestPrice = request.request.latestPrice,
                    volatilityThresholdPercent = request.request.config.volatilityThresholdPercent,
                    volatilityScoreThresholdPercent =
                        request.request.config.entryConfidenceVolatilityThresholdPercent,
                ),
            )
        val trendStabilityScore = trendStabilityScore(request)
        val v1Outcome =
            EntryConfidenceV1Evaluator.evaluate(
                EntryConfidenceV1Evaluator.Input(
                    signal = signal,
                    v0Outcome = outcome,
                    trendStabilityScore = trendStabilityScore,
                    trendStabilityMinScore = request.request.config.trendStabilityMinScore,
                ),
            )
        val trendContext =
            TrendContextTelemetryCalculator.calculate(
                candles = request.request.candles,
                indicators = request.request.indicators,
                regime = request.request.marketRegime,
                latestPrice = request.request.latestPrice,
                interval = request.request.config.interval,
            )
        val v2Outcome =
            EntryConfidenceV2Evaluator.evaluate(
                EntryConfidenceV2Evaluator.Input(
                    signal = signal,
                    marketRegime = request.request.marketRegime,
                    rangeBias = request.request.rangeBias,
                    v1Outcome = v1Outcome,
                    trendStabilityScore = trendStabilityScore,
                    priorDriftPercent = trendContext.priorDriftPercent,
                    shortDriftPercent = trendContext.shortDriftPercent,
                ),
            )
        val v3Input =
            EntryConfidenceV3Evaluator.Input(
                signal = signal,
                marketRegime = request.request.marketRegime,
                rangeBias = request.request.rangeBias,
                v2Outcome = v2Outcome,
                priorDriftPercent = trendContext.priorDriftPercent,
                shortDriftPercent = trendContext.shortDriftPercent,
                softFollowThrough = request.request.config.entryConfidenceFollowThroughSoftEnabled,
            )
        val v3Outcome =
            if (request.request.config.entryConfidenceShadowPersistEnabled) {
                EntryConfidenceV3Evaluator.evaluate(v3Input)
            } else {
                null
            }
        val v3SellLooserOutcome =
            if (request.request.config.entryConfidenceShadowPersistEnabled) {
                EntryConfidenceV3Evaluator.evaluate(
                    // Pinned to today's veto so this recorded series stays comparable with its own
                    // history. The experiment moves the CURRENT profile only.
                    input = v3Input.copy(softFollowThrough = false),
                    profile = EntryConfidenceV3Evaluator.Profile.SELL_LOOSER_SHADOW,
                )
            } else {
                null
            }
        val rangeBearishDriftBuyConfirmation =
            if (request.request.config.entryConfidenceShadowPersistEnabled) {
                RangeBearishDriftBuyConfirmationEvaluator.evaluate(
                    RangeBearishDriftBuyConfirmationEvaluator.Input(
                        signal = signal,
                        marketRegime = request.request.marketRegime,
                        rangeBias = request.request.rangeBias,
                        latestPrice = request.request.latestPrice,
                        indicators = request.request.indicators,
                        v3Verdict = v3Outcome?.verdict,
                        shortDriftPercent = trendContext.shortDriftPercent,
                    ),
                )
            } else {
                null
            }
        val rangeNeutralLowerEdgeBuyConfirmation =
            if (request.request.config.entryConfidenceShadowPersistEnabled) {
                val rangeNeutralContext =
                    RangeNeutralContextTelemetryCalculator.calculate(
                        RangeNeutralContextTelemetryCalculator.Input(
                            signal = signal,
                            regime = request.request.marketRegime,
                            rangeBias = request.request.rangeBias,
                            candles = request.request.candles,
                            indicators = request.request.indicators,
                            latestPrice = request.request.latestPrice,
                            rangePositionPercent = request.strategyDecision.rangePositionPercent,
                        ),
                    )
                RangeNeutralLowerEdgeBuyConfirmationEvaluator.evaluate(
                    RangeNeutralLowerEdgeBuyConfirmationEvaluator.Input(
                        signal = signal,
                        marketRegime = request.request.marketRegime,
                        rangeBias = request.request.rangeBias,
                        rangeNeutralContext = rangeNeutralContext,
                        shortDriftPercent = trendContext.shortDriftPercent,
                    ),
                )
            } else {
                null
            }
        val longReclaimExpansionOpportunity =
            if (request.request.config.entryConfidenceShadowPersistEnabled) {
                LongReclaimExpansionOpportunityEvaluator.evaluate(
                    LongReclaimExpansionOpportunityEvaluator.Input(
                        signal = signal,
                        marketRegime = request.request.marketRegime,
                        rangeBias = request.request.rangeBias,
                        latestPrice = request.request.latestPrice,
                        indicators = request.request.indicators,
                        candles = request.request.candles,
                        rangePositionPercent = request.strategyDecision.rangePositionPercent,
                        v3Verdict = v3Outcome?.verdict,
                        v3Reasons = v3Outcome?.reasons.orEmpty(),
                        shortDriftPercent = trendContext.shortDriftPercent,
                    ),
                ).takeIf { it.eligible }
            } else {
                null
            }
        BotLogger.info(
            "ENTRY_CONFIDENCE shadow: track=${request.request.track.portfolioId}, " +
                "signal=${signal.name}, regime=${request.request.marketRegime.name}, " +
                "riskApproved=${riskDecision.approved}, actualLeverage=${"%.2f".format(request.request.config.futuresMaxLeverage)}, " +
                "v0SuggestedLeverage=${"%.2f".format(outcome.suggestedLeverage)}, " +
                "v1SuggestedLeverage=${"%.2f".format(v1Outcome.suggestedLeverage)}, " +
                "v2SuggestedLeverage=${"%.2f".format(v2Outcome.suggestedLeverage)}, " +
                "trendStability=${"%.1f".format(trendStabilityScore)}, v0=${outcome.summary}, " +
                "v1=${v1Outcome.summary}, " +
                "v2=${v2Outcome.summary}, " +
                "v3=${v3Outcome?.summary ?: "disabled"}, " +
                "v3SellLooser=${v3SellLooserOutcome?.summary ?: "disabled"}, " +
                "rangeBearishDriftBuyConfirmation=${rangeBearishDriftBuyConfirmation?.summary ?: "disabled"}, " +
                "rangeNeutralLowerEdgeBuyConfirmation=${rangeNeutralLowerEdgeBuyConfirmation?.summary ?: "disabled"}, " +
                "missedRangeExpansionOpportunity=${missedRangeExpansionOpportunity?.summary ?: "disabled"}, " +
                "longReclaimExpansionOpportunity=${longReclaimExpansionOpportunity?.summary ?: "disabled"}, " +
                "v1BandDisagreesWithV0=${v1Outcome.bandDisagreesWithV0}, " +
                "v1DowngradedV0Strong=${v1Outcome.v0StrongDowngraded}, " +
                "v2BandDisagreesWithV1=${v2Outcome.bandDisagreesWithV1}, " +
                "v2DowngradedV1Strong=${v2Outcome.v1StrongDowngraded}, " +
                "v3BandDisagreesWithV2=${v3Outcome?.bandDisagreesWithV2}, " +
                "v3DowngradedV2Strong=${v3Outcome?.v2StrongDowngraded}",
        )
        return EntryConfidenceShadow(
            outcome = outcome,
            v1Outcome = v1Outcome,
            v2Outcome = v2Outcome,
            v3Outcome = v3Outcome,
            v3SellLooserOutcome = v3SellLooserOutcome,
            rangeBearishDriftBuyConfirmation = rangeBearishDriftBuyConfirmation,
            rangeNeutralLowerEdgeBuyConfirmation = rangeNeutralLowerEdgeBuyConfirmation,
            missedRangeExpansionOpportunity = missedRangeExpansionOpportunity,
            longReclaimExpansionOpportunity = longReclaimExpansionOpportunity,
            trendStabilityScore = trendStabilityScore,
            priorDriftPercent = trendContext.priorDriftPercent,
            shortDriftPercent = trendContext.shortDriftPercent,
        )
    }

    private fun evaluateMissedRangeExpansionOpportunityShadow(request: ExecuteRequest): MissedRangeExpansionOpportunityEvaluator.Outcome? {
        if (!request.request.config.entryConfidenceShadowPersistEnabled) return null
        val trendContext =
            TrendContextTelemetryCalculator.calculate(
                candles = request.request.candles,
                indicators = request.request.indicators,
                regime = request.request.marketRegime,
                latestPrice = request.request.latestPrice,
                interval = request.request.config.interval,
            )
        return MissedRangeExpansionOpportunityEvaluator
            .evaluate(
                MissedRangeExpansionOpportunityEvaluator.Input(
                    signal = request.strategyDecision.signal,
                    marketRegime = request.request.marketRegime,
                    latestPrice = request.request.latestPrice,
                    indicators = request.request.indicators,
                    candles = request.request.candles,
                    rangePositionPercent = request.strategyDecision.rangePositionPercent,
                    shortDriftPercent = trendContext.shortDriftPercent,
                ),
            ).takeIf { it.eligible }
    }

    private fun evaluateEntryArchetypePolicy(
        request: ExecuteRequest,
        signal: TradeSignal,
        shadow: EntryConfidenceShadow?,
    ): EntryArchetypePolicyEvaluator.Outcome? {
        if (shadow?.v3Outcome == null) return null
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                EntryArchetypePolicyEvaluator.Input(
                    enabled = request.request.config.entryArchetypePolicyEnabled,
                    liveEnforcementEnabled = request.request.config.entryArchetypePolicyLiveEnforcementEnabled,
                    symbol = request.request.config.symbol,
                    signal = signal,
                    marketRegime = request.request.marketRegime,
                    rangeBias = request.request.rangeBias,
                    v2Outcome = shadow.v2Outcome,
                    v3Outcome = shadow.v3Outcome,
                    v3SellLooserOutcome = shadow.v3SellLooserOutcome,
                    rangeBearishDriftBuyConfirmation = shadow.rangeBearishDriftBuyConfirmation,
                    priorDriftPercent = shadow.priorDriftPercent,
                    shortDriftPercent = shadow.shortDriftPercent,
                    trendStabilityScore = shadow.trendStabilityScore,
                    distanceToRecentLowPercent =
                        shadow.rangeBearishDriftBuyConfirmation?.distanceToRecentLowPercent,
                    rangeLocationScore = shadow.outcome.components.rangeLocationScore,
                    missedRangeExpansionOpportunity = shadow.missedRangeExpansionOpportunity,
                ),
            )
        if (outcome.policyId != EntryArchetypePolicyEvaluator.PolicyId.BASELINE) {
            BotLogger.info(
                "ENTRY_ARCHETYPE_POLICY decision: track=${request.request.track.portfolioId}, " +
                    "symbol=${request.request.config.symbol}, signal=${signal.name}, " +
                    "regime=${request.request.marketRegime.name}, " +
                    "rangeBias=${request.request.rangeBias?.name ?: "NONE"}, ${outcome.summary}",
            )
        }
        return outcome
    }

    private fun ExecuteRequest.isHighVolatilityPauseGrid(): Boolean =
        strategyDecision.signal == TradeSignal.PAUSE_GRID &&
            request.marketRegime == MarketRegime.HIGH_VOLATILITY

    private fun shouldBlockNormalEntryByTradingFlag(
        request: ExecuteRequest,
        executionIntent: FuturesExecutionIntent,
        signal: TradeSignal,
    ): Boolean {
        if (request.request.config.tradingEnabled) return false
        if (executionIntent != FuturesExecutionIntent.NORMAL_ENTRY) return false
        return signal == TradeSignal.WOULD_BUY || signal == TradeSignal.WOULD_SELL
    }

    private fun resolveInitialStopDecision(
        request: ExecuteRequest,
        signal: TradeSignal,
        executionIntent: FuturesExecutionIntent,
        entryArchetypePolicy: EntryArchetypePolicyEvaluator.Outcome?,
    ): FuturesInitialStopPolicy.Decision {
        val config = request.request.config
        val initialStopConfig = request.request.futuresInitialStopConfig
        if (executionIntent != FuturesExecutionIntent.NORMAL_ENTRY) {
            return FuturesInitialStopPolicy.Decision(
                stopLossPercent = config.futuresStopLossPercent,
                reason = FuturesInitialStopPolicy.Reason.DEFAULT_NO_CONTEXT_MATCH,
            )
        }
        val rangeNeutralContext = rangeNeutralContext(request)
        val decision =
            FuturesInitialStopPolicy.evaluate(
                FuturesInitialStopPolicy.Input(
                    enabled = initialStopConfig.enabled,
                    defaultStopLossPercent = config.futuresStopLossPercent,
                    rangeNeutralLowerEdgeBuyStopLossPercent =
                        initialStopConfig.rangeNeutralLowerEdgeBuyStopLossPercent,
                    rangeDriftReversalStopLossPercent = initialStopConfig.rangeDriftReversalStopLossPercent,
                    rangeDriftContinuationStopLossPercent =
                        initialStopConfig.rangeDriftContinuationStopLossPercent,
                    ethBullishDriftBuyWeakFollowThroughProbationStopLossPercent =
                        initialStopConfig.ethBullishDriftBuyWeakFollowThroughProbationStopLossPercent,
                    signal = signal,
                    regime = request.request.marketRegime,
                    rangeBias = request.request.rangeBias,
                    rangeNeutralContext = rangeNeutralContext,
                    entryArchetypePolicyId = entryArchetypePolicy?.policyId?.name,
                    bullishDriftBuyContinuationEnabled = initialStopConfig.bullishDriftBuyContinuationEnabled,
                ),
            )
        if (signal == TradeSignal.WOULD_BUY || signal == TradeSignal.WOULD_SELL) {
            BotLogger.info(
                "FUTURES_INITIAL_STOP policy: track=${request.request.track.portfolioId}, " +
                    "symbol=${config.symbol}, signal=${signal.name}, regime=${request.request.marketRegime.name}, " +
                    "rangeBias=${request.request.rangeBias?.name ?: "NONE"}, " +
                    "rangeNeutralContext=${rangeNeutralContext ?: "NONE"}, " +
                    "stopLossPercent=${"%.2f".format(decision.stopLossPercent)}, reason=${decision.reason.name}",
            )
        }
        return decision
    }

    private fun resolveSnapshotSyncContext(
        request: ExecuteRequest,
        snapshot: FuturesLiveExecutionService.AccountSnapshot,
    ): FuturesLifecycleManager.SnapshotSyncContext {
        val liveContext =
            FuturesLifecycleManager.SnapshotSyncContext(
                latestPrice = request.request.latestPrice,
                regime = request.request.marketRegime,
                rangeBias = request.request.rangeBias,
                rangeNeutralContext = rangeNeutralContext(request),
            )
        val lifecycleState =
            request.dependencies.futuresLifecycleStateRepository.load(
                trackId = request.request.track.portfolioId,
                symbol = request.request.config.symbol,
            )
        if (lifecycleState != null) return liveContext
        val position =
            snapshot.positions.firstOrNull {
                TrackSymbolMatcher.matchesInstrument(
                    venueSymbol = it.symbol,
                    configSymbol = request.request.config.symbol,
                    venueProductId = request.request.config.futuresProductId,
                ) &&
                    kotlin.math.abs(it.positionAmt) > 0.0
            } ?: return liveContext
        val side = if (position.positionAmt > 0.0) OrderSide.BUY else OrderSide.SELL
        val intent = latestEntryContextIntent(request, side) ?: return liveContext
        val intentRegime = intent.entryRegime?.let(::marketRegimeOrNull)
        val intentRangeBias = intent.entryRangeBias?.let(::rangeBiasOrNull)
        val resolvedContext =
            liveContext.copy(
                regime = intentRegime ?: liveContext.regime,
                rangeBias = intentRangeBias ?: liveContext.rangeBias,
                rangeNeutralContext = intent.entryRangeNeutralContext ?: liveContext.rangeNeutralContext,
            )
        BotLogger.info(
            "FUTURES_LIFECYCLE snapshot sync using entry intent context: " +
                "track=${request.request.track.portfolioId}, symbol=${request.request.config.symbol}, " +
                "side=${side.name}, intentId=${intent.intentId}, " +
                "entryRegime=${resolvedContext.regime?.name ?: "NONE"}, " +
                "entryRangeBias=${resolvedContext.rangeBias?.name ?: "NONE"}, " +
                "entryRangeNeutralContext=${resolvedContext.rangeNeutralContext ?: "NONE"}",
        )
        return resolvedContext
    }

    private fun latestEntryContextIntent(
        request: ExecuteRequest,
        side: OrderSide,
    ): OrderIntent? =
        request.dependencies.orderIntentRepository
            .findAll(request.request.config.symbol)
            .asSequence()
            .filter { it.executionMode == request.request.executionMode }
            .filter { it.side == side }
            .filter { it.status in ENTRY_CONTEXT_ORDER_STATUSES }
            .filter { it.hasEntryContext() }
            .maxByOrNull { it.createdAt }

    private fun OrderIntent.hasEntryContext(): Boolean =
        !entryRegime.isNullOrBlank() ||
            !entryRangeBias.isNullOrBlank() ||
            !entryRangeNeutralContext.isNullOrBlank()

    private fun resolveEntryContextForOrderIntent(
        request: ExecuteRequest,
        signal: TradeSignal,
        executionIntent: FuturesExecutionIntent,
    ): EntryContext? {
        if (executionIntent != FuturesExecutionIntent.NORMAL_ENTRY) return null
        if (signal != TradeSignal.WOULD_BUY && signal != TradeSignal.WOULD_SELL) return null
        return EntryContext(
            regime = request.request.marketRegime.name,
            rangeBias = request.request.rangeBias?.name,
            rangeNeutralContext = rangeNeutralContext(request),
        )
    }

    private fun marketRegimeOrNull(value: String): MarketRegime? = runCatching { MarketRegime.valueOf(value) }.getOrNull()

    private fun rangeBiasOrNull(value: String): RangeBias? = runCatching { RangeBias.valueOf(value) }.getOrNull()

    private fun rangeNeutralContext(request: ExecuteRequest): String? =
        RangeNeutralContextTelemetryCalculator.calculate(
            RangeNeutralContextTelemetryCalculator.Input(
                signal = request.strategyDecision.signal,
                regime = request.request.marketRegime,
                rangeBias = request.request.rangeBias,
                candles = request.request.candles,
                indicators = request.request.indicators,
                latestPrice = request.request.latestPrice,
                rangePositionPercent = request.strategyDecision.rangePositionPercent,
            ),
        )?.context?.name

    private fun applySmallPositionProfitLockAfterSkippedPartialTp(
        request: ExecuteRequest,
        futuresLifecycleManager: FuturesLifecycleManager,
    ) {
        val directive =
            futuresLifecycleManager.markSmallPositionPartialTpSkipped(
                FuturesLifecycleManager.SmallPositionProfitLockRequest(
                    trackId = request.request.track.portfolioId,
                    symbol = request.request.config.symbol,
                    latestPrice = request.request.latestPrice,
                    regime = request.request.marketRegime,
                    tpSlConfig = request.request.futuresTpSlConfig,
                    now = request.request.currentTimestamp,
                ),
            ) ?: return
        BotLogger.info(
            "FUTURES_TPSL small-position profit-lock apply: track=${request.request.track.portfolioId}, " +
                "signal=${directive.overrideSignal.name}, stop=${"%.2f".format(directive.stopPrice ?: 0.0)}",
        )
        request.dependencies.futuresLiveExecutionService.applySignal(
            FuturesLiveExecutionService.Request(
                symbol = request.request.config.symbol,
                dryRunEnabled = request.request.config.futuresLiveDryRunEnabled,
                portfolio = request.trackContext.currentPortfolio,
                signal = directive.overrideSignal,
                riskDecision = RiskDecision(approved = true, reason = "Small-position TP1 profit-lock"),
                latestPrice = request.request.latestPrice,
                tradeAllocationPercent = directive.tradeAllocationPercentOverride,
                tradingFeePercent = request.dependencies.tradingCostConfig.tradingFeePercent,
                slippagePercent = request.dependencies.tradingCostConfig.slippagePercent,
                maxLeverage = request.request.config.futuresMaxLeverage,
                requireExchangeStopLoss = request.request.config.futuresRequireExchangeStopLoss,
                stopLossPercent = request.request.config.futuresStopLossPercent,
                stopTriggerPrice = directive.stopPrice,
                tpSlExchangeSyncEnabled = request.request.futuresTpSlConfig.syncStopOrdersEnabled,
                replaceProtectiveStopBeforeSubmit = directive.replaceProtectiveStopBeforeSubmit,
                maxNotionalEuro = request.request.config.futuresMaxNotionalEuro,
                maxDailyLossEuro = request.request.config.futuresMaxDailyLossEuro,
                executionIntent = directive.executionIntent,
                executionApproval = FuturesExecutionApproval.ENTRY_APPROVED,
            ),
        )
    }

    private fun applyProfitLockAfterPartialTp(
        request: ExecuteRequest,
        futuresLifecycleManager: FuturesLifecycleManager,
    ) {
        val directive =
            futuresLifecycleManager.recommendProfitLockAfterPartialTp(
                FuturesLifecycleManager.PostPartialTpProfitLockRequest(
                    trackId = request.request.track.portfolioId,
                    symbol = request.request.config.symbol,
                    latestPrice = request.request.latestPrice,
                    regime = request.request.marketRegime,
                    tpSlConfig = request.request.futuresTpSlConfig,
                    now = request.request.currentTimestamp,
                ),
            ) ?: return
        BotLogger.info(
            "FUTURES_TPSL post-partial profit-lock apply: track=${request.request.track.portfolioId}, " +
                "signal=${directive.overrideSignal.name}, stop=${"%.2f".format(directive.stopPrice ?: 0.0)}",
        )
        request.dependencies.futuresLiveExecutionService.applySignal(
            FuturesLiveExecutionService.Request(
                symbol = request.request.config.symbol,
                dryRunEnabled = request.request.config.futuresLiveDryRunEnabled,
                portfolio = request.trackContext.currentPortfolio,
                signal = directive.overrideSignal,
                riskDecision = RiskDecision(approved = true, reason = "Post-TP1 runner profit-lock"),
                latestPrice = request.request.latestPrice,
                tradeAllocationPercent = directive.tradeAllocationPercentOverride,
                tradingFeePercent = request.dependencies.tradingCostConfig.tradingFeePercent,
                slippagePercent = request.dependencies.tradingCostConfig.slippagePercent,
                maxLeverage = request.request.config.futuresMaxLeverage,
                requireExchangeStopLoss = request.request.config.futuresRequireExchangeStopLoss,
                stopLossPercent = request.request.config.futuresStopLossPercent,
                stopTriggerPrice = directive.stopPrice,
                tpSlExchangeSyncEnabled = request.request.futuresTpSlConfig.syncStopOrdersEnabled,
                replaceProtectiveStopBeforeSubmit = directive.replaceProtectiveStopBeforeSubmit,
                maxNotionalEuro = request.request.config.futuresMaxNotionalEuro,
                maxDailyLossEuro = request.request.config.futuresMaxDailyLossEuro,
                executionIntent = directive.executionIntent,
                executionApproval = FuturesExecutionApproval.ENTRY_APPROVED,
            ),
        )
    }

    private fun confirmPreTp1ProfitLockIfStopUpdated(
        request: ExecuteRequest,
        futuresLifecycleManager: FuturesLifecycleManager,
        directive: FuturesLifecycleManager.TpSlDirective,
        tradeResult: PaperTradeResult,
    ) {
        val stopPrice = directive.stopPrice ?: return
        if (!tradeResult.futuresProtectiveStopUpdated) {
            BotLogger.info(
                "PRE_TP1_PROFIT_LOCK not activated: track=${request.request.track.portfolioId}, " +
                    "symbol=${request.request.config.symbol}, stop update did not complete",
            )
            return
        }
        futuresLifecycleManager.markPreTp1ProfitLockActivated(
            FuturesLifecycleManager.PreTp1ProfitLockActivationRequest(
                trackId = request.request.track.portfolioId,
                symbol = request.request.config.symbol,
                stopPrice = stopPrice,
                tpSlConfig = request.request.futuresTpSlConfig,
                triggerPercent = directive.protectionTriggerPercent,
                stopOffsetPercent = directive.protectionStopOffsetPercent,
                now = request.request.currentTimestamp,
            ),
        )
    }

    private fun confirmRunnerProtectionIfStopUpdated(
        request: ExecuteRequest,
        futuresLifecycleManager: FuturesLifecycleManager,
        directive: FuturesLifecycleManager.TpSlDirective,
        tradeResult: PaperTradeResult,
    ) {
        val stopPrice = directive.stopPrice ?: return
        if (!tradeResult.futuresProtectiveStopUpdated) {
            BotLogger.info(
                "RUNNER_ONLY_PROTECTION not activated: track=${request.request.track.portfolioId}, " +
                    "symbol=${request.request.config.symbol}, stop update did not complete",
            )
            return
        }
        futuresLifecycleManager.markRunnerProtectionActivated(
            FuturesLifecycleManager.PreTp1ProfitLockActivationRequest(
                trackId = request.request.track.portfolioId,
                symbol = request.request.config.symbol,
                stopPrice = stopPrice,
                tpSlConfig = request.request.futuresTpSlConfig,
                triggerPercent = directive.protectionTriggerPercent,
                stopOffsetPercent = directive.protectionStopOffsetPercent,
                now = request.request.currentTimestamp,
            ),
        )
    }

    private fun trendStabilityScore(request: ExecuteRequest): Double =
        TrendStabilityScorer(request.request.config.trendStabilityConfig())
            .score(
                indicators = request.request.indicators,
                latestPrice = request.request.latestPrice,
                trendUpStreak = trendUpStreak(request.trackContext.cooldownRecords),
            )

    private fun trendUpStreak(records: List<DecisionRecord>): Int =
        records
            .asReversed()
            .takeWhile { it.marketRegime == MarketRegime.TREND_UP.name }
            .count()

    private fun isRiskReducingCloseIntent(executionIntent: FuturesExecutionIntent): Boolean =
        executionIntent == FuturesExecutionIntent.LIFECYCLE_CLOSE ||
            executionIntent == FuturesExecutionIntent.PARTIAL_TP ||
            executionIntent == FuturesExecutionIntent.STOP_UPDATE ||
            executionIntent == FuturesExecutionIntent.TRAIL_UPDATE

    private fun selectFuturesRiskDecision(
        venueScopedRiskEnabled: Boolean,
        signal: TradeSignal,
        fallback: RiskDecision,
        venueRiskDecisions: List<VenueRiskDecision>,
    ): RiskDecision {
        val eligibleSignal = signal == TradeSignal.WOULD_BUY || signal == TradeSignal.WOULD_SELL
        if (!venueScopedRiskEnabled || !eligibleSignal) {
            return fallback
        }
        return venueRiskDecisions
            .firstOrNull { it.venue == VenueRiskTarget.COINBASE_FUTURES_LIVE }
            ?.decision
            ?: fallback
    }

    private val ENTRY_CONTEXT_ORDER_STATUSES =
        setOf(
            OrderIntentStatus.SUBMITTED,
            OrderIntentStatus.FILLED,
            OrderIntentStatus.PARTIALLY_FILLED,
        )

    private const val V3_CLEAN_ONLY_GATE_MODE = "V3_CLEAN_ONLY"
}
