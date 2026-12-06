package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseProductRules
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.OrderSide
import com.banjii.bot.model.TradeSignal
import kotlin.math.min

internal data class CoinbaseIntxOrderIntent(
    val sideLabel: String,
    val orderSide: OrderSide,
    val targetNotional: Double,
    val approximateQuantity: Double,
)

internal data class CoinbaseIntxReduceOnlyOrderSizing(
    val maxReducibleQty: Double,
    val maxReducibleNotional: Double,
)

internal data class CoinbaseIntxOrderIntentBuildResult(
    val intent: CoinbaseIntxOrderIntent? = null,
    val partialTpSkippedSmallPosition: Boolean = false,
)

internal object CoinbaseIntxOrderIntentBuilder {
    data class Input(
        val request: FuturesLiveExecutionService.Request,
        val lifecycleCloseTargetNotional: Double?,
        val reduceOnlySizing: CoinbaseIntxReduceOnlyOrderSizing?,
        val productRules: CoinbaseProductRules?,
    )

    fun build(input: Input): CoinbaseIntxOrderIntentBuildResult {
        val request = input.request
        val targetNotional = resolveTargetNotional(input)
        val isBuy = request.signal == TradeSignal.WOULD_BUY
        val sizing = normalizeOrderSizing(request, targetNotional, input.reduceOnlySizing?.maxReducibleQty, input.productRules)
        if (sizing.normalizedQuantity <= 0.0) {
            logNonPositiveBaseSize(sizing)
            return CoinbaseIntxOrderIntentBuildResult()
        }
        if (input.reduceOnlySizing != null && sizing.exceedsReduceOnlySize(input.reduceOnlySizing.maxReducibleQty)) {
            logReduceOnlySizeExceeded(sizing, input.reduceOnlySizing.maxReducibleQty)
            return CoinbaseIntxOrderIntentBuildResult()
        }
        if (shouldSkipPartialTpSmallPosition(request.executionIntent, sizing, input.reduceOnlySizing?.maxReducibleQty)) {
            logSkippedPartialTpSmallPosition(
                requestedPartialPercent = request.tradeAllocationPercent,
                positionQty = input.reduceOnlySizing?.maxReducibleQty ?: 0.0,
                calculatedCloseQty = sizing.cappedQuantity,
                roundedCloseQty = sizing.normalizedQuantity,
                baseMinSize = sizing.productRules?.baseMinSize,
            )
            return CoinbaseIntxOrderIntentBuildResult(partialTpSkippedSmallPosition = true)
        }
        if (sizing.isBelowBaseMinimum()) {
            logBaseSizeBelowMinimum(sizing)
            return CoinbaseIntxOrderIntentBuildResult()
        }
        return CoinbaseIntxOrderIntentBuildResult(
            intent =
                CoinbaseIntxOrderIntent(
                    sideLabel = sideLabel(isBuy, request.executionIntent),
                    orderSide = if (isBuy) OrderSide.BUY else OrderSide.SELL,
                    targetNotional = targetNotional,
                    approximateQuantity = sizing.normalizedQuantity,
                ),
        )
    }

    private fun resolveTargetNotional(input: Input): Double {
        val request = input.request
        val requestedNotional =
            when {
                input.lifecycleCloseTargetNotional != null -> input.lifecycleCloseTargetNotional
                request.executionIntent == FuturesExecutionIntent.PARTIAL_TP && input.reduceOnlySizing != null ->
                    input.reduceOnlySizing.maxReducibleNotional * (request.tradeAllocationPercent / PERCENT_BASE)
                else ->
                    min(
                        request.portfolio.portfolioValue * (request.tradeAllocationPercent / PERCENT_BASE),
                        request.maxNotionalEuro,
                    )
            }
        return min(requestedNotional, input.reduceOnlySizing?.maxReducibleNotional ?: Double.MAX_VALUE)
    }

    private fun normalizeOrderSizing(
        request: FuturesLiveExecutionService.Request,
        targetNotional: Double,
        maxReducibleQty: Double?,
        productRules: CoinbaseProductRules?,
    ): OrderSizing {
        val requestedQuantity = targetNotional / request.latestPrice
        val cappedQuantity = min(requestedQuantity, maxReducibleQty ?: requestedQuantity)
        val normalizedQuantity =
            CoinbaseIntxOrderSizing.normalizeBaseSize(
                requestedQuantity = cappedQuantity,
                latestPrice = request.latestPrice,
                baseIncrement = productRules?.baseIncrement,
                baseMinSize = productRules?.baseMinSize,
                quoteMinSize = productRules?.quoteMinSize,
            )
        return OrderSizing(
            productRules = productRules,
            cappedQuantity = cappedQuantity,
            normalizedQuantity = normalizedQuantity,
        )
    }

    private fun shouldSkipPartialTpSmallPosition(
        executionIntent: FuturesExecutionIntent,
        sizing: OrderSizing,
        maxReducibleQty: Double?,
    ): Boolean {
        if (executionIntent != FuturesExecutionIntent.PARTIAL_TP || maxReducibleQty == null) return false
        val remainingQty = maxReducibleQty - sizing.normalizedQuantity
        if (remainingQty <= REDUCE_ONLY_QTY_EPSILON) return true
        val baseMinSize = sizing.productRules?.baseMinSize?.toDoubleOrNull()
        return sizing.cappedQuantity < maxReducibleQty &&
            baseMinSize != null &&
            remainingQty < baseMinSize
    }

    private fun sideLabel(
        isBuy: Boolean,
        executionIntent: FuturesExecutionIntent,
    ): String =
        if (isReduceOnlyExecutionIntent(executionIntent)) {
            if (isBuy) "BUY_CLOSE" else "SELL_CLOSE"
        } else {
            if (isBuy) "BUY_LONG" else "SELL_SHORT"
        }

    private fun isReduceOnlyExecutionIntent(executionIntent: FuturesExecutionIntent): Boolean =
        executionIntent == FuturesExecutionIntent.LIFECYCLE_CLOSE ||
            executionIntent == FuturesExecutionIntent.PARTIAL_TP ||
            executionIntent == FuturesExecutionIntent.NORMAL_REDUCE

    private fun logNonPositiveBaseSize(sizing: OrderSizing) {
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX) skipped: normalized base size is non-positive. " +
                "requestedQty=${"%.8f".format(sizing.cappedQuantity)}, " +
                "baseIncrement=${sizing.productRules?.baseIncrement}, " +
                "baseMinSize=${sizing.productRules?.baseMinSize}, quoteMinSize=${sizing.productRules?.quoteMinSize}",
        )
    }

    private fun logReduceOnlySizeExceeded(
        sizing: OrderSizing,
        maxReducibleQty: Double,
    ) {
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX) skipped: normalized reduce-only size exceeds open position. " +
                "normalizedQty=${"%.8f".format(sizing.normalizedQuantity)}, " +
                "maxReducibleQty=${"%.8f".format(maxReducibleQty)}",
        )
    }

    private fun logBaseSizeBelowMinimum(sizing: OrderSizing) {
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX) skipped: normalized base size below minimum. " +
                "requestedQty=${"%.8f".format(sizing.cappedQuantity)}, " +
                "normalizedQty=${"%.8f".format(sizing.normalizedQuantity)}, " +
                "baseMinSize=${sizing.productRules?.baseMinSize}, " +
                "baseIncrement=${sizing.productRules?.baseIncrement}, quoteMinSize=${sizing.productRules?.quoteMinSize}",
        )
    }

    private fun logSkippedPartialTpSmallPosition(
        requestedPartialPercent: Double,
        positionQty: Double,
        calculatedCloseQty: Double,
        roundedCloseQty: Double,
        baseMinSize: String?,
    ) {
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX) skipped PARTIAL_TP: rounded close would flatten or dust position. " +
                "requestedPartialPercent=${"%.2f".format(requestedPartialPercent)}, " +
                "positionQty=${"%.8f".format(positionQty)}, " +
                "calculatedCloseQty=${"%.8f".format(calculatedCloseQty)}, " +
                "roundedCloseQty=${"%.8f".format(roundedCloseQty)}, " +
                "remainingQty=${"%.8f".format(positionQty - roundedCloseQty)}, " +
                "baseMinSize=$baseMinSize, finalAction=SKIP_PARTIAL_TP_SMALL_POSITION",
        )
    }

    private data class OrderSizing(
        val productRules: CoinbaseProductRules?,
        val cappedQuantity: Double,
        val normalizedQuantity: Double,
    ) {
        fun exceedsReduceOnlySize(maxReducibleQty: Double): Boolean = normalizedQuantity > maxReducibleQty + REDUCE_ONLY_QTY_EPSILON

        fun isBelowBaseMinimum(): Boolean = productRules?.baseMinSize?.toDoubleOrNull()?.let { normalizedQuantity < it } == true
    }

    private const val PERCENT_BASE = 100.0
    private const val REDUCE_ONLY_QTY_EPSILON = 1e-9
}
