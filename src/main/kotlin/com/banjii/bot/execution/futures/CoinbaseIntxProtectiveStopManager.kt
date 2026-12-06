package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderResult
import com.banjii.bot.exchange.coinbase.CoinbaseEditStopOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseOpenOrderSummary
import com.banjii.bot.exchange.coinbase.CoinbaseOrderExecutionClient
import com.banjii.bot.execution.futures.ports.CoinbaseIntxOrderSubmissionPort
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.OrderSide

internal data class CoinbaseAttachedProtectiveStopEditRequest(
    val side: OrderSide,
    val stopPrice: String,
    val plannedReplacementLimitPrice: String,
    val size: String,
    val averageEntryPrice: String?,
)

internal class CoinbaseIntxProtectiveStopManager(
    private val productId: String,
    private val orderExecutionClient: CoinbaseOrderExecutionClient?,
    private val orderSubmissionPort: CoinbaseIntxOrderSubmissionPort?,
) {
    fun hasOpenProtectiveStop(side: OrderSide): Boolean =
        findExistingProtectiveStops(
            side = side,
            includeAttachedStopsWithUntrustedSide = true,
        ).isNotEmpty()

    /**
     * The tightest protective stop actually resting at the venue for [side], or null if none is
     * readable.
     *
     * The position guardian works from its own memory of what it submitted, and replaces a stop by
     * cancelling it. When something else has tightened the stop — the account holder, by hand — that
     * memory is stale and the replacement is a downgrade. This is what lets it check first.
     *
     * The tightest is taken, not the first: more than one protective order can rest at once during a
     * replacement, and the guardian must not talk itself past the strongest protection present.
     *
     * A protective stop closes a **long** by selling below it and a **short** by buying above it, so
     * "tightest" is the highest sell trigger and the lowest buy trigger.
     */
    fun liveProtectiveStopPrice(side: OrderSide): Double? {
        val prices =
            findExistingProtectiveStops(
                side = side,
                includeAttachedStopsWithUntrustedSide = true,
            ).mapNotNull { order ->
                (order.stopTriggerPrice ?: order.stopPrice)?.toDoubleOrNull()?.takeIf { it > 0.0 }
            }
        return when (side) {
            OrderSide.SELL -> prices.maxOrNull()
            OrderSide.BUY -> prices.minOrNull()
        }
    }

    fun cancelExistingProtectiveStops(side: OrderSide): Boolean {
        return cancelProtectiveStops(
            side = side,
            abortOnFailure = true,
            includeAttachedStopsWithUntrustedSide = true,
        )
    }

    fun editExistingAttachedProtectiveStop(editRequest: CoinbaseAttachedProtectiveStopEditRequest): CoinbaseCreateOrderResult? {
        val existingStop =
            findExistingProtectiveStops(
                side = editRequest.side,
                includeAttachedStopsWithUntrustedSide = true,
            ).firstOrNull { it.isEditableAttachedStop() }
        if (existingStop == null) return null
        val coinbaseRequest =
            CoinbaseEditStopOrderRequest(
                orderId = existingStop.orderId,
                size = editRequest.size,
                stopPrice = editRequest.stopPrice,
                averageEntryPrice = editRequest.averageEntryPrice,
            )
        val result =
            orderSubmissionPort?.editStopOrder(coinbaseRequest)
                ?: orderExecutionClient?.editStopOrder(coinbaseRequest)
                ?: CoinbaseCreateOrderResult(
                    success = false,
                    orderId = existingStop.orderId,
                    errorMessage = "UNKNOWN: no Coinbase edit client configured",
                )
        if (result.success) {
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX): edited protective stop " +
                    "orderId=${existingStop.orderId}, stop=${editRequest.stopPrice}, " +
                    "takeProfitEditPrice=omitted, " +
                    "fallbackReplacementLimit=${editRequest.plannedReplacementLimitPrice}, " +
                    "size=${editRequest.size}, ${existingStop.describeForStopEdit()}",
            )
        } else {
            BotLogger.error(
                "FUTURES_LIVE(COINBASE_PERP_INTX): protective stop edit failed " +
                    "orderId=${existingStop.orderId}, stop=${editRequest.stopPrice}, " +
                    "takeProfitEditPrice=omitted, " +
                    "fallbackReplacementLimit=${editRequest.plannedReplacementLimitPrice}, " +
                    "size=${editRequest.size}, ${existingStop.describeForStopEdit()}, " +
                    "error=${result.errorMessage ?: "unknown"}; replacement fallback disabled",
            )
        }
        return result
    }

    fun cancelProtectiveStops(
        side: OrderSide,
        abortOnFailure: Boolean,
    ): Boolean =
        cancelProtectiveStops(
            side = side,
            abortOnFailure = abortOnFailure,
            includeAttachedStopsWithUntrustedSide = false,
        )

    private fun cancelProtectiveStops(
        side: OrderSide,
        abortOnFailure: Boolean,
        includeAttachedStopsWithUntrustedSide: Boolean,
    ): Boolean {
        val existingStops =
            findExistingProtectiveStops(
                side = side,
                includeAttachedStopsWithUntrustedSide = includeAttachedStopsWithUntrustedSide,
            )
        if (existingStops.isEmpty()) return true

        val existingIds = existingStops.map { it.orderId }
        val cancelResult =
            orderSubmissionPort?.cancelOrders(existingIds)
                ?: orderExecutionClient?.cancelOrders(existingIds)
        if (cancelResult == null || !cancelResult.success) {
            if (abortOnFailure) {
                BotLogger.error(
                    "FUTURES_LIVE(COINBASE_PERP_INTX): protective stop update aborted. " +
                        "failed to cancel existing stops ids=${existingIds.joinToString(",")}, " +
                        "error=${cancelResult?.errorMessage ?: "unknown"}",
                )
            } else {
                BotLogger.error(
                    "FUTURES_LIVE(COINBASE_PERP_INTX): stale protective stop cleanup failed " +
                        "ids=${existingIds.joinToString(",")}, error=${cancelResult?.errorMessage ?: "unknown"}",
                )
            }
            return false
        }
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX): canceled existing protective stops ids=${existingIds.joinToString(",")}",
        )
        return true
    }

    fun cancelAllProtectiveStops(): Boolean {
        val existingStops = findAllOpenProtectiveStops()
        if (existingStops.isEmpty()) return true

        val existingIds = existingStops.map { it.orderId }
        val cancelResult =
            orderSubmissionPort?.cancelOrders(existingIds)
                ?: orderExecutionClient?.cancelOrders(existingIds)
        if (cancelResult == null || !cancelResult.success) {
            BotLogger.error(
                "FUTURES_LIVE(COINBASE_PERP_INTX): stale protective stop cleanup failed " +
                    "ids=${existingIds.joinToString(",")}, error=${cancelResult?.errorMessage ?: "unknown"}",
            )
            return false
        }
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX): canceled protective stops after close ids=${existingIds.joinToString(",")}",
        )
        return true
    }

    private fun findExistingProtectiveStops(
        side: OrderSide,
        includeAttachedStopsWithUntrustedSide: Boolean,
    ): List<CoinbaseOpenOrderSummary> {
        return findAllOpenProtectiveStops().filter { order ->
            order.productId.equals(productId, ignoreCase = true) &&
                order.isProtectiveStopFor(
                    side = side,
                    includeAttachedStopsWithUntrustedSide = includeAttachedStopsWithUntrustedSide,
                )
        }
    }

    private fun findAllOpenProtectiveStops(): List<CoinbaseOpenOrderSummary> {
        val openOrders =
            runCatching {
                orderSubmissionPort?.listOpenOrders(productId)
                    ?: orderExecutionClient?.listOpenOrders(productId)
                    ?: emptyList()
            }.getOrElse { error ->
                BotLogger.error(
                    "FUTURES_LIVE(COINBASE_PERP_INTX): open-order scan failed for protective stop sync: ${error.message}",
                )
                return emptyList()
            }

        return openOrders.filter { order ->
            order.productId.equals(productId, ignoreCase = true) &&
                order.status.equals("OPEN", ignoreCase = true) &&
                order.isProtectiveStop()
        }
    }
}

private fun CoinbaseOpenOrderSummary.isEditableAttachedStop(): Boolean =
    orderType.equals("BRACKET", ignoreCase = true) ||
        orderConfigurationType?.contains("trigger_bracket", ignoreCase = true) == true ||
        attachedOrderConfigurationType?.contains("trigger_bracket", ignoreCase = true) == true

private fun CoinbaseOpenOrderSummary.describeForStopEdit(): String =
    "orderId=$orderId, orderType=${orderType ?: "unknown"}, " +
        "orderConfig=${orderConfigurationType ?: "none"}, " +
        "attachedConfig=${attachedOrderConfigurationType ?: "none"}, " +
        "price=${price ?: "none"}, limitPrice=${limitPrice ?: "none"}, " +
        "stopTrigger=${stopTriggerPrice ?: "none"}, stopPrice=${stopPrice ?: "none"}, " +
        "originatingOrderId=${originatingOrderId ?: "none"}, attachedOrderId=${attachedOrderId ?: "none"}"

private fun CoinbaseOpenOrderSummary.isProtectiveStop(): Boolean =
    orderType?.contains("STOP", ignoreCase = true) == true ||
        isEditableAttachedStop()

private fun CoinbaseOpenOrderSummary.isProtectiveStopFor(
    side: OrderSide,
    includeAttachedStopsWithUntrustedSide: Boolean,
): Boolean {
    if (isEditableAttachedStop()) return includeAttachedStopsWithUntrustedSide
    return orderType?.contains("STOP", ignoreCase = true) == true &&
        this.side.equals(side.name, ignoreCase = true)
}
