package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseHistoricalOrderSummary
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.persistence.RealExecutionCostRepository
import java.time.Instant
import kotlin.math.abs

internal class CoinbaseIntxAttachedStopCloseBackfillService(
    private val productId: String,
    private val capture: (OrderIntent, FuturesExecutionIntent, String) -> CoinbaseIntxRealExecutionCostCaptureService.CaptureOutcome,
    private val realExecutionCostRepository: RealExecutionCostRepository?,
    private val filledOrdersProvider: (String) -> List<CoinbaseHistoricalOrderSummary>,
) {
    fun backfillFlatClose(
        state: PositionGuardianState,
        now: Instant,
    ): Boolean {
        val costRepository = realExecutionCostRepository ?: return false
        val closeSide = state.closeSide() ?: return false
        val filledOrders =
            runCatching { filledOrdersProvider(productId) }
                .getOrElse { error ->
                    logLookupError(state, error)
                    return false
                }
        val match = findMatchingCloseOrder(filledOrders, state, closeSide, costRepository)

        if (match == null) {
            BotLogger.info(
                "ATTACHED_STOP_CLOSE backfill skipped: no matching filled close order " +
                    "guardianId=${state.guardianId}, symbol=${state.symbol}, side=${state.side}, qty=${state.quantity}",
            )
            return false
        }

        val closeIntent = state.toAttachedStopCloseIntent(closeSide = closeSide, matchedOrder = match, now = now)
        val outcome =
            capture(closeIntent, FuturesExecutionIntent.STOP_UPDATE, match.orderId)
        val captured = outcome == CoinbaseIntxRealExecutionCostCaptureService.CaptureOutcome.CAPTURED
        BotLogger.info(
            "ATTACHED_STOP_CLOSE backfill result: guardianId=${state.guardianId}, symbol=${state.symbol}, " +
                "matchedOrderId=${match.orderId}, captured=$captured, outcome=$outcome",
        )
        return captured
    }

    private fun findMatchingCloseOrder(
        orders: List<CoinbaseHistoricalOrderSummary>,
        state: PositionGuardianState,
        closeSide: OrderSide,
        costRepository: RealExecutionCostRepository,
    ): CoinbaseHistoricalOrderSummary? =
        orders
            .asSequence()
            .filter { it.productId.equals(productId, ignoreCase = true) }
            .filter { it.status.equals("FILLED", ignoreCase = true) }
            .filter { it.side.equals(closeSide.name, ignoreCase = true) }
            .filter { it.orderId != state.sourceOrderId }
            .filter { costRepository.findByOrderId(it.orderId) == null }
            .filter { it.isNotBeforeOpenGrace(state) }
            .filter { it.filledSizeDouble()?.matchesQuantity(state.quantity) == true }
            .sortedBy { it.executionInstant() ?: Instant.MAX }
            .firstOrNull()

    private fun CoinbaseHistoricalOrderSummary.isNotBeforeOpenGrace(state: PositionGuardianState): Boolean =
        executionInstant()?.isBefore(state.openedAt.minusSeconds(MATCH_LOOKBACK_GRACE_SECONDS)) != true

    private fun PositionGuardianState.toAttachedStopCloseIntent(
        closeSide: OrderSide,
        matchedOrder: CoinbaseHistoricalOrderSummary,
        now: Instant,
    ): OrderIntent {
        val fillPrice = matchedOrder.averageFilledPrice?.toDoubleOrNull()?.takeIf { it > 0.0 }
        return OrderIntent(
            intentId = "$symbol#$now#${closeSide.name}#ATTACHED_STOP_CLOSE",
            sourceDecisionTimestamp = openedAt.toString(),
            symbol = symbol,
            strategyVersion = "FUTURES_LIVE",
            experimentName = null,
            executionMode = ExecutionMode.FUTURES_LIVE,
            side = closeSide,
            estimatedPrice = fillPrice ?: currentStopPrice ?: entryPrice,
            requestedTradeAllocationPercent = 100.0,
            estimatedNotionalEur = quantity * (fillPrice ?: entryPrice),
            estimatedQuantityBtc = quantity,
            riskApproved = true,
            strategyReason = "INTX PERP attached stop close backfill",
            riskReason = "Exchange reported flat after attached protective stop",
            status = OrderIntentStatus.CREATED,
            statusReason = "Ready for attached stop close backfill capture",
            createdAt = now.toString(),
            updatedAt = now.toString(),
        )
    }

    private fun logLookupError(
        state: PositionGuardianState,
        error: Throwable,
    ) {
        BotLogger.error(
            "ATTACHED_STOP_CLOSE backfill failed: filled-order lookup error " +
                "symbol=${state.symbol}, productId=$productId, error=${error.message ?: "unknown"}",
        )
    }

    private fun PositionGuardianState.closeSide(): OrderSide? =
        when (side.uppercase()) {
            "LONG" -> OrderSide.SELL
            "SHORT" -> OrderSide.BUY
            else -> null
        }

    private fun CoinbaseHistoricalOrderSummary.executionInstant(): Instant? {
        return parseInstant(lastFillTime) ?: parseInstant(createdTime)
    }

    private fun parseInstant(value: String?): Instant? {
        return value?.let { runCatching { Instant.parse(it) }.getOrNull() }
    }

    private fun CoinbaseHistoricalOrderSummary.filledSizeDouble(): Double? = filledSize?.toDoubleOrNull()

    private fun Double.matchesQuantity(expected: Double): Boolean {
        if (this <= 0.0 || expected <= 0.0) return false
        val tolerance = maxOf(ABSOLUTE_QTY_TOLERANCE, expected * RELATIVE_QTY_TOLERANCE)
        return abs(this - expected) <= tolerance
    }

    private companion object {
        const val MATCH_LOOKBACK_GRACE_SECONDS = 120L
        const val RELATIVE_QTY_TOLERANCE = 0.02
        const val ABSOLUTE_QTY_TOLERANCE = 0.0000001
    }
}
