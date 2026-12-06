package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseAttachedTriggerBracketGtc
import com.banjii.bot.exchange.coinbase.CoinbaseBestQuote
import com.banjii.bot.exchange.coinbase.CoinbaseCreateLimitOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseProductRules
import com.banjii.bot.model.OrderSide
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant

/**
 * Decides whether an entry can rest on the book, and at what price.
 *
 * Returns `null` whenever resting would be unsafe or impossible, and the caller falls back to the
 * market order every entry has used to date. Falling back is always correct: a market entry is the
 * behaviour in production today, so the worst outcome of a refusal here is that nothing changes.
 * Guessing a price is not similarly safe.
 *
 * The planner never decides *whether to trade* — that is settled long before it is asked. It only
 * decides how the order is submitted.
 */
internal object PassiveEntryOrderPlanner {
    data class Plan(
        val request: CoinbaseCreateLimitOrderRequest,
        val expiresAt: Instant,
    )

    /** Why an entry could not rest, for the log. `null` return values are never silent. */
    enum class Refusal {
        DISABLED,
        NO_QUOTE,
        CROSSED_BOOK,
        BELOW_MIN_NOTIONAL,
        INVALID_SIZE,
    }

    data class Decision(
        val plan: Plan?,
        val refusal: Refusal?,
    )

    @Suppress("LongParameterList")
    fun plan(
        clientOrderId: String,
        productId: String,
        side: OrderSide,
        baseSize: String,
        leverage: String,
        quote: CoinbaseBestQuote?,
        productRules: CoinbaseProductRules?,
        waitMinutes: Long,
        attachedTriggerBracketGtc: CoinbaseAttachedTriggerBracketGtc?,
        now: Instant,
    ): Decision {
        if (waitMinutes <= 0) return Decision(plan = null, refusal = Refusal.DISABLED)
        if (quote == null) return Decision(plan = null, refusal = Refusal.NO_QUOTE)
        // A crossed book cannot be rested against: the passive price on one side is through the
        // other, so post_only would reject it. Transient, and worth no cleverness.
        if (quote.crossed) return Decision(plan = null, refusal = Refusal.CROSSED_BOOK)

        val size = baseSize.toBigDecimalOrNull()
        if (size == null || size <= BigDecimal.ZERO) return Decision(plan = null, refusal = Refusal.INVALID_SIZE)

        val limitPrice = restingPrice(side, quote, productRules)
        if (limitPrice <= BigDecimal.ZERO) return Decision(plan = null, refusal = Refusal.NO_QUOTE)

        // Account-specific historical detail omitted.
        // it during the step 1 probe. Sizing already applies the floor against the last trade, but a
        // buy rests below that price, so the check is repeated against the price actually submitted.
        val minNotional = productRules?.quoteMinSize?.toBigDecimalOrNull()
        if (minNotional != null && minNotional > BigDecimal.ZERO && size.multiply(limitPrice) < minNotional) {
            return Decision(plan = null, refusal = Refusal.BELOW_MIN_NOTIONAL)
        }

        val expiresAt = now.plus(Duration.ofMinutes(waitMinutes))
        return Decision(
            plan =
                Plan(
                    request =
                        CoinbaseCreateLimitOrderRequest(
                            clientOrderId = clientOrderId,
                            productId = productId,
                            side = side.name,
                            baseSize = baseSize,
                            limitPrice = limitPrice.stripTrailingZeros().toPlainString(),
                            endTime = expiresAt,
                            leverage = leverage,
                            postOnly = true,
                            attachedTriggerBracketGtc = attachedTriggerBracketGtc,
                        ),
                    expiresAt = expiresAt,
                ),
            refusal = null,
        )
    }

    /**
     * The passive price, rounded so it cannot drift across the spread.
     *
     * A buy joins the bid and rounds **down**; a sell joins the ask and rounds **up**. Rounding the
     * other way — or to nearest — can push the price through the touch on a product with a coarse
     * `quote_increment`, and `post_only` answers that with a rejection rather than a fill. Rounding
     * outward is always accepted; it only ever costs queue position.
     */
    private fun restingPrice(
        side: OrderSide,
        quote: CoinbaseBestQuote,
        productRules: CoinbaseProductRules?,
    ): BigDecimal {
        val raw = quote.restingPriceFor(side.name)
        val increment = productRules?.quoteIncrement?.toBigDecimalOrNull()
        val roundingMode =
            when (side) {
                OrderSide.BUY -> RoundingMode.DOWN
                OrderSide.SELL -> RoundingMode.UP
            }
        return CoinbaseIntxOrderSizing.normalizePrice(
            value = raw,
            quoteIncrement = increment,
            roundingMode = roundingMode,
        )
    }
}
