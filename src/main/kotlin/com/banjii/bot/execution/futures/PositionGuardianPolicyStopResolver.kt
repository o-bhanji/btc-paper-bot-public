package com.banjii.bot.execution.futures

import com.banjii.bot.config.FuturesTpSlConfig
import com.banjii.bot.config.FuturesTpSlMode
import com.banjii.bot.config.PositionGuardianConfig
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.persistence.FuturesLifecycleState
import com.banjii.bot.persistence.FuturesLifecycleStateRepository
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.research.RangeNeutralContext
import com.banjii.bot.risk.RangeBias
import kotlin.math.abs

class PositionGuardianPolicyStopResolver(
    private val lifecycleStateRepository: FuturesLifecycleStateRepository,
    private val tpSlConfig: FuturesTpSlConfig,
    private val guardianConfig: PositionGuardianConfig = PositionGuardianConfig(),
    private val policyEngine: FuturesTpSlPolicyEngine = FuturesTpSlPolicyEngine(),
) {
    private val activeStopPolicy = ActivePositionGuardianStopPolicy(tpSlConfig, guardianConfig)

    fun resolve(
        state: PositionGuardianState,
        position: FuturesLiveExecutionService.PositionSnapshot?,
        marketLatestPrice: Double? = null,
    ): Double? {
        if (position == null || position.positionAmt == 0.0) return null
        val lifecycleState = lifecycleStateRepository.load(state.trackId, state.symbol) ?: return null
        val side = sideFor(state, lifecycleState) ?: return null
        val snapshotSide = sideFor(position)
        if (snapshotSide != null && snapshotSide != side) {
            logGuardianSideMismatch(state, side, snapshotSide, position)
        }

        val latestPrice =
            marketLatestPrice
                ?.takeIf { it.isFinite() && it > 0.0 }
                ?: return null
        val entryPrice = lifecycleState.entryPrice.takeIf { it > 0.0 } ?: state.entryPrice
        if (latestPrice <= 0.0 || entryPrice <= 0.0) return null
        val currentStop = guardianCurrentStop(state)
        val context =
            StopEvaluationContext(
                state = state,
                lifecycleState = lifecycleState,
                position = position,
                side = side,
                entryPrice = entryPrice,
                latestPrice = latestPrice,
                currentStop = currentStop,
            )
        val activePolicyStop = activePolicyStop(context)
        val lifecyclePolicyStop = lifecyclePolicyStop(context)
        val freshPreTp1PolicyStop = freshPreTp1PolicyStop(context)
        val resolvedStop =
            listOfNotNull(activePolicyStop, lifecyclePolicyStop, freshPreTp1PolicyStop)
                .filter { it > 0.0 }
                .reduceOrNull { best, candidate -> betterStop(side, best, candidate) ?: best }
        logGuardianResolvedStop(context, activePolicyStop, lifecyclePolicyStop, freshPreTp1PolicyStop, resolvedStop)
        return resolvedStop
    }

    private fun activePolicyStop(context: StopEvaluationContext): Double? =
        activeStopPolicy.recommend(
            ActivePositionGuardianStopPolicy.Request(
                side = context.side,
                entryPrice = context.entryPrice,
                latestPrice = context.latestPrice,
                currentStop = context.currentStop,
                position = context.position,
                lifecycleState = context.lifecycleState,
                guardianState = context.state,
            ),
        )

    private fun lifecyclePolicyStop(context: StopEvaluationContext): Double? =
        when (
            val recommendation =
                policyEngine.evaluate(
                    FuturesTpSlPolicyEngine.Input(
                        side = context.side,
                        regime = context.lifecycleState.regime(),
                        entryPrice = context.entryPrice,
                        latestPrice = context.latestPrice,
                        positionSize = abs(context.position.positionAmt),
                        minExecutableSize = null,
                        state = context.lifecycleState.toPolicyState(context.state),
                        config = tpSlConfig,
                    ),
                )
        ) {
            is FuturesTpSlPolicyEngine.Recommendation.StopUpdate -> recommendation.stopPrice
            is FuturesTpSlPolicyEngine.Recommendation.TrailUpdate -> recommendation.suggestedStopPrice
            else -> null
        }

    private fun freshPreTp1PolicyStop(context: StopEvaluationContext): Double? {
        if (context.lifecycleState.preTp1ProfitLockActivated || context.lifecycleState.runnerProtectionActivated) return null
        val bestFavorablePrice = context.lifecycleState.combinedBestFavorablePrice(context.state) ?: context.latestPrice
        val movePercent = favorableMovePercent(context.side, context.entryPrice, bestFavorablePrice)
        val triggerPercent = preTp1ProfitLockTriggerPercent(context)
        if (!freshPreTp1LockEnabled(context) || movePercent < triggerPercent) return null
        val stopPrice =
            profitLockStopPrice(
                side = context.side,
                entryPrice = context.entryPrice,
                lockPercent = tpSlConfig.preTp1ProfitLockStopOffsetPercent,
            )
        val currentStop = context.currentStop
        return stopPrice.takeIf { currentStop == null || improvesStop(context.side, it, currentStop) }
    }

    private fun freshPreTp1LockEnabled(context: StopEvaluationContext): Boolean =
        tpSlConfig.preTp1ProfitLockEnabled ||
            tpSlConfig.mode == FuturesTpSlMode.RUNNER_ONLY ||
            isRangeNeutralLowerEdgePreTp1Lock(context) ||
            isRangeDriftContinuationPreTp1Lock(context) ||
            isRangeDriftReversalPreTp1Lock(context)

    private fun preTp1ProfitLockTriggerPercent(context: StopEvaluationContext): Double =
        baselinePreTp1ProfitLockTriggerPercent(context).let { baselineTrigger ->
            if (premiumEarlyProtectionApplies(context, baselineTrigger)) {
                guardianConfig.premiumEarlyProtectionTriggerPercent
            } else {
                baselineTrigger
            }
        }

    private fun premiumEarlyProtectionApplies(
        context: StopEvaluationContext,
        baselineTrigger: Double,
    ): Boolean {
        if (!guardianConfig.premiumEarlyProtectionEnabled) return false
        if (guardianConfig.premiumEarlyProtectionTriggerPercent >= baselineTrigger) return false
        val entryNotional = abs(context.position.positionAmt) * context.entryPrice
        return entryNotional >= guardianConfig.premiumEarlyProtectionMinNotional &&
            context.position.leverage.toDouble() >= guardianConfig.premiumEarlyProtectionMinLeverage
    }

    private fun baselinePreTp1ProfitLockTriggerPercent(context: StopEvaluationContext): Double =
        context.lifecycleState.preTp1ProfitLockTriggerPercent
            ?: when {
                isRangeNeutralLowerEdgePreTp1Lock(context) -> tpSlConfig.rangeNeutralPreTp1ProfitLockTriggerPercent
                isRangeDriftContinuationPreTp1Lock(context) -> tpSlConfig.rangeDriftContinuationPreTp1ProfitLockTriggerPercent
                isRangeDriftReversalPreTp1Lock(context) -> tpSlConfig.rangeDriftReversalPreTp1ProfitLockTriggerPercent
                else -> tpSlConfig.preTp1ProfitLockTriggerPercent
            }

    private fun isRangeNeutralLowerEdgePreTp1Lock(context: StopEvaluationContext): Boolean =
        tpSlConfig.rangeNeutralPreTp1ProfitLockEnabled &&
            context.lifecycleState.entryRangeBias == RangeBias.RANGE_NEUTRAL.name &&
            context.lifecycleState.entryRangeNeutralContext == RangeNeutralContext.LOWER_EDGE_STABILIZING.name

    private fun isRangeDriftContinuationPreTp1Lock(context: StopEvaluationContext): Boolean =
        tpSlConfig.rangeDriftContinuationPreTp1ProfitLockEnabled &&
            when (context.side) {
                FuturesTpSlPolicyEngine.Side.SHORT ->
                    context.lifecycleState.entryRangeBias == RangeBias.RANGE_BEARISH_DRIFT.name
                FuturesTpSlPolicyEngine.Side.LONG ->
                    context.lifecycleState.entryRangeBias == RangeBias.RANGE_BULLISH_DRIFT.name
            }

    private fun isRangeDriftReversalPreTp1Lock(context: StopEvaluationContext): Boolean =
        tpSlConfig.rangeDriftReversalPreTp1ProfitLockEnabled &&
            when (context.side) {
                FuturesTpSlPolicyEngine.Side.LONG ->
                    context.lifecycleState.entryRangeBias == RangeBias.RANGE_BEARISH_DRIFT.name
                FuturesTpSlPolicyEngine.Side.SHORT ->
                    context.lifecycleState.entryRangeBias == RangeBias.RANGE_BULLISH_DRIFT.name
            }

    private fun favorableMovePercent(
        side: FuturesTpSlPolicyEngine.Side,
        entryPrice: Double,
        price: Double,
    ): Double =
        when (side) {
            FuturesTpSlPolicyEngine.Side.LONG -> ((price - entryPrice) / entryPrice) * 100.0
            FuturesTpSlPolicyEngine.Side.SHORT -> ((entryPrice - price) / entryPrice) * 100.0
        }

    private fun profitLockStopPrice(
        side: FuturesTpSlPolicyEngine.Side,
        entryPrice: Double,
        lockPercent: Double,
    ): Double {
        val lock = abs(lockPercent) / 100.0
        return when (side) {
            FuturesTpSlPolicyEngine.Side.LONG -> entryPrice * (1.0 + lock)
            FuturesTpSlPolicyEngine.Side.SHORT -> entryPrice * (1.0 - lock)
        }
    }

    private fun improvesStop(
        side: FuturesTpSlPolicyEngine.Side,
        candidate: Double,
        current: Double,
    ): Boolean =
        when (side) {
            FuturesTpSlPolicyEngine.Side.LONG -> candidate > current
            FuturesTpSlPolicyEngine.Side.SHORT -> candidate < current
        }

    private fun betterStop(
        side: FuturesTpSlPolicyEngine.Side,
        first: Double?,
        second: Double?,
    ): Double? =
        when {
            first == null || first <= 0.0 -> second?.takeIf { it > 0.0 }
            second == null || second <= 0.0 -> first
            side == FuturesTpSlPolicyEngine.Side.LONG -> maxOf(first, second)
            else -> minOf(first, second)
        }

    private fun FuturesLifecycleState.regime(): MarketRegime =
        entryRegime
            ?.let { runCatching { MarketRegime.valueOf(it) }.getOrNull() }
            ?: MarketRegime.RANGE

    private fun FuturesLifecycleState.toPolicyState(guardianState: PositionGuardianState): FuturesTpSlPolicyEngine.State =
        FuturesTpSlPolicyEngine.State(
            tp1Reached = tp1Reached,
            partialTpTaken = partialTpTaken,
            partialTpSkippedSmallPosition = partialTpSkippedSmallPosition,
            runnerProtectionActivated = runnerProtectionActivated,
            stopMovedToProfitLock = stopMovedToProfitLock,
            preTp1ProfitLockActivated = preTp1ProfitLockActivated,
            suggestedStopPrice = suggestedStopPrice ?: guardianState.currentStopPrice ?: guardianState.lastSubmittedStopPrice,
            bestFavorablePrice = combinedBestFavorablePrice(guardianState),
            entryRangeBias = entryRangeBias,
            entryRangeNeutralContext = entryRangeNeutralContext,
        )

    private fun FuturesLifecycleState.combinedBestFavorablePrice(guardianState: PositionGuardianState): Double? {
        val prices = listOfNotNull(bestFavorablePrice, guardianState.bestFavorablePrice).filter { it > 0.0 }
        if (prices.isEmpty()) return null
        return when (sideFor(side)) {
            FuturesTpSlPolicyEngine.Side.LONG -> prices.maxOrNull()
            FuturesTpSlPolicyEngine.Side.SHORT -> prices.minOrNull()
            null -> bestFavorablePrice ?: guardianState.bestFavorablePrice
        }
    }
}

private fun sideFor(position: FuturesLiveExecutionService.PositionSnapshot): FuturesTpSlPolicyEngine.Side? =
    when {
        position.positionAmt > 0.0 -> FuturesTpSlPolicyEngine.Side.LONG
        position.positionAmt < 0.0 -> FuturesTpSlPolicyEngine.Side.SHORT
        else -> null
    }

private fun sideFor(
    state: PositionGuardianState,
    lifecycleState: FuturesLifecycleState,
): FuturesTpSlPolicyEngine.Side? {
    val stateSide = sideFor(state.side) ?: return null
    val lifecycleSide = sideFor(lifecycleState.side) ?: return null
    return stateSide.takeIf { it == lifecycleSide }
}

private fun sideFor(value: String): FuturesTpSlPolicyEngine.Side? =
    runCatching { FuturesTpSlPolicyEngine.Side.valueOf(value.uppercase()) }.getOrNull()

private data class StopEvaluationContext(
    val state: PositionGuardianState,
    val lifecycleState: FuturesLifecycleState,
    val position: FuturesLiveExecutionService.PositionSnapshot,
    val side: FuturesTpSlPolicyEngine.Side,
    val entryPrice: Double,
    val latestPrice: Double,
    val currentStop: Double?,
)

private fun guardianCurrentStop(state: PositionGuardianState): Double? =
    listOfNotNull(
        state.currentStopPrice,
        state.lastSubmittedStopPrice,
    ).firstOrNull { it > 0.0 }

private fun logGuardianSideMismatch(
    state: PositionGuardianState,
    side: FuturesTpSlPolicyEngine.Side,
    snapshotSide: FuturesTpSlPolicyEngine.Side,
    position: FuturesLiveExecutionService.PositionSnapshot,
) {
    // The guardian protects the persisted position epoch; if venue-side amount sign
    // disagrees, prefer the state/lifecycle side and keep the mismatch visible.
    BotLogger.info(
        "POSITION_GUARDIAN policy resolver using persisted side over snapshot sign: " +
            "track=${state.trackId}, symbol=${state.symbol}, persistedSide=$side, " +
            "snapshotSide=$snapshotSide, positionAmt=${position.positionAmt}",
    )
}

private fun logGuardianResolvedStop(
    context: StopEvaluationContext,
    activePolicyStop: Double?,
    lifecyclePolicyStop: Double?,
    freshPreTp1PolicyStop: Double?,
    resolvedStop: Double?,
) {
    BotLogger.info(
        "POSITION_GUARDIAN policy resolver: track=${context.state.trackId}, " +
            "symbol=${context.state.symbol}, side=${context.side}, " +
            "entry=${context.entryPrice}, latest=${context.latestPrice}, " +
            "currentStop=${context.currentStop}, " +
            "lifecycleRunner=${context.lifecycleState.runnerProtectionActivated}, " +
            "lifecyclePreTp1=${context.lifecycleState.preTp1ProfitLockActivated}, " +
            "lifecycleSuggested=${context.lifecycleState.suggestedStopPrice}, " +
            "lifecycleBest=${context.lifecycleState.bestFavorablePrice}, " +
            "guardianBest=${context.state.bestFavorablePrice}, activeStop=$activePolicyStop, " +
            "lifecycleStop=$lifecyclePolicyStop, freshPreTp1Stop=$freshPreTp1PolicyStop, " +
            "resolvedStop=$resolvedStop",
    )
}
