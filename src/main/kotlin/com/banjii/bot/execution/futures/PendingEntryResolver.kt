package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseGetOrderResult
import com.banjii.bot.exchange.coinbase.CoinbaseOpenOrderSummary
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import java.math.BigDecimal

/**
 * Works out what became of an entry left resting on the book.
 *
 * Market entries never needed this: submission and outcome were the same event. A resting order
 * outlives the invocation that created it, so on every later cycle the bot must answer two questions
 * before it may consider a new entry — is my previous order still working, and if not, how did it
 * end?
 *
 * **Getting the first question wrong is the expensive failure.** A thirty-minute rest spans six
 * five-minute invocations. A bot that forgets its own resting order submits a new one each cycle and
 * ends up six times the intended size. So every path that cannot prove the order is finished reports
 * [Outcome.StillResting], which blocks further entries. Blocking wrongly costs one skipped trade;
 * the opposite mistake costs six positions.
 *
 * The venue is the authority throughout, matching the rule that the live exchange snapshot is the
 * source of truth. Persisted state supplies only the order id and the attribution behind it.
 */
internal object PendingEntryResolver {
    sealed interface Outcome {
        /** No entry is resting. The bot is free to act on a new signal. */
        data object None : Outcome

        /** An order is still working, or its fate could not be established. Do not enter. */
        data class StillResting(
            val intent: OrderIntent,
            val orderId: String,
            val reason: String,
        ) : Outcome

        /** The order finished. [status] is terminal and the intent should be written back. */
        data class Resolved(
            val intent: OrderIntent,
            val orderId: String,
            val status: OrderIntentStatus,
            val reason: String,
            /**
             * What the venue says actually traded, on the outcomes where something did.
             *
             * Null on every outcome that filled nothing. The position guardian needs the real entry
             * price and size rather than the intent's estimate: it measures profit from the entry,
             * and a stop trailed from an assumed price protects the wrong number.
             */
            val fillPrice: Double? = null,
            val filledQuantity: Double? = null,
        ) : Outcome
    }

    /**
     * @param intents every intent known for this symbol; only those left [OrderIntentStatus.RESTING]
     *   are considered.
     * @param openOrders the venue's current open orders for the product.
     * @param fetchOrder looks up a single order's terminal state. Called only when the order has left
     *   the open list, so at most once per cycle.
     */
    fun resolve(
        intents: List<OrderIntent>,
        openOrders: List<CoinbaseOpenOrderSummary>,
        fetchOrder: (String) -> CoinbaseGetOrderResult?,
    ): Outcome {
        val resting =
            intents
                .filter { it.status == OrderIntentStatus.RESTING }
                .maxByOrNull { it.updatedAt }
                ?: return Outcome.None

        // A resting intent with no order id cannot be looked up or cancelled. It should be
        // unreachable — the id is written in the same save that sets RESTING — but if it happens,
        // refusing to enter is the only safe reading: an order may exist that we cannot see.
        val orderId =
            resting.venueOrderId?.takeIf { it.isNotBlank() }
                ?: return Outcome.StillResting(
                    intent = resting,
                    orderId = "",
                    reason = "resting intent has no venue order id",
                )

        if (openOrders.any { it.orderId == orderId }) {
            return Outcome.StillResting(intent = resting, orderId = orderId, reason = "still open on the venue")
        }

        val order = fetchOrder(orderId)
        if (order == null || !order.success) {
            return Outcome.StillResting(
                intent = resting,
                orderId = orderId,
                reason = "venue lookup failed: ${order?.errorMessage ?: "no response"}",
            )
        }
        return classify(resting, orderId, order)
    }

    /**
     * Maps the venue's terminal status onto ours.
     *
     * Filled size is checked before status because a partial fill can be reported as `CANCELLED` or
     * `EXPIRED` — the order ended, but a position exists — and treating that as "nothing happened"
     * would leave real exposure unattributed.
     */
    private fun classify(
        intent: OrderIntent,
        orderId: String,
        order: CoinbaseGetOrderResult,
    ): Outcome {
        val status = order.status?.uppercase().orEmpty()
        val filled = order.filledSize?.toDoubleOrNull() ?: 0.0
        val requested = intent.estimatedQuantityBtc
        // Plain decimals: these strings land in logs and in the persisted status reason, and a
        // quantity rendered as 1.0E-4 is unreadable in exactly the place someone is debugging.
        val filledText = order.filledSize?.plainOrNull() ?: "0"
        val requestedText = BigDecimal.valueOf(requested).stripTrailingZeros().toPlainString()

        return when {
            status == VENUE_OPEN || status == VENUE_PENDING ->
                Outcome.StillResting(intent, orderId, "venue still reports $status")

            filled > 0.0 && status != VENUE_FILLED && filled < requested ->
                resolved(
                    intent,
                    orderId,
                    OrderIntentStatus.PARTIALLY_FILLED,
                    "filled $filledText of $requestedText then $status",
                    order.averageFilledPrice?.toDoubleOrNull(),
                    filled,
                )

            status == VENUE_FILLED || filled >= requested && filled > 0.0 ->
                resolved(
                    intent,
                    orderId,
                    OrderIntentStatus.FILLED,
                    "filled $filledText at ${order.averageFilledPrice}",
                    order.averageFilledPrice?.toDoubleOrNull(),
                    filled,
                )

            status == VENUE_EXPIRED ->
                resolved(intent, orderId, OrderIntentStatus.EXPIRED, "expired unfilled at the venue")

            status == VENUE_CANCELLED ->
                resolved(intent, orderId, OrderIntentStatus.CANCELLED, "cancelled before filling")

            status == VENUE_FAILED || status == VENUE_REJECTED ->
                resolved(
                    intent,
                    orderId,
                    OrderIntentStatus.FAILED,
                    order.rejectReason ?: order.rejectMessage ?: "rejected by the venue",
                )

            // An unrecognised status is not evidence the order finished. Hold the block rather than
            // guess, and let the expiry the venue already holds end it.
            else -> Outcome.StillResting(intent, orderId, "unrecognised venue status '$status'")
        }
    }

    private fun resolved(
        intent: OrderIntent,
        orderId: String,
        status: OrderIntentStatus,
        reason: String,
        fillPrice: Double? = null,
        filledQuantity: Double? = null,
    ) = Outcome.Resolved(
        intent = intent,
        orderId = orderId,
        status = status,
        reason = reason,
        fillPrice = fillPrice?.takeIf { it > 0.0 },
        filledQuantity = filledQuantity?.takeIf { it > 0.0 },
    )

    private fun String.plainOrNull(): String? = toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString()

    private const val VENUE_OPEN = "OPEN"
    private const val VENUE_PENDING = "PENDING"
    private const val VENUE_FILLED = "FILLED"
    private const val VENUE_EXPIRED = "EXPIRED"
    private const val VENUE_CANCELLED = "CANCELLED"
    private const val VENUE_FAILED = "FAILED"
    private const val VENUE_REJECTED = "REJECTED"
}
