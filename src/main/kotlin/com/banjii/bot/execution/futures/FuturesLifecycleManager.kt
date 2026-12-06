package com.banjii.bot.execution.futures

import com.banjii.bot.config.AppConfig
import com.banjii.bot.config.FuturesTpSlConfig
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.market.MarketSymbolMatcher
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.FuturesOverlayExitReason
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.FuturesLifecycleState
import com.banjii.bot.persistence.FuturesLifecycleStateRepository
import com.banjii.bot.risk.RangeBias
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class FuturesLifecycleManager(
    private val stateRepository: FuturesLifecycleStateRepository,
    private val tpSlPolicyEngine: FuturesTpSlPolicyEngine = FuturesTpSlPolicyEngine(),
) {
    enum class Side { LONG, SHORT }

    data class Evaluation(
        val overrideSignal: TradeSignal? = null,
        val exitReason: FuturesOverlayExitReason? = null,
    )

    data class QualityContext(
        val riskApproved: Boolean,
        val riskReason: String? = null,
        val v3Verdict: String? = null,
        val v3Band: String? = null,
    )

    data class TpSlDirective(
        val overrideSignal: TradeSignal,
        val executionIntent: FuturesExecutionIntent,
        val tradeAllocationPercentOverride: Double,
        val note: String,
        val stopPrice: Double? = null,
        val replaceProtectiveStopBeforeSubmit: Boolean = false,
        val confirmPreTp1ProfitLockOnSuccess: Boolean = false,
        val confirmRunnerProtectionOnSuccess: Boolean = false,
        val protectionTriggerPercent: Double? = null,
        val protectionStopOffsetPercent: Double? = null,
    )

    data class SmallPositionProfitLockRequest(
        val trackId: String,
        val symbol: String,
        val latestPrice: Double,
        val regime: MarketRegime,
        val tpSlConfig: FuturesTpSlConfig,
        val now: Instant = Instant.now(),
    )

    data class PostPartialTpProfitLockRequest(
        val trackId: String,
        val symbol: String,
        val latestPrice: Double,
        val regime: MarketRegime,
        val tpSlConfig: FuturesTpSlConfig,
        val now: Instant = Instant.now(),
    )

    data class PreTp1ProfitLockActivationRequest(
        val trackId: String,
        val symbol: String,
        val stopPrice: Double,
        val tpSlConfig: FuturesTpSlConfig,
        val triggerPercent: Double? = null,
        val stopOffsetPercent: Double? = null,
        val now: Instant = Instant.now(),
    )

    data class SnapshotSyncContext(
        val latestPrice: Double,
        val regime: MarketRegime? = null,
        val rangeBias: RangeBias? = null,
        val rangeNeutralContext: String? = null,
    )

    fun evaluate(
        trackId: String,
        symbol: String,
        venueProductId: String? = null,
        snapshot: FuturesLiveExecutionService.AccountSnapshot,
        regime: MarketRegime,
        latestPrice: Double,
        config: AppConfig,
        tpSlConfig: FuturesTpSlConfig = FuturesTpSlConfig(),
        currentSignal: TradeSignal? = null,
        qualityContext: QualityContext? = null,
        now: Instant = Instant.now(),
    ): Evaluation {
        if (!config.futuresLifecycleEnabled) return Evaluation()
        val state = stateRepository.load(trackId = trackId, symbol = symbol)
        if (state == null) return Evaluation()
        val position =
            snapshot.positions.firstOrNull {
                symbolsMatch(it.symbol, symbol, venueProductId) && kotlin.math.abs(it.positionAmt) > 0.0
            }
                ?: return Evaluation()
        val lifecycleLatestPrice = lifecycleLatestPrice(position, latestPrice)
        if (lifecycleLatestPrice <= 0.0 || position.entryPrice <= 0.0) return Evaluation()
        val side = if (position.positionAmt > 0.0) Side.LONG else Side.SHORT

        val pnlPercent =
            when (side) {
                Side.LONG -> ((lifecycleLatestPrice - position.entryPrice) / position.entryPrice) * 100.0
                Side.SHORT -> ((position.entryPrice - lifecycleLatestPrice) / position.entryPrice) * 100.0
            }
        val protectedMilestone =
            state.runnerProtectionActivated ||
                state.preTp1ProfitLockActivated ||
                state.stopMovedToProfitLock ||
                state.tp1Reached ||
                state.partialTpTaken ||
                state.partialTpSkippedSmallPosition

        if (config.futuresLifecycleMaxLossPercent > 0.0 && pnlPercent <= -abs(config.futuresLifecycleMaxLossPercent)) {
            return Evaluation(
                overrideSignal = if (side == Side.LONG) TradeSignal.WOULD_SELL else TradeSignal.WOULD_BUY,
                exitReason = FuturesOverlayExitReason.MAX_LOSS_CAP,
            )
        }
        if (config.futuresLifecycleMaxHoldMinutes > 0) {
            val heldMinutes = ChronoUnit.MINUTES.between(state.openedAt, now)
            if (heldMinutes >= config.futuresLifecycleMaxHoldMinutes) {
                return Evaluation(
                    overrideSignal = if (side == Side.LONG) TradeSignal.WOULD_SELL else TradeSignal.WOULD_BUY,
                    exitReason = FuturesOverlayExitReason.STALE_POSITION,
                )
            }
        }
        if (
            config.futuresLifecycleStaleUnprotectedExitEnabled &&
            config.futuresLifecycleStaleUnprotectedMaxHoldMinutes > 0 &&
            !protectedMilestone
        ) {
            val heldMinutes = ChronoUnit.MINUTES.between(state.openedAt, now)
            if (heldMinutes >= config.futuresLifecycleStaleUnprotectedMaxHoldMinutes && pnlPercent <= 0.0) {
                BotLogger.info(
                    "FUTURES_LIFECYCLE stale unprotected exit: track=$trackId, side=$side, " +
                        "heldMinutes=$heldMinutes, pnl=${"%.3f".format(pnlPercent)}%",
                )
                return Evaluation(
                    overrideSignal = if (side == Side.LONG) TradeSignal.WOULD_SELL else TradeSignal.WOULD_BUY,
                    exitReason = FuturesOverlayExitReason.STALE_POSITION,
                )
            }
        }
        val rangeDriftThesisInvalidation =
            evaluateRangeDriftThesisInvalidation(
                state = state,
                side = side,
                tpSlConfig = tpSlConfig,
                currentSignal = currentSignal,
                trackId = trackId,
                pnlPercent = pnlPercent,
                protectedMilestone = protectedMilestone,
                now = now,
            )
        if (rangeDriftThesisInvalidation != null) return rangeDriftThesisInvalidation

        val qualityInvalidation =
            evaluateQualityInvalidation(
                state = state,
                side = side,
                config = config,
                qualityContext = qualityContext,
                trackId = trackId,
                pnlPercent = pnlPercent,
                protectedMilestone = protectedMilestone,
                now = now,
            )
        if (qualityInvalidation != null) return qualityInvalidation

        return evaluateRegimeInvalidation(
            state = state,
            side = side,
            regime = regime,
            config = config,
            trackId = trackId,
            pnlPercent = pnlPercent,
            protectedMilestone = protectedMilestone,
            now = now,
        ) ?: Evaluation()
    }

    fun evaluateTpSl(
        trackId: String,
        symbol: String,
        venueProductId: String? = null,
        snapshot: FuturesLiveExecutionService.AccountSnapshot,
        regime: MarketRegime,
        latestPrice: Double,
        tpSlConfig: FuturesTpSlConfig,
        now: Instant = Instant.now(),
    ): TpSlDirective? {
        if (!tpSlConfig.enabled) return null
        val state = stateRepository.load(trackId = trackId, symbol = symbol) ?: return null
        val position =
            snapshot.positions.firstOrNull {
                symbolsMatch(it.symbol, symbol, venueProductId) && kotlin.math.abs(it.positionAmt) > 0.0
            }
                ?: return null
        val lifecycleLatestPrice = lifecycleLatestPrice(position, latestPrice)
        if (lifecycleLatestPrice <= 0.0 || position.entryPrice <= 0.0) return null

        val side = if (position.positionAmt > 0.0) Side.LONG else Side.SHORT
        val recommendation =
            tpSlPolicyEngine.evaluate(
                FuturesTpSlPolicyEngine.Input(
                    side = side.toTpSlSide(),
                    regime = regime,
                    entryPrice = position.entryPrice,
                    latestPrice = lifecycleLatestPrice,
                    positionSize = kotlin.math.abs(position.positionAmt),
                    minExecutableSize = null,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            tp1Reached = state.tp1Reached,
                            partialTpTaken = state.partialTpTaken,
                            partialTpSkippedSmallPosition = state.partialTpSkippedSmallPosition,
                            runnerProtectionActivated = state.runnerProtectionActivated,
                            stopMovedToProfitLock = state.stopMovedToProfitLock,
                            preTp1ProfitLockActivated = state.preTp1ProfitLockActivated,
                            suggestedStopPrice = state.suggestedStopPrice,
                            bestFavorablePrice = state.bestFavorablePrice,
                            entryRangeBias = state.entryRangeBias,
                            entryRangeNeutralContext = state.entryRangeNeutralContext,
                        ),
                    config = tpSlConfig,
                ),
            )

        return when (recommendation) {
            is FuturesTpSlPolicyEngine.Recommendation.PartialTp -> {
                stateRepository.save(
                    state.copy(
                        tp1Reached = true,
                        partialTpTaken = true,
                        lastTpSlActionAt = now,
                        updatedAt = now,
                    ),
                )
                TpSlDirective(
                    overrideSignal = if (side == Side.LONG) TradeSignal.WOULD_SELL else TradeSignal.WOULD_BUY,
                    executionIntent = FuturesExecutionIntent.PARTIAL_TP,
                    tradeAllocationPercentOverride = recommendation.fractionPercent,
                    note = "partial-tp-triggered",
                )
            }

            is FuturesTpSlPolicyEngine.Recommendation.StopUpdate -> {
                val preTp1ProfitLock = recommendation.reason == PRE_TP1_PROFIT_LOCK_REASON
                val runnerOnlyProtection = recommendation.reason == RUNNER_ONLY_PROTECTION_REASON
                val preRunnerProfitLock = recommendation.reason == PRE_RUNNER_PROFIT_LOCK_REASON
                val confirmStopUpdateOnSuccess = preTp1ProfitLock || runnerOnlyProtection
                if (!confirmStopUpdateOnSuccess) {
                    stateRepository.save(
                        state.copy(
                            stopMovedToProfitLock = true,
                            suggestedStopPrice = recommendation.stopPrice,
                            lastTpSlActionAt = now,
                            updatedAt = now,
                        ),
                    )
                }
                TpSlDirective(
                    overrideSignal = if (side == Side.LONG) TradeSignal.WOULD_SELL else TradeSignal.WOULD_BUY,
                    executionIntent = FuturesExecutionIntent.STOP_UPDATE,
                    tradeAllocationPercentOverride = 100.0,
                    note =
                        when {
                            preTp1ProfitLock -> PRE_TP1_PROFIT_LOCK_REASON
                            runnerOnlyProtection -> RUNNER_ONLY_PROTECTION_REASON
                            preRunnerProfitLock -> PRE_RUNNER_PROFIT_LOCK_REASON
                            else -> "stop-update"
                        },
                    stopPrice = recommendation.stopPrice,
                    confirmPreTp1ProfitLockOnSuccess = preTp1ProfitLock,
                    confirmRunnerProtectionOnSuccess = runnerOnlyProtection,
                    protectionTriggerPercent = recommendation.protectionTriggerPercent,
                    protectionStopOffsetPercent = recommendation.protectionStopOffsetPercent,
                ).also {
                    BotLogger.info(
                        "FUTURES_TPSL stop-update directive: track=$trackId, symbol=$symbol, " +
                            "stop=${"%.2f".format(recommendation.stopPrice)}, reason=${recommendation.reason}",
                    )
                }
            }

            is FuturesTpSlPolicyEngine.Recommendation.TrailUpdate -> {
                stateRepository.save(
                    state.copy(
                        suggestedStopPrice = recommendation.suggestedStopPrice,
                        lastTpSlActionAt = now,
                        updatedAt = now,
                    ),
                )
                TpSlDirective(
                    overrideSignal = if (side == Side.LONG) TradeSignal.WOULD_SELL else TradeSignal.WOULD_BUY,
                    executionIntent = FuturesExecutionIntent.TRAIL_UPDATE,
                    tradeAllocationPercentOverride = 100.0,
                    note = "trail-update",
                    stopPrice = recommendation.suggestedStopPrice,
                ).also {
                    BotLogger.info(
                        "FUTURES_TPSL trail-update directive: track=$trackId, symbol=$symbol, " +
                            "stop=${"%.2f".format(recommendation.suggestedStopPrice)}, reason=${recommendation.reason}",
                    )
                }
            }

            FuturesTpSlPolicyEngine.Recommendation.None -> null
        }
    }

    fun syncFromSnapshot(
        trackId: String,
        symbol: String,
        venueProductId: String? = null,
        snapshot: FuturesLiveExecutionService.AccountSnapshot,
        context: SnapshotSyncContext,
        now: Instant,
    ) {
        val position =
            snapshot.positions.firstOrNull {
                symbolsMatch(it.symbol, symbol, venueProductId) && kotlin.math.abs(it.positionAmt) > 0.0
            }
        if (position == null) {
            stateRepository.delete(trackId, symbol)
            return
        }
        val existing = stateRepository.load(trackId, symbol)
        val openedAt = existing?.openedAt ?: now
        val side = if (position.positionAmt > 0.0) Side.LONG else Side.SHORT
        val entryRegime =
            existing
                ?.takeIf { it.side == side.name }
                ?.entryRegime
                ?: context.regime?.name
        val entryRangeBias =
            existing
                ?.takeIf { it.side == side.name }
                ?.entryRangeBias
                ?: context.rangeBias?.name
        val entryRangeNeutralContext =
            existing
                ?.takeIf { it.side == side.name }
                ?.entryRangeNeutralContext
                ?: context.rangeNeutralContext
        val lifecycleLatestPrice = lifecycleLatestPrice(position, context.latestPrice)
        val anchorPrice = if (lifecycleLatestPrice > 0.0) lifecycleLatestPrice else position.entryPrice
        val bestFavorablePrice = nextBestFavorablePrice(existing, side, anchorPrice, position.entryPrice)
        stateRepository.save(
            FuturesLifecycleState(
                trackId = trackId,
                symbol = symbol,
                side = side.name,
                entryRegime = entryRegime,
                entryRangeBias = entryRangeBias,
                entryRangeNeutralContext = entryRangeNeutralContext,
                entryPrice = position.entryPrice,
                quantity = position.positionAmt,
                partialTpTaken = existing?.partialTpTaken ?: false,
                tp1Reached = existing?.tp1Reached ?: false,
                partialTpSkippedSmallPosition = existing?.partialTpSkippedSmallPosition ?: false,
                runnerProtectionActivated = existing?.runnerProtectionActivated ?: false,
                stopMovedToProfitLock = existing?.stopMovedToProfitLock ?: false,
                preTp1ProfitLockActivated = existing?.preTp1ProfitLockActivated ?: false,
                preTp1ProfitLockActivatedAt = existing?.preTp1ProfitLockActivatedAt,
                preTp1ProfitLockStopPrice = existing?.preTp1ProfitLockStopPrice,
                preTp1ProfitLockTriggerPercent = existing?.preTp1ProfitLockTriggerPercent,
                preTp1ProfitLockStopOffsetPercent = existing?.preTp1ProfitLockStopOffsetPercent,
                regimeInvalidationPersistenceCount =
                    existing
                        ?.takeIf { it.side == side.name }
                        ?.regimeInvalidationPersistenceCount
                        ?: 0,
                qualityInvalidationPersistenceCount =
                    existing
                        ?.takeIf { it.side == side.name }
                        ?.qualityInvalidationPersistenceCount
                        ?: 0,
                bestFavorablePrice = bestFavorablePrice,
                suggestedStopPrice = existing?.suggestedStopPrice,
                lastTpSlActionAt = existing?.lastTpSlActionAt,
                openedAt = openedAt,
                updatedAt = now,
            ),
        )
    }

    fun markSmallPositionPartialTpSkipped(request: SmallPositionProfitLockRequest): TpSlDirective? {
        if (!request.tpSlConfig.enabled) return null
        val state = stateRepository.load(trackId = request.trackId, symbol = request.symbol) ?: return null
        if (request.latestPrice <= 0.0 || state.entryPrice <= 0.0 || state.quantity == 0.0) return null
        val side = runCatching { Side.valueOf(state.side) }.getOrNull() ?: return null
        val recommendation =
            tpSlPolicyEngine.evaluate(
                FuturesTpSlPolicyEngine.Input(
                    side = side.toTpSlSide(),
                    regime = request.regime,
                    entryPrice = state.entryPrice,
                    latestPrice = request.latestPrice,
                    positionSize = kotlin.math.abs(state.quantity),
                    minExecutableSize = null,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            tp1Reached = true,
                            partialTpTaken = false,
                            partialTpSkippedSmallPosition = true,
                            runnerProtectionActivated = state.runnerProtectionActivated,
                            stopMovedToProfitLock = state.stopMovedToProfitLock,
                            preTp1ProfitLockActivated = state.preTp1ProfitLockActivated,
                            suggestedStopPrice = state.suggestedStopPrice,
                            bestFavorablePrice = state.bestFavorablePrice,
                            entryRangeBias = state.entryRangeBias,
                            entryRangeNeutralContext = state.entryRangeNeutralContext,
                        ),
                    config = request.tpSlConfig,
                ),
            )

        return when (recommendation) {
            is FuturesTpSlPolicyEngine.Recommendation.StopUpdate -> {
                saveSmallPositionTp1Skip(
                    state = state,
                    now = request.now,
                    stopMovedToProfitLock = true,
                    suggestedStopPrice = recommendation.stopPrice,
                )
                TpSlDirective(
                    overrideSignal = if (side == Side.LONG) TradeSignal.WOULD_SELL else TradeSignal.WOULD_BUY,
                    executionIntent = FuturesExecutionIntent.STOP_UPDATE,
                    tradeAllocationPercentOverride = 100.0,
                    note = "small-position-profit-lock",
                    stopPrice = recommendation.stopPrice,
                ).also {
                    BotLogger.info(
                        "FUTURES_TPSL small-position profit-lock directive: track=${request.trackId}, " +
                            "symbol=${request.symbol}, " +
                            "stop=${"%.2f".format(recommendation.stopPrice)}, reason=${recommendation.reason}",
                    )
                }
            }

            else -> {
                saveSmallPositionTp1Skip(state = state, now = request.now)
                null
            }
        }
    }

    fun recommendProfitLockAfterPartialTp(request: PostPartialTpProfitLockRequest): TpSlDirective? {
        if (!request.tpSlConfig.enabled) return null
        val state = stateRepository.load(trackId = request.trackId, symbol = request.symbol) ?: return null
        if (!state.partialTpTaken || state.stopMovedToProfitLock) return null
        if (request.latestPrice <= 0.0 || state.entryPrice <= 0.0 || state.quantity == 0.0) return null
        val side = runCatching { Side.valueOf(state.side) }.getOrNull() ?: return null
        val recommendation =
            tpSlPolicyEngine.evaluate(
                FuturesTpSlPolicyEngine.Input(
                    side = side.toTpSlSide(),
                    regime = request.regime,
                    entryPrice = state.entryPrice,
                    latestPrice = request.latestPrice,
                    positionSize = kotlin.math.abs(state.quantity),
                    minExecutableSize = null,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            tp1Reached = state.tp1Reached,
                            partialTpTaken = true,
                            partialTpSkippedSmallPosition = state.partialTpSkippedSmallPosition,
                            runnerProtectionActivated = state.runnerProtectionActivated,
                            stopMovedToProfitLock = false,
                            preTp1ProfitLockActivated = state.preTp1ProfitLockActivated,
                            suggestedStopPrice = state.suggestedStopPrice,
                            bestFavorablePrice = state.bestFavorablePrice,
                            entryRangeBias = state.entryRangeBias,
                            entryRangeNeutralContext = state.entryRangeNeutralContext,
                        ),
                    config = request.tpSlConfig,
                ),
            )

        return when (recommendation) {
            is FuturesTpSlPolicyEngine.Recommendation.StopUpdate -> {
                stateRepository.save(
                    state.copy(
                        stopMovedToProfitLock = true,
                        suggestedStopPrice = recommendation.stopPrice,
                        lastTpSlActionAt = request.now,
                        updatedAt = request.now,
                    ),
                )
                TpSlDirective(
                    overrideSignal = if (side == Side.LONG) TradeSignal.WOULD_SELL else TradeSignal.WOULD_BUY,
                    executionIntent = FuturesExecutionIntent.STOP_UPDATE,
                    tradeAllocationPercentOverride = 100.0,
                    note = "post-partial-tp-profit-lock",
                    stopPrice = recommendation.stopPrice,
                    replaceProtectiveStopBeforeSubmit = true,
                ).also {
                    BotLogger.info(
                        "FUTURES_TPSL post-partial profit-lock directive: track=${request.trackId}, " +
                            "symbol=${request.symbol}, " +
                            "stop=${"%.2f".format(recommendation.stopPrice)}, reason=${recommendation.reason}",
                    )
                }
            }

            else -> null
        }
    }

    fun markPreTp1ProfitLockActivated(request: PreTp1ProfitLockActivationRequest) {
        val state = stateRepository.load(trackId = request.trackId, symbol = request.symbol) ?: return
        val triggerPercent = request.triggerPercent ?: request.tpSlConfig.preTp1ProfitLockTriggerPercent
        val stopOffsetPercent = request.stopOffsetPercent ?: request.tpSlConfig.preTp1ProfitLockStopOffsetPercent
        stateRepository.save(
            state.copy(
                preTp1ProfitLockActivated = true,
                preTp1ProfitLockActivatedAt = request.now,
                preTp1ProfitLockStopPrice = request.stopPrice,
                preTp1ProfitLockTriggerPercent = triggerPercent,
                preTp1ProfitLockStopOffsetPercent = stopOffsetPercent,
                suggestedStopPrice = request.stopPrice,
                lastTpSlActionAt = request.now,
                updatedAt = request.now,
            ),
        )
        BotLogger.info(
            "PRE_TP1_PROFIT_LOCK_ACTIVATED: track=${request.trackId}, symbol=${request.symbol}, " +
                "stop=${"%.2f".format(request.stopPrice)}, " +
                "triggerPct=${"%.2f".format(triggerPercent)}, " +
                "offsetPct=${"%.2f".format(stopOffsetPercent)}",
        )
    }

    fun markRunnerProtectionActivated(request: PreTp1ProfitLockActivationRequest) {
        val state = stateRepository.load(trackId = request.trackId, symbol = request.symbol) ?: return
        val triggerPercent = request.triggerPercent ?: request.tpSlConfig.preTp1ProfitLockTriggerPercent
        val stopOffsetPercent = request.stopOffsetPercent ?: request.tpSlConfig.preTp1ProfitLockStopOffsetPercent
        stateRepository.save(
            state.copy(
                runnerProtectionActivated = true,
                preTp1ProfitLockActivated = true,
                preTp1ProfitLockActivatedAt = request.now,
                preTp1ProfitLockStopPrice = request.stopPrice,
                preTp1ProfitLockTriggerPercent = triggerPercent,
                preTp1ProfitLockStopOffsetPercent = stopOffsetPercent,
                suggestedStopPrice = request.stopPrice,
                lastTpSlActionAt = request.now,
                updatedAt = request.now,
            ),
        )
        BotLogger.info(
            "RUNNER_ONLY_PROTECTION_ACTIVATED: track=${request.trackId}, symbol=${request.symbol}, " +
                "stop=${"%.2f".format(request.stopPrice)}, " +
                "triggerPct=${"%.2f".format(triggerPercent)}, " +
                "offsetPct=${"%.2f".format(stopOffsetPercent)}",
        )
    }

    private fun saveSmallPositionTp1Skip(
        state: FuturesLifecycleState,
        now: Instant,
        stopMovedToProfitLock: Boolean = state.stopMovedToProfitLock,
        suggestedStopPrice: Double? = state.suggestedStopPrice,
    ) {
        stateRepository.save(
            state.copy(
                tp1Reached = true,
                partialTpTaken = false,
                partialTpSkippedSmallPosition = true,
                runnerProtectionActivated = state.runnerProtectionActivated,
                stopMovedToProfitLock = stopMovedToProfitLock,
                suggestedStopPrice = suggestedStopPrice,
                lastTpSlActionAt = now,
                updatedAt = now,
            ),
        )
    }

    private fun regimeInvalidationSignal(
        side: Side,
        regime: MarketRegime,
        config: AppConfig,
    ): TradeSignal? =
        when {
            side == Side.LONG &&
                config.futuresLifecycleLongInvalidationOnTrendDown &&
                regime == MarketRegime.TREND_DOWN -> TradeSignal.WOULD_SELL

            side == Side.SHORT &&
                config.futuresLifecycleShortInvalidationOnTrendUp &&
                regime == MarketRegime.TREND_UP -> TradeSignal.WOULD_BUY

            else -> null
        }

    private fun evaluateRangeDriftThesisInvalidation(
        state: FuturesLifecycleState,
        side: Side,
        tpSlConfig: FuturesTpSlConfig,
        currentSignal: TradeSignal?,
        trackId: String,
        pnlPercent: Double,
        protectedMilestone: Boolean,
        now: Instant,
    ): Evaluation? {
        if (!tpSlConfig.rangeDriftThesisInvalidationEnabled) return null
        if (protectedMilestone) return null
        if (currentSignal == null) return null
        if (state.entryRegime != MarketRegime.RANGE.name) return null
        val closeSignal = rangeDriftThesisInvalidationSignal(side, state.entryRangeBias, currentSignal) ?: return null
        val heldMinutes = ChronoUnit.MINUTES.between(state.openedAt, now)
        if (heldMinutes < tpSlConfig.rangeDriftThesisInvalidationMinHoldMinutes) return null
        val minAdversePnl = abs(tpSlConfig.rangeDriftThesisInvalidationMinAdversePnlPercent)
        if (pnlPercent > -minAdversePnl) return null

        BotLogger.info(
            "FUTURES_LIFECYCLE range drift thesis invalidation: track=$trackId, side=$side, " +
                "entryRangeBias=${state.entryRangeBias ?: "NONE"}, currentSignal=${currentSignal.name}, " +
                "heldMinutes=$heldMinutes, pnl=${"%.3f".format(pnlPercent)}%",
        )
        return Evaluation(
            overrideSignal = closeSignal,
            exitReason = FuturesOverlayExitReason.THESIS_INVALIDATION,
        )
    }

    private fun rangeDriftThesisInvalidationSignal(
        side: Side,
        entryRangeBias: String?,
        currentSignal: TradeSignal,
    ): TradeSignal? =
        when {
            side == Side.LONG &&
                entryRangeBias == RangeBias.RANGE_BEARISH_DRIFT.name &&
                currentSignal == TradeSignal.WOULD_SELL -> TradeSignal.WOULD_SELL

            side == Side.SHORT &&
                entryRangeBias == RangeBias.RANGE_BULLISH_DRIFT.name &&
                currentSignal == TradeSignal.WOULD_BUY -> TradeSignal.WOULD_BUY

            else -> null
        }

    private fun evaluateQualityInvalidation(
        state: FuturesLifecycleState,
        side: Side,
        config: AppConfig,
        qualityContext: QualityContext?,
        trackId: String,
        pnlPercent: Double,
        protectedMilestone: Boolean,
        now: Instant,
    ): Evaluation? {
        if (!config.futuresLifecycleQualityInvalidationEnabled) return null
        if (protectedMilestone) {
            resetQualityInvalidationPersistence(state, now)
            return null
        }
        if (state.entryRegime != MarketRegime.RANGE.name) {
            resetQualityInvalidationPersistence(state, now)
            return null
        }
        val heldMinutes = ChronoUnit.MINUTES.between(state.openedAt, now)
        if (heldMinutes < config.futuresLifecycleQualityInvalidationMinHoldMinutes) return null
        val minAdversePnl = abs(config.futuresLifecycleQualityInvalidationMinAdversePnlPercent)
        if (pnlPercent > -minAdversePnl) {
            resetQualityInvalidationPersistence(state, now)
            return null
        }
        if (!qualityHasDeteriorated(qualityContext)) {
            resetQualityInvalidationPersistence(state, now)
            return null
        }

        val requiredCycles = config.futuresLifecycleQualityInvalidationPersistenceCycles.coerceAtLeast(1)
        val persistenceCount = state.qualityInvalidationPersistenceCount + 1
        stateRepository.save(
            state.copy(
                qualityInvalidationPersistenceCount = persistenceCount,
                updatedAt = now,
            ),
        )
        if (persistenceCount < requiredCycles) {
            BotLogger.info(
                "FUTURES_LIFECYCLE quality invalidation deferred: track=$trackId, side=$side, " +
                    "heldMinutes=$heldMinutes, pnl=${"%.3f".format(pnlPercent)}%, " +
                    "quality=${qualityContext?.summary() ?: "none"}, count=$persistenceCount/$requiredCycles",
            )
            return Evaluation()
        }

        BotLogger.info(
            "FUTURES_LIFECYCLE quality invalidation close: track=$trackId, side=$side, " +
                "heldMinutes=$heldMinutes, pnl=${"%.3f".format(pnlPercent)}%, " +
                "quality=${qualityContext?.summary() ?: "none"}, count=$persistenceCount/$requiredCycles",
        )
        return Evaluation(
            overrideSignal = if (side == Side.LONG) TradeSignal.WOULD_SELL else TradeSignal.WOULD_BUY,
            exitReason = FuturesOverlayExitReason.QUALITY_INVALIDATION,
        )
    }

    private fun qualityHasDeteriorated(qualityContext: QualityContext?): Boolean {
        if (qualityContext == null) return false
        val v3Verdict = qualityContext.v3Verdict
        if (v3Verdict != null) {
            return v3Verdict in QUALITY_INVALIDATION_V3_VERDICTS
        }
        if (!qualityContext.riskApproved) return true
        return false
    }

    private fun resetQualityInvalidationPersistence(
        state: FuturesLifecycleState,
        now: Instant,
    ) {
        if (state.qualityInvalidationPersistenceCount <= 0) return
        stateRepository.save(
            state.copy(
                qualityInvalidationPersistenceCount = 0,
                updatedAt = now,
            ),
        )
    }

    private fun evaluateRegimeInvalidation(
        state: FuturesLifecycleState,
        side: Side,
        regime: MarketRegime,
        config: AppConfig,
        trackId: String,
        pnlPercent: Double,
        protectedMilestone: Boolean,
        now: Instant,
    ): Evaluation? {
        val regimeInvalidationSignal = regimeInvalidationSignal(side, regime, config)
        if (regimeInvalidationSignal == null) {
            resetRegimeInvalidationPersistence(state, now)
            return null
        }

        val requiredCycles = config.futuresLifecycleRegimeInvalidationPersistenceCycles.coerceAtLeast(1)
        val persistenceCount = state.regimeInvalidationPersistenceCount + 1
        stateRepository.save(
            state.copy(
                regimeInvalidationPersistenceCount = persistenceCount,
                updatedAt = now,
            ),
        )
        if (pnlPercent < 0.0 && !protectedMilestone) {
            BotLogger.info(
                "FUTURES_LIFECYCLE regime invalidation fast-close: track=$trackId, " +
                    "side=$side, regime=$regime, pnl=${"%.3f".format(pnlPercent)}%, count=$persistenceCount",
            )
            return Evaluation(
                overrideSignal = regimeInvalidationSignal,
                exitReason = FuturesOverlayExitReason.REGIME_INVALIDATION,
            )
        }
        if (persistenceCount < requiredCycles) {
            BotLogger.info(
                "FUTURES_LIFECYCLE regime invalidation deferred: track=$trackId, " +
                    "side=$side, regime=$regime, count=$persistenceCount/$requiredCycles",
            )
            return Evaluation()
        }
        return Evaluation(
            overrideSignal = regimeInvalidationSignal,
            exitReason = FuturesOverlayExitReason.REGIME_INVALIDATION,
        )
    }

    private fun resetRegimeInvalidationPersistence(
        state: FuturesLifecycleState,
        now: Instant,
    ) {
        if (state.regimeInvalidationPersistenceCount <= 0) return
        stateRepository.save(
            state.copy(
                regimeInvalidationPersistenceCount = 0,
                updatedAt = now,
            ),
        )
    }

    private fun nextBestFavorablePrice(
        existing: FuturesLifecycleState?,
        side: Side,
        latestPrice: Double,
        entryPrice: Double,
    ): Double {
        val initial = if (entryPrice > 0.0) entryPrice else latestPrice
        val previousBest =
            existing
                ?.takeIf { it.side == side.name }
                ?.bestFavorablePrice
                ?: initial
        return when (side) {
            Side.LONG -> max(previousBest, latestPrice)
            Side.SHORT -> min(previousBest, latestPrice)
        }
    }

    private fun lifecycleLatestPrice(
        position: FuturesLiveExecutionService.PositionSnapshot,
        marketLatestPrice: Double,
    ): Double = position.markPrice.validPrice() ?: marketLatestPrice

    private fun symbolsMatch(
        venueSymbol: String,
        configSymbol: String,
        venueProductId: String?,
    ): Boolean = MarketSymbolMatcher.matchesInstrument(venueSymbol, configSymbol, venueProductId)

    private companion object {
        private val QUALITY_INVALIDATION_V3_VERDICTS =
            setOf(
                "NO_TRADE_CHOP",
                "NO_TRADE_WEAK_FOLLOW_THROUGH",
                "NO_TRADE_WEAK_SCORE",
            )

        const val PRE_TP1_PROFIT_LOCK_REASON = "pre-tp1-profit-lock"
        const val RUNNER_ONLY_PROTECTION_REASON = "runner-only-protection"
        const val PRE_RUNNER_PROFIT_LOCK_REASON = "pre-runner-profit-lock"
    }
}

private fun FuturesLifecycleManager.QualityContext.summary(): String =
    "riskApproved=$riskApproved,riskReason=${riskReason ?: "none"},v3Verdict=${v3Verdict ?: "none"},v3Band=${v3Band ?: "none"}"

private fun FuturesLifecycleManager.Side.toTpSlSide(): FuturesTpSlPolicyEngine.Side =
    when (this) {
        FuturesLifecycleManager.Side.LONG -> FuturesTpSlPolicyEngine.Side.LONG
        FuturesLifecycleManager.Side.SHORT -> FuturesTpSlPolicyEngine.Side.SHORT
    }

private fun Double?.validPrice(): Double? = this?.takeIf { it.isFinite() && it > 0.0 }
