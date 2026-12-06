package com.banjii.bot.execution.futures

import com.banjii.bot.config.FuturesTpSlConfig
import com.banjii.bot.config.FuturesTpSlMode
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.research.RangeNeutralContext
import com.banjii.bot.risk.RangeBias
import kotlin.math.abs

private const val MIN_TRAILING_GAP_PERCENT = 0.10
private const val MIN_TRAILING_IMPROVEMENT_PERCENT = 0.10
private const val RANGE_DRIFT_TRAILING_GAP_PERCENT = 0.30
private const val RANGE_DRIFT_MIN_IMPROVEMENT_PERCENT = 0.05
private const val RANGE_RUNNER_TRAILING_GAP_PERCENT = 0.30
private const val RANGE_RUNNER_MIN_IMPROVEMENT_PERCENT = 0.05
private const val RANGE_NEUTRAL_LOWER_EDGE_TRAILING_GAP_PERCENT = 0.30
private const val RANGE_NEUTRAL_LOWER_EDGE_MIN_IMPROVEMENT_PERCENT = 0.05

class FuturesTpSlPolicyEngine {
    enum class Side { LONG, SHORT }

    data class Input(
        val side: Side,
        val regime: MarketRegime,
        val entryPrice: Double,
        val latestPrice: Double,
        val positionSize: Double,
        val minExecutableSize: Double?,
        val state: State,
        val config: FuturesTpSlConfig,
    )

    data class State(
        val tp1Reached: Boolean = false,
        val partialTpTaken: Boolean = false,
        val partialTpSkippedSmallPosition: Boolean = false,
        val runnerProtectionActivated: Boolean = false,
        val stopMovedToProfitLock: Boolean = false,
        val preTp1ProfitLockActivated: Boolean = false,
        val suggestedStopPrice: Double? = null,
        val bestFavorablePrice: Double? = null,
        val entryRangeBias: String? = null,
        val entryRangeNeutralContext: String? = null,
    )

    sealed interface Recommendation {
        data object None : Recommendation

        data class PartialTp(
            val fractionPercent: Double,
            val quantity: Double,
        ) : Recommendation

        data class StopUpdate(
            val stopPrice: Double,
            val reason: String,
            val protectionTriggerPercent: Double? = null,
            val protectionStopOffsetPercent: Double? = null,
        ) : Recommendation

        data class TrailUpdate(
            val suggestedStopPrice: Double,
            val reason: String,
        ) : Recommendation
    }

    fun evaluate(input: Input): Recommendation {
        val config = input.config
        if (!config.enabled) return Recommendation.None
        if (input.entryPrice <= 0.0 || input.latestPrice <= 0.0 || input.positionSize <= 0.0) return Recommendation.None

        val movePercent = favorableMovePercent(input.side, input.entryPrice, input.latestPrice)
        if (movePercent <= 0.0) return Recommendation.None

        recommendPartialTp(input, movePercent)?.let { return it }
        recommendPreTp1ProfitLock(input)?.let { return it }
        recommendProfitLock(input, movePercent)?.let { return it }
        recommendPreRunnerProfitLock(input, movePercent)?.let { return it }
        recommendTrailing(input)?.let { return it }

        return Recommendation.None
    }

    private fun recommendPartialTp(
        input: Input,
        movePercent: Double,
    ): Recommendation.PartialTp? {
        val config = input.config
        if (config.mode == FuturesTpSlMode.RUNNER_ONLY) return null
        if (input.state.tp1Reached || input.state.partialTpTaken || movePercent < config.tp1TriggerPercent) return null

        val quantity = input.positionSize * (config.partialTpFractionPercent / 100.0)
        if (quantity <= 0.0) return null

        val minSize = input.minExecutableSize
        if (config.skipPartialTpWhenBelowMinSize && minSize != null && quantity < minSize) return null

        return Recommendation.PartialTp(
            fractionPercent = config.partialTpFractionPercent,
            quantity = quantity,
        )
    }

    private fun recommendProfitLock(
        input: Input,
        movePercent: Double,
    ): Recommendation.StopUpdate? {
        val config = input.config
        val tp1MilestoneReached =
            input.state.tp1Reached ||
                input.state.partialTpTaken ||
                input.state.partialTpSkippedSmallPosition
        val requiredMovePercent =
            if (input.state.partialTpSkippedSmallPosition) {
                config.tp1TriggerPercent
            } else {
                config.tp1TriggerPercent
            }
        val shouldMoveStop =
            tp1MilestoneReached &&
                !input.state.stopMovedToProfitLock &&
                movePercent >= requiredMovePercent
        if (!shouldMoveStop) return null

        val stopPrice = profitLockStopPrice(input.side, input.entryPrice, config.profitLockStopPercent)
        val previousStopPrice = input.state.suggestedStopPrice
        if (previousStopPrice != null && previousStopPrice > 0.0) {
            val improvesStop =
                when (input.side) {
                    Side.LONG -> stopPrice > previousStopPrice
                    Side.SHORT -> stopPrice < previousStopPrice
                }
            if (!improvesStop) return null
        }

        val reason =
            if (input.state.partialTpSkippedSmallPosition) {
                "profit-lock-after-small-position-tp1"
            } else {
                "profit-lock-after-buffer"
            }
        return Recommendation.StopUpdate(
            stopPrice = stopPrice,
            reason = reason,
        )
    }

    private fun recommendPreTp1ProfitLock(input: Input): Recommendation.StopUpdate? {
        val config = input.config
        val triggerPercent = preTp1ProfitLockTriggerPercent(input)
        val triggerMovePercent = bestFavorableMovePercent(input)
        val preTp1LockEnabled =
            config.preTp1ProfitLockEnabled ||
                config.mode == FuturesTpSlMode.RUNNER_ONLY ||
                isRangeNeutralLowerEdgePreTp1Lock(input) ||
                isRangeDriftContinuationPreTp1Lock(input) ||
                isRangeDriftReversalPreTp1Lock(input)
        val eligible =
            preTp1LockEnabled &&
                !tp1MilestoneReached(input.state) &&
                !input.state.preTp1ProfitLockActivated &&
                !input.state.runnerProtectionActivated &&
                triggerMovePercent >= triggerPercent
        if (!eligible) return null

        return Recommendation.StopUpdate(
            stopPrice =
                profitLockStopPrice(
                    side = input.side,
                    entryPrice = input.entryPrice,
                    lockPercent = config.preTp1ProfitLockStopOffsetPercent,
                ),
            reason =
                if (config.mode == FuturesTpSlMode.RUNNER_ONLY) {
                    "runner-only-protection"
                } else {
                    "pre-tp1-profit-lock"
                },
            protectionTriggerPercent = triggerPercent,
            protectionStopOffsetPercent = config.preTp1ProfitLockStopOffsetPercent,
        )
    }

    private fun recommendPreRunnerProfitLock(
        input: Input,
        movePercent: Double,
    ): Recommendation? {
        val eligible =
            input.config.mode == FuturesTpSlMode.RUNNER_ONLY &&
                input.config.rangeDriftPreRunnerProfitLockEnabled &&
                isRangeDriftPreRunnerProfitLock(input) &&
                input.state.runnerProtectionActivated &&
                !input.state.tp1Reached &&
                !input.state.partialTpTaken &&
                !input.state.partialTpSkippedSmallPosition &&
                bestFavorableMovePercent(input) >= input.config.rangeDriftPreRunnerProfitLockTriggerPercent
        if (!eligible) return null

        val stopPrice =
            profitLockStopPrice(
                side = input.side,
                entryPrice = input.entryPrice,
                lockPercent = input.config.rangeDriftPreRunnerProfitLockStopPercent,
            )
        if (!improvesStop(input.side, stopPrice, input.state.suggestedStopPrice)) return null

        val trailingPolicy = rangeDriftTrailingPolicy(input) ?: rangeRunnerTrailingPolicy(input)
        if (trailingPolicy != null) {
            val trailingStopPrice = trailingStopPrice(input.side, input.latestPrice, trailingPolicy.gapPercent)
            if (
                improvesTrailingStop(input.side, trailingStopPrice, input.state.suggestedStopPrice, trailingPolicy) &&
                isBetterStop(input.side, trailingStopPrice, stopPrice)
            ) {
                return Recommendation.TrailUpdate(
                    suggestedStopPrice = trailingStopPrice,
                    reason = trailingPolicy.reason,
                )
            }
        }

        return Recommendation.StopUpdate(
            stopPrice = stopPrice,
            reason = "range-drift-pre-runner-profit-lock",
        )
    }

    private fun recommendTrailing(input: Input): Recommendation.TrailUpdate? {
        if (!tp1MilestoneReached(input.state)) return null

        val policy =
            rangeDriftTrailingPolicy(input)
                ?: rangeRunnerTrailingPolicy(input)
                ?: if (trailingEnabled(input.side, input.regime, input.config)) {
                    FuturesTrailingPolicy(
                        gapPercent = maxOf(input.config.breakEvenActivationOffsetPercent, MIN_TRAILING_GAP_PERCENT),
                        minImprovementPercent = MIN_TRAILING_IMPROVEMENT_PERCENT,
                        reason = "trend-trailing",
                    )
                } else {
                    null
                } ?: return null

        val stopPrice = trailingStopPrice(input.side, input.latestPrice, policy.gapPercent)
        if (!improvesTrailingStop(input.side, stopPrice, input.state.suggestedStopPrice, policy)) return null

        return Recommendation.TrailUpdate(
            suggestedStopPrice = stopPrice,
            reason = policy.reason,
        )
    }

    private fun favorableMovePercent(
        side: Side,
        entryPrice: Double,
        latestPrice: Double,
    ): Double =
        when (side) {
            Side.LONG -> ((latestPrice - entryPrice) / entryPrice) * 100.0
            Side.SHORT -> ((entryPrice - latestPrice) / entryPrice) * 100.0
        }

    private fun tp1MilestoneReached(state: State): Boolean =
        state.tp1Reached ||
            state.partialTpTaken ||
            state.partialTpSkippedSmallPosition ||
            state.runnerProtectionActivated

    private fun bestFavorableMovePercent(input: Input): Double {
        val bestFavorablePrice = input.state.bestFavorablePrice
        val referencePrice =
            if (bestFavorablePrice != null && bestFavorablePrice > 0.0) {
                bestFavorablePrice
            } else {
                input.latestPrice
            }
        return favorableMovePercent(input.side, input.entryPrice, referencePrice)
    }

    private fun preTp1ProfitLockTriggerPercent(input: Input): Double =
        when {
            isRangeNeutralLowerEdgePreTp1Lock(input) -> input.config.rangeNeutralPreTp1ProfitLockTriggerPercent
            isRangeDriftContinuationPreTp1Lock(input) ->
                input.config.rangeDriftContinuationPreTp1ProfitLockTriggerPercent
            isRangeDriftReversalPreTp1Lock(input) ->
                input.config.rangeDriftReversalPreTp1ProfitLockTriggerPercent
            else -> input.config.preTp1ProfitLockTriggerPercent
        }

    private fun isRangeNeutralLowerEdgePreTp1Lock(input: Input): Boolean =
        input.config.rangeNeutralPreTp1ProfitLockEnabled &&
            input.state.entryRangeBias == RangeBias.RANGE_NEUTRAL.name &&
            input.state.entryRangeNeutralContext == RangeNeutralContext.LOWER_EDGE_STABILIZING.name

    private fun isRangeDriftContinuationPreTp1Lock(input: Input): Boolean =
        input.config.rangeDriftContinuationPreTp1ProfitLockEnabled &&
            when (input.side) {
                Side.SHORT -> input.state.entryRangeBias == RangeBias.RANGE_BEARISH_DRIFT.name
                Side.LONG -> input.state.entryRangeBias == RangeBias.RANGE_BULLISH_DRIFT.name
            }

    private fun isRangeDriftReversalPreTp1Lock(input: Input): Boolean =
        input.config.rangeDriftReversalPreTp1ProfitLockEnabled &&
            when (input.side) {
                Side.LONG -> input.state.entryRangeBias == RangeBias.RANGE_BEARISH_DRIFT.name
                Side.SHORT -> input.state.entryRangeBias == RangeBias.RANGE_BULLISH_DRIFT.name
            }

    private fun isRangeDriftPreRunnerProfitLock(input: Input): Boolean =
        input.regime == MarketRegime.RANGE &&
            (
                input.state.entryRangeBias == RangeBias.RANGE_BEARISH_DRIFT.name ||
                    input.state.entryRangeBias == RangeBias.RANGE_BULLISH_DRIFT.name
            )

    private fun trailingStopPrice(
        side: Side,
        latestPrice: Double,
        gapPercent: Double,
    ): Double {
        val gap = abs(gapPercent) / 100.0
        return when (side) {
            Side.LONG -> latestPrice * (1.0 - gap)
            Side.SHORT -> latestPrice * (1.0 + gap)
        }
    }

    private fun trailingEnabled(
        side: Side,
        regime: MarketRegime,
        config: FuturesTpSlConfig,
    ): Boolean =
        when (regime) {
            MarketRegime.TREND_UP -> side == Side.LONG && config.trailingEnabledInTrendUp
            MarketRegime.TREND_DOWN -> side == Side.SHORT && config.trailingEnabledInTrendDown
            MarketRegime.RANGE -> config.trailingEnabledInRange
            MarketRegime.HIGH_VOLATILITY -> config.trailingEnabledInHighVolatility
        }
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
    candidateStopPrice: Double,
    previousStopPrice: Double?,
): Boolean {
    if (previousStopPrice == null || previousStopPrice <= 0.0) return true
    return when (side) {
        FuturesTpSlPolicyEngine.Side.LONG -> candidateStopPrice > previousStopPrice
        FuturesTpSlPolicyEngine.Side.SHORT -> candidateStopPrice < previousStopPrice
    }
}

private fun isBetterStop(
    side: FuturesTpSlPolicyEngine.Side,
    candidateStopPrice: Double,
    baselineStopPrice: Double,
): Boolean =
    when (side) {
        FuturesTpSlPolicyEngine.Side.LONG -> candidateStopPrice > baselineStopPrice
        FuturesTpSlPolicyEngine.Side.SHORT -> candidateStopPrice < baselineStopPrice
    }

private fun improvesTrailingStop(
    side: FuturesTpSlPolicyEngine.Side,
    candidateStopPrice: Double,
    previousStopPrice: Double?,
    policy: FuturesTrailingPolicy,
): Boolean {
    if (previousStopPrice == null || previousStopPrice <= 0.0) return true
    val minimumImprovement = previousStopPrice * (policy.minImprovementPercent / 100.0)
    return when (side) {
        FuturesTpSlPolicyEngine.Side.LONG -> candidateStopPrice >= previousStopPrice + minimumImprovement
        FuturesTpSlPolicyEngine.Side.SHORT -> candidateStopPrice <= previousStopPrice - minimumImprovement
    }
}

private fun rangeDriftTrailingPolicy(input: FuturesTpSlPolicyEngine.Input): FuturesTrailingPolicy? {
    if (input.regime != MarketRegime.RANGE || !input.state.runnerProtectionActivated) return null

    val expectedRangeBias =
        when (input.side) {
            FuturesTpSlPolicyEngine.Side.LONG -> RangeBias.RANGE_BULLISH_DRIFT.name
            FuturesTpSlPolicyEngine.Side.SHORT -> RangeBias.RANGE_BEARISH_DRIFT.name
        }
    if (input.state.entryRangeBias != expectedRangeBias) return null

    return FuturesTrailingPolicy(
        gapPercent = RANGE_DRIFT_TRAILING_GAP_PERCENT,
        minImprovementPercent = RANGE_DRIFT_MIN_IMPROVEMENT_PERCENT,
        reason = "range-drift-trailing",
    )
}

private fun rangeRunnerTrailingPolicy(input: FuturesTpSlPolicyEngine.Input): FuturesTrailingPolicy? {
    if (input.regime != MarketRegime.RANGE || !input.state.runnerProtectionActivated) return null

    if (
        input.side == FuturesTpSlPolicyEngine.Side.LONG &&
        input.state.entryRangeBias == RangeBias.RANGE_NEUTRAL.name &&
        input.state.entryRangeNeutralContext == RangeNeutralContext.LOWER_EDGE_STABILIZING.name
    ) {
        return FuturesTrailingPolicy(
            gapPercent = RANGE_NEUTRAL_LOWER_EDGE_TRAILING_GAP_PERCENT,
            minImprovementPercent = RANGE_NEUTRAL_LOWER_EDGE_MIN_IMPROVEMENT_PERCENT,
            reason = "range-neutral-lower-edge-trailing",
        )
    }

    return FuturesTrailingPolicy(
        gapPercent = RANGE_RUNNER_TRAILING_GAP_PERCENT,
        minImprovementPercent = RANGE_RUNNER_MIN_IMPROVEMENT_PERCENT,
        reason = "range-runner-trailing",
    )
}

private data class FuturesTrailingPolicy(
    val gapPercent: Double,
    val minImprovementPercent: Double,
    val reason: String,
)
