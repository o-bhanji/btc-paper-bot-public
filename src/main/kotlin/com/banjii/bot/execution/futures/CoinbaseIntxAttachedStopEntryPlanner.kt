package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseAttachedTriggerBracketGtc
import com.banjii.bot.exchange.coinbase.CoinbaseProductRules
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.OrderSide
import java.math.BigDecimal
import java.math.RoundingMode

internal object CoinbaseIntxAttachedStopEntryPlanner {
    fun plan(
        request: FuturesLiveExecutionService.Request,
        orderSide: OrderSide,
        productRules: CoinbaseProductRules?,
    ): CoinbaseAttachedTriggerBracketGtc? {
        if (!isEligible(request)) return null
        val rawStop =
            when (orderSide) {
                OrderSide.BUY -> request.latestPrice * (1.0 - request.stopLossPercent / PERCENT_BASE)
                OrderSide.SELL -> request.latestPrice * (1.0 + request.stopLossPercent / PERCENT_BASE)
            }
        val roundingMode =
            when (orderSide) {
                OrderSide.BUY -> RoundingMode.DOWN
                OrderSide.SELL -> RoundingMode.UP
            }
        val normalizedStop =
            CoinbaseIntxOrderSizing.normalizePrice(
                value = rawStop,
                quoteIncrement = productRules?.quoteIncrement?.toBigDecimalOrNull() ?: DEFAULT_QUOTE_INCREMENT,
                roundingMode = roundingMode,
            )
        return CoinbaseAttachedTriggerBracketGtc(
            stopTriggerPrice = normalizedStop.stripTrailingZeros().toPlainString(),
        )
    }

    private fun isEligible(request: FuturesLiveExecutionService.Request): Boolean =
        request.executionIntent == FuturesExecutionIntent.NORMAL_ENTRY &&
            request.tpSlExchangeSyncEnabled &&
            request.requireExchangeStopLoss &&
            request.latestPrice > 0.0 &&
            request.stopLossPercent > 0.0

    private val DEFAULT_QUOTE_INCREMENT = BigDecimal("0.1")
    private const val PERCENT_BASE = 100.0
}
