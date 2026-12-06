package com.banjii.bot.execution.futures

import com.banjii.bot.config.FuturesTpSlConfig
import com.banjii.bot.config.PositionGuardianConfig
import com.banjii.bot.persistence.FuturesLifecycleState
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.research.RangeNeutralContext
import com.banjii.bot.risk.RangeBias
import kotlin.math.abs
import kotlin.math.max

class ActivePositionGuardianStopPolicy(
    private val tpSlConfig: FuturesTpSlConfig,
    private val guardianConfig: PositionGuardianConfig = PositionGuardianConfig(),
) {
    data class Request(
        val side: FuturesTpSlPolicyEngine.Side,
        val entryPrice: Double,
        val latestPrice: Double,
        val currentStop: Double?,
        val position: FuturesLiveExecutionService.PositionSnapshot,
        val lifecycleState: FuturesLifecycleState,
        val guardianState: PositionGuardianState,
    )

    fun recommend(request: Request): Double? {
        val bestPrice = bestFavorablePrice(request)
        val bestMovePercent = favorableMovePercent(request.side, request.entryPrice, bestPrice)
        val movePercent = favorableMovePercent(request.side, request.entryPrice, request.latestPrice)
        if (bestMovePercent <= 0.0 && movePercent <= 0.0) return null

        return listOfNotNull(
            request.lifecycleState.suggestedStopPrice,
            preTp1LockStop(request, bestMovePercent),
            trailingStop(request, bestMovePercent, bestPrice),
        )
            .filter { it > 0.0 }
            .filter { request.currentStop == null || improvesStop(request.side, it, request.currentStop) }
            .reduceOrNull { best, candidate -> betterStop(request.side, best, candidate) ?: best }
    }

    private fun preTp1LockStop(
        request: Request,
        bestMovePercent: Double,
    ): Double? {
        if (request.lifecycleState.preTp1ProfitLockActivated || request.lifecycleState.runnerProtectionActivated) {
            return request.lifecycleState.preTp1ProfitLockStopPrice
        }
        val triggerPercent = preTp1ProfitLockTriggerPercent(request)
        if (bestMovePercent < triggerPercent) return null
        return profitLockStopPrice(
            side = request.side,
            entryPrice = request.entryPrice,
            lockPercent = tpSlConfig.preTp1ProfitLockStopOffsetPercent,
        )
    }

    private fun trailingStop(
        request: Request,
        bestMovePercent: Double,
        bestPrice: Double,
    ): Double? {
        if (!runnerActive(request)) return null
        val triggerPercent = preTp1ProfitLockTriggerPercent(request)
        if (bestMovePercent < triggerPercent) return null
        val gapPercent = max(tpSlConfig.breakEvenActivationOffsetPercent, ACTIVE_TRAILING_GAP_PERCENT)
        return trailingStopPrice(request.side, bestPrice, gapPercent)
    }

    private fun bestFavorablePrice(request: Request): Double =
        listOfNotNull(
            request.latestPrice,
            request.lifecycleState.bestFavorablePrice,
            request.guardianState.bestFavorablePrice,
        )
            .filter { it > 0.0 }
            .let { prices ->
                when (request.side) {
                    FuturesTpSlPolicyEngine.Side.LONG -> prices.maxOrNull()
                    FuturesTpSlPolicyEngine.Side.SHORT -> prices.minOrNull()
                } ?: request.latestPrice
            }

    private fun runnerActive(request: Request): Boolean {
        val currentStop = request.currentStop?.takeIf { it > 0.0 }
        val stopAtOrBeyondBreakeven =
            currentStop != null &&
                when (request.side) {
                    FuturesTpSlPolicyEngine.Side.LONG -> currentStop >= request.entryPrice
                    FuturesTpSlPolicyEngine.Side.SHORT -> currentStop <= request.entryPrice
                }
        return request.lifecycleState.runnerProtectionActivated ||
            request.lifecycleState.tp1Reached ||
            request.lifecycleState.partialTpTaken ||
            request.lifecycleState.partialTpSkippedSmallPosition ||
            stopAtOrBeyondBreakeven
    }

    private fun preTp1ProfitLockTriggerPercent(request: Request): Double {
        val rangeBias = request.lifecycleState.entryRangeBias
        val rangeNeutralLowerEdge =
            tpSlConfig.rangeNeutralPreTp1ProfitLockEnabled &&
                rangeBias == RangeBias.RANGE_NEUTRAL.name &&
                request.lifecycleState.entryRangeNeutralContext == RangeNeutralContext.LOWER_EDGE_STABILIZING.name
        val rangeDriftContinuation =
            tpSlConfig.rangeDriftContinuationPreTp1ProfitLockEnabled &&
                when (request.side) {
                    FuturesTpSlPolicyEngine.Side.SHORT -> rangeBias == RangeBias.RANGE_BEARISH_DRIFT.name
                    FuturesTpSlPolicyEngine.Side.LONG -> rangeBias == RangeBias.RANGE_BULLISH_DRIFT.name
                }
        val rangeDriftReversal =
            tpSlConfig.rangeDriftReversalPreTp1ProfitLockEnabled &&
                when (request.side) {
                    FuturesTpSlPolicyEngine.Side.LONG -> rangeBias == RangeBias.RANGE_BEARISH_DRIFT.name
                    FuturesTpSlPolicyEngine.Side.SHORT -> rangeBias == RangeBias.RANGE_BULLISH_DRIFT.name
                }
        val baselineTrigger =
            request.lifecycleState.preTp1ProfitLockTriggerPercent
                ?: when {
                    rangeNeutralLowerEdge -> tpSlConfig.rangeNeutralPreTp1ProfitLockTriggerPercent
                    rangeDriftContinuation -> tpSlConfig.rangeDriftContinuationPreTp1ProfitLockTriggerPercent
                    rangeDriftReversal -> tpSlConfig.rangeDriftReversalPreTp1ProfitLockTriggerPercent
                    else -> tpSlConfig.preTp1ProfitLockTriggerPercent
                }
        return premiumAdjustedPreTp1TriggerPercent(
            request = request,
            baselineTrigger = baselineTrigger,
            guardianConfig = guardianConfig,
        )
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

    private fun trailingStopPrice(
        side: FuturesTpSlPolicyEngine.Side,
        latestPrice: Double,
        gapPercent: Double,
    ): Double {
        val gap = abs(gapPercent) / 100.0
        return when (side) {
            FuturesTpSlPolicyEngine.Side.LONG -> latestPrice * (1.0 - gap)
            FuturesTpSlPolicyEngine.Side.SHORT -> latestPrice * (1.0 + gap)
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

    private companion object {
        private const val ACTIVE_TRAILING_GAP_PERCENT = 0.30
    }
}

private fun premiumAdjustedPreTp1TriggerPercent(
    request: ActivePositionGuardianStopPolicy.Request,
    baselineTrigger: Double,
    guardianConfig: PositionGuardianConfig,
): Double {
    if (!guardianConfig.premiumEarlyProtectionEnabled) return baselineTrigger
    if (guardianConfig.premiumEarlyProtectionTriggerPercent >= baselineTrigger) return baselineTrigger
    val entryNotional = abs(request.position.positionAmt) * request.entryPrice
    val premiumPosition =
        entryNotional >= guardianConfig.premiumEarlyProtectionMinNotional &&
            request.position.leverage.toDouble() >= guardianConfig.premiumEarlyProtectionMinLeverage
    return if (premiumPosition) guardianConfig.premiumEarlyProtectionTriggerPercent else baselineTrigger
}
