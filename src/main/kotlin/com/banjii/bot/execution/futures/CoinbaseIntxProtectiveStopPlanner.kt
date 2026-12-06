package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseProductRules
import com.banjii.bot.model.OrderSide
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class CoinbaseIntxPlannedProtectiveStop(
    val side: OrderSide,
    val stopDirection: String,
    val normalizedQuantity: Double,
    val normalizedStopPrice: BigDecimal,
    val normalizedLimitPrice: BigDecimal,
)

internal class CoinbaseIntxProtectiveStopPlanner(
    private val stopLimitOffsetPercent: Double,
    private val percentBase: Double,
    private val defaultQuoteIncrement: BigDecimal,
) {
    fun reconcileMissingStopTriggerPrice(
        position: FuturesLiveExecutionService.PositionSnapshot,
        latestPrice: Double,
        stopLossPercent: Double,
    ): Double? {
        if (latestPrice <= 0.0 || stopLossPercent <= 0.0) return null
        val lossFraction = stopLossPercent / percentBase
        if (lossFraction <= 0.0) return null

        val referencePrice =
            if (position.entryPrice > 0.0) {
                position.entryPrice
            } else {
                latestPrice
            }
        val isLong = position.positionAmt > 0.0

        return if (isLong) {
            val rawStop = referencePrice * (1.0 - lossFraction)
            val maxValidStop = latestPrice * (1.0 - lossFraction)
            min(rawStop, maxValidStop)
        } else {
            val rawStop = referencePrice * (1.0 + lossFraction)
            val minValidStop = latestPrice * (1.0 + lossFraction)
            max(rawStop, minValidStop)
        }
    }

    fun plan(
        position: FuturesLiveExecutionService.PositionSnapshot,
        stopTriggerPrice: Double,
        latestPrice: Double,
        productRules: CoinbaseProductRules?,
    ): CoinbaseIntxPlannedProtectiveStop? {
        val isLong = position.positionAmt > 0.0
        val side = if (isLong) OrderSide.SELL else OrderSide.BUY
        val stopDirection = if (isLong) "STOP_DIRECTION_STOP_DOWN" else "STOP_DIRECTION_STOP_UP"
        val rawQty = abs(position.positionAmt)
        val normalizedQuantity =
            CoinbaseIntxOrderSizing.normalizeBaseSize(
                requestedQuantity = rawQty,
                latestPrice = latestPrice.coerceAtLeast(stopTriggerPrice),
                baseIncrement = productRules?.baseIncrement,
                baseMinSize = productRules?.baseMinSize,
                quoteMinSize = productRules?.quoteMinSize,
            )
        if (normalizedQuantity <= 0.0) return null

        val quoteIncrement = productRules?.quoteIncrement?.toBigDecimalOrNull() ?: defaultQuoteIncrement
        val effectiveStopTriggerPrice =
            CoinbaseIntxOrderSizing.adjustStopTriggerToPositionSide(
                candidateStopPrice = stopTriggerPrice,
                latestPrice = latestPrice,
                isLongPosition = isLong,
                quoteIncrement = quoteIncrement,
            )
        val limitPrice =
            if (isLong) {
                effectiveStopTriggerPrice * (1.0 - stopLimitOffsetPercent / percentBase)
            } else {
                effectiveStopTriggerPrice * (1.0 + stopLimitOffsetPercent / percentBase)
            }
        val normalizedStopPrice =
            CoinbaseIntxOrderSizing.normalizePrice(
                value = effectiveStopTriggerPrice,
                quoteIncrement = quoteIncrement,
                roundingMode = if (isLong) RoundingMode.DOWN else RoundingMode.UP,
            )
        val normalizedLimitPrice =
            CoinbaseIntxOrderSizing.normalizePrice(
                value = limitPrice,
                quoteIncrement = quoteIncrement,
                roundingMode = if (isLong) RoundingMode.DOWN else RoundingMode.UP,
            )

        return CoinbaseIntxPlannedProtectiveStop(
            side = side,
            stopDirection = stopDirection,
            normalizedQuantity = normalizedQuantity,
            normalizedStopPrice = normalizedStopPrice,
            normalizedLimitPrice = normalizedLimitPrice,
        )
    }
}
