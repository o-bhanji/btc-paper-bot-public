package com.banjii.bot.exchange.coinbase

import java.time.Instant

private const val FRACTION_TO_PERCENT = 100.0

/**
 * Coinbase reports `funding_rate` as a decimal fraction per hour (`0.000013` means `0.0013%`), so it
 * must be scaled by 100 to become the percent-per-hour the field names claim. Shared by the capture
 * path and the attribution reader so the unit contract is defined exactly once.
 *
 * Returns null when unparseable, leaving the failure mode to the caller.
 */
internal fun String.fundingRateFractionToPercentPerHour(): Double? =
    trim()
        .removeSuffix("%")
        .toDoubleOrNull()
        ?.times(FRACTION_TO_PERCENT)

data class CoinbaseKeyPermissions(
    val canView: Boolean,
    val canTrade: Boolean,
    val canTransfer: Boolean,
    val portfolioUuid: String?,
    val portfolioType: String?,
)

data class CoinbaseAccountSummary(
    val uuid: String,
    val name: String,
    val currency: String,
    val availableValue: String,
    val availableCurrency: String,
    val platform: String?,
)

data class CoinbaseProductRules(
    val productId: String,
    val baseCurrencyId: String,
    val quoteCurrencyId: String,
    val baseIncrement: String,
    val quoteIncrement: String,
    val quoteMinSize: String?,
    val quoteMaxSize: String?,
    val baseMinSize: String?,
    val baseMaxSize: String?,
    val status: String?,
)

/**
 * The account's value at the venue: collateral plus realised P&L, and the P&L of anything still open.
 *
 * The only P&L instrument this system has that a withdrawal cannot corrupt — a balance *change*
 * mixes profit and transfers together, but a series of these makes the transfer a visible step.
 */
data class CoinbaseIntxAccountValue(
    val totalBalance: Double,
    val unrealizedPnl: Double,
) {
    /** What the account would be worth if every position closed right now. */
    val equity: Double get() = totalBalance + unrealizedPnl
}

data class CoinbaseFuturesFundingSnapshot(
    val productId: String,
    val fundingRatePercentPerHour: Double,
    val rawFundingRate: String,
    val fundingTime: String?,
    val fundingInterval: String?,
    val openInterest: String?,
    val indexPrice: Double?,
    val markPrice: Double?,
)

/**
 * Top of book for one product: the best price a buyer is bidding and the best price a seller is
 * asking, with the size resting at each.
 *
 * Needed because a passive entry cannot be priced from the last trade. `post_only` instructs Coinbase
 * to **reject** an order that would cross the spread rather than fill it as a taker, so a buy priced
 * even one tick above the best ask is refused outright. The touch is the reference that keeps a
 * resting order both passive and at the front of the queue.
 *
 * Prices are `Double` to match [CoinbaseFuturesFundingSnapshot] and `fetchCurrentPrice`. Rounding a
 * limit price onto the product's `quote_increment` is a separate concern and belongs to whatever
 * builds the order payload.
 */
data class CoinbaseBestQuote(
    val productId: String,
    val bidPrice: Double,
    val bidSize: Double,
    val askPrice: Double,
    val askSize: Double,
    val at: String?,
) {
    /**
     * True when the best bid is at or above the best ask. Transient and usually a stale snapshot
     * rather than bad data, but a resting order priced from a crossed book would cross the spread and
     * be rejected, so callers must decide explicitly rather than inherit a silent default.
     */
    val crossed: Boolean get() = bidPrice >= askPrice

    val midPrice: Double get() = (bidPrice + askPrice) / 2.0

    /**
     * The spread as a percentage of the mid — what immediacy costs on top of the fee, and the natural
     * upper bound on what resting can save.
     */
    val spreadPercent: Double get() = (askPrice - bidPrice) / midPrice * FRACTION_TO_PERCENT

    /**
     * The passive price for [side]: a buyer joins the bid, a seller joins the ask. Resting *at* the
     * touch queues behind existing orders at that price but never crosses, so `post_only` accepts it.
     *
     * @param side `BUY` or `SELL`, matching the venue's own casing.
     */
    fun restingPriceFor(side: String): Double =
        when (side.uppercase()) {
            "BUY" -> bidPrice
            "SELL" -> askPrice
            else -> error("Unsupported side '$side' — expected BUY or SELL")
        }
}

/**
 * A resting entry: a good-till-date limit order that Coinbase holds on the book and expires by
 * itself, carrying the same protective bracket a market entry carries today.
 *
 * Separate from [CoinbaseCreateOrderRequest] rather than an optional field on it, so the market path
 * cannot acquire limit-order semantics by accident. The two share nothing but a bracket.
 *
 * [endTime] is an [Instant] rather than a preformatted string because the expiry is the
 * safety property — the order stops existing without anyone needing to act — and a caller that can
 * pass a malformed timestamp can pass one that never expires.
 */
data class CoinbaseCreateLimitOrderRequest(
    val clientOrderId: String,
    val productId: String,
    val side: String,
    val baseSize: String,
    val limitPrice: String,
    val endTime: Instant,
    val leverage: String,
    val marginType: String = "CROSS",
    /**
     * Instructs Coinbase to reject the order outright if it would cross the spread, rather than
     * filling it as a taker. Defaults on: paying the taker fee is the exact outcome a resting entry
     * exists to avoid, so crossing must fail loudly rather than succeed expensively.
     */
    val postOnly: Boolean = true,
    val attachedTriggerBracketGtc: CoinbaseAttachedTriggerBracketGtc? = null,
)

data class CoinbaseCreateOrderRequest(
    val clientOrderId: String,
    val productId: String,
    val side: String,
    val quoteSize: String? = null,
    val baseSize: String? = null,
    val leverage: String,
    val marginType: String = "CROSS",
    val attachedTriggerBracketGtc: CoinbaseAttachedTriggerBracketGtc? = null,
)

data class CoinbaseAttachedTriggerBracketGtc(
    val baseSize: String? = null,
    val limitPrice: String? = null,
    val stopTriggerPrice: String? = null,
)

data class CoinbaseCreateStopOrderRequest(
    val clientOrderId: String,
    val productId: String,
    val side: String,
    val baseSize: String,
    val stopPrice: String,
    val limitPrice: String,
    val stopDirection: String,
    val leverage: String,
    val marginType: String = "CROSS",
)

data class CoinbaseEditStopOrderRequest(
    val orderId: String,
    val price: String? = null,
    val size: String,
    val stopPrice: String,
    val averageEntryPrice: String? = null,
)

data class CoinbaseCreateOrderResult(
    val success: Boolean,
    val orderId: String?,
    val errorMessage: String?,
)

/** One of the account's portfolios. [type] is what identifies which, since names are user-editable. */
data class CoinbasePortfolioSummary(
    val uuid: String,
    val name: String,
    /** `DEFAULT`, `CONSUMER` or `INTX`. Resolve by this, never by [name]. */
    val type: String,
    val deleted: Boolean,
)

/**
 * A transfer of one asset between two portfolios.
 *
 * [units] is a token count, not a cash value, and [currency] is the token's symbol. Sizing a transfer
 * in money would need a price that moves between the read and the transfer, and the state machine
 * confirms arrival by comparing units against the destination balance.
 */
data class CoinbaseMoveFundsRequest(
    val units: String,
    val currency: String,
    val sourcePortfolioUuid: String,
    val targetPortfolioUuid: String,
)

/** [accepted] rather than `success`: the venue acknowledges the transfer, it does not settle it. */
data class CoinbaseMoveFundsResult(
    val accepted: Boolean,
    val errorMessage: String?,
)

data class CoinbaseIntxAllocateRequest(
    val portfolioUuid: String,
    val symbol: String,
    val amount: String,
    val currency: String,
)

data class CoinbaseIntxAllocateResult(
    val success: Boolean,
    val errorMessage: String?,
)

data class CoinbaseGetOrderResult(
    val success: Boolean,
    val orderId: String?,
    val status: String?,
    val rejectReason: String?,
    val rejectMessage: String?,
    val filledSize: String?,
    val averageFilledPrice: String?,
    val totalFees: String?,
    val feeCurrency: String?,
    val errorMessage: String?,
)

data class CoinbaseOpenOrderSummary(
    val orderId: String,
    val productId: String?,
    val side: String?,
    val orderType: String?,
    val status: String?,
    val price: String? = null,
    val orderConfigurationType: String? = null,
    val attachedOrderConfigurationType: String? = null,
    val limitPrice: String? = null,
    val stopTriggerPrice: String? = null,
    val stopPrice: String? = null,
    val originatingOrderId: String? = null,
    val attachedOrderId: String? = null,
)

data class CoinbaseHistoricalOrderSummary(
    val orderId: String,
    val productId: String?,
    val side: String?,
    val status: String?,
    val createdTime: String?,
    val lastFillTime: String?,
    val filledSize: String?,
    val averageFilledPrice: String?,
    val orderType: String? = null,
    val orderConfigurationType: String? = null,
    val attachedOrderConfigurationType: String? = null,
    val originatingOrderId: String? = null,
    val attachedOrderId: String? = null,
)

data class CoinbaseCancelOrdersResult(
    val success: Boolean,
    val canceledOrderIds: List<String>,
    val errorMessage: String?,
)
