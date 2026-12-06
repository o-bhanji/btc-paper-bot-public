package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseGetOrderResult
import com.banjii.bot.exchange.coinbase.CoinbaseOpenOrderSummary
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The asymmetry drives every case here.
 *
 * A thirty-minute rest spans six five-minute invocations. If the resolver wrongly reports that
 * nothing is pending, the bot submits a fresh entry on each of them and ends up six times the
 * intended size, each with its own bracket. If it wrongly reports something *is* pending, the bot
 * skips one trade — and at this system's measured entry edge, a skipped trade costs approximately
 * nothing.
 *
 * So the tests are weighted toward proving that every uncertain path blocks.
 */
class PendingEntryResolverTest {
    @Test
    fun `nothing resting means the bot is free to act`() {
        val outcome = resolve(intents = listOf(intent(status = OrderIntentStatus.SUBMITTED)))

        assertThat(outcome).isEqualTo(PendingEntryResolver.Outcome.None)
    }

    @Test
    fun `an order still on the venue blocks a new entry`() {
        val outcome =
            resolve(
                intents = listOf(intent()),
                openOrders = listOf(openOrder(ORDER_ID)),
            )

        assertThat(outcome).isInstanceOf(PendingEntryResolver.Outcome.StillResting::class.java)
        assertThat((outcome as PendingEntryResolver.Outcome.StillResting).reason).contains("still open")
    }

    @Test
    fun `a fill resolves to FILLED`() {
        val outcome = resolve(order = order(status = "FILLED", filledSize = "0.0003"))

        val resolved = outcome as PendingEntryResolver.Outcome.Resolved
        assertThat(resolved.status).isEqualTo(OrderIntentStatus.FILLED)
    }

    /**
     * The guardian trails a stop relative to the entry, and the estimate on the intent is the price
     * the bot *expected* to pay before resting — never what it paid. Only the venue's figure is
     * usable, so the resolver has to carry it out rather than drop it.
     */
    @Test
    fun `a fill carries the venue's price and quantity`() {
        val outcome = resolve(order = order(status = "FILLED", filledSize = "0.0003"))

        val resolved = outcome as PendingEntryResolver.Outcome.Resolved
        assertThat(resolved.fillPrice).isEqualTo(57500.1)
        assertThat(resolved.filledQuantity).isEqualTo(0.0003)
    }

    @Test
    fun `a partial fill carries what actually traded`() {
        val outcome = resolve(order = order(status = "EXPIRED", filledSize = "0.0001"))

        val resolved = outcome as PendingEntryResolver.Outcome.Resolved
        assertThat(resolved.status).isEqualTo(OrderIntentStatus.PARTIALLY_FILLED)
        assertThat(resolved.filledQuantity).isEqualTo(0.0001)
    }

    @Test
    fun `an outcome that traded nothing carries no fill`() {
        val outcome = resolve(order = order(status = "EXPIRED", filledSize = "0"))

        val resolved = outcome as PendingEntryResolver.Outcome.Resolved
        assertThat(resolved.fillPrice).isNull()
        assertThat(resolved.filledQuantity).isNull()
    }

    /** Expiry is the ordinary outcome of passive entry and must stay distinct from a cancellation. */
    @Test
    fun `an expiry resolves to EXPIRED, not CANCELLED`() {
        val outcome = resolve(order = order(status = "EXPIRED", filledSize = "0"))

        val resolved = outcome as PendingEntryResolver.Outcome.Resolved
        assertThat(resolved.status).isEqualTo(OrderIntentStatus.EXPIRED)
        assertThat(resolved.reason).contains("expired unfilled")
    }

    @Test
    fun `a cancellation resolves to CANCELLED`() {
        val outcome = resolve(order = order(status = "CANCELLED", filledSize = "0"))

        assertThat((outcome as PendingEntryResolver.Outcome.Resolved).status).isEqualTo(OrderIntentStatus.CANCELLED)
    }

    @Test
    fun `a rejection resolves to FAILED and keeps the venue's reason`() {
        val outcome =
            resolve(
                order = order(status = "REJECTED", filledSize = "0").copy(rejectReason = "POST_ONLY_WOULD_CROSS"),
            )

        val resolved = outcome as PendingEntryResolver.Outcome.Resolved
        assertThat(resolved.status).isEqualTo(OrderIntentStatus.FAILED)
        assertThat(resolved.reason).isEqualTo("POST_ONLY_WOULD_CROSS")
    }

    /**
     * A partial fill leaves a real position behind. Reading the terminal status alone would call this
     * "expired, nothing happened" and leave live exposure unattributed.
     */
    @Test
    fun `a partial fill that then expired is recorded as partially filled`() {
        val outcome = resolve(order = order(status = "EXPIRED", filledSize = "0.0001"))

        val resolved = outcome as PendingEntryResolver.Outcome.Resolved
        assertThat(resolved.status).isEqualTo(OrderIntentStatus.PARTIALLY_FILLED)
        assertThat(resolved.reason).contains("0.0001")
    }

    @Test
    fun `a full fill reported under a cancellation status still counts as filled`() {
        val outcome = resolve(order = order(status = "CANCELLED", filledSize = "0.0003"))

        assertThat((outcome as PendingEntryResolver.Outcome.Resolved).status).isEqualTo(OrderIntentStatus.FILLED)
    }

    @Test
    fun `a venue lookup failure blocks rather than assuming the order is gone`() {
        val outcome = resolve(order = order(status = "FILLED", filledSize = "0.0003").copy(success = false))

        assertThat(outcome).isInstanceOf(PendingEntryResolver.Outcome.StillResting::class.java)
        assertThat((outcome as PendingEntryResolver.Outcome.StillResting).reason).contains("lookup failed")
    }

    @Test
    fun `no response at all blocks`() {
        val outcome = resolve(order = null)

        assertThat(outcome).isInstanceOf(PendingEntryResolver.Outcome.StillResting::class.java)
    }

    /** A status we do not recognise is not evidence the order finished. The venue's expiry ends it. */
    @Test
    fun `an unrecognised status blocks`() {
        val outcome = resolve(order = order(status = "SOMETHING_NEW", filledSize = "0"))

        assertThat(outcome).isInstanceOf(PendingEntryResolver.Outcome.StillResting::class.java)
        assertThat((outcome as PendingEntryResolver.Outcome.StillResting).reason).contains("SOMETHING_NEW")
    }

    @Test
    fun `an order the venue still calls OPEN blocks even when absent from the open list`() {
        val outcome = resolve(order = order(status = "OPEN", filledSize = "0"))

        assertThat(outcome).isInstanceOf(PendingEntryResolver.Outcome.StillResting::class.java)
    }

    /** Should be unreachable — the id is written in the same save that sets RESTING. */
    @Test
    fun `a resting intent with no order id blocks`() {
        val outcome = resolve(intents = listOf(intent(venueOrderId = null)))

        assertThat(outcome).isInstanceOf(PendingEntryResolver.Outcome.StillResting::class.java)
        assertThat((outcome as PendingEntryResolver.Outcome.StillResting).reason).contains("no venue order id")
    }

    @Test
    fun `the most recently updated resting intent wins`() {
        val older = intent(venueOrderId = "old-id", updatedAt = "2026-08-10T09:00:00Z")
        val newer = intent(venueOrderId = "new-id", updatedAt = "2026-08-10T09:20:00Z")

        val outcome =
            resolve(
                intents = listOf(older, newer),
                openOrders = listOf(openOrder("new-id")),
            )

        assertThat((outcome as PendingEntryResolver.Outcome.StillResting).orderId).isEqualTo("new-id")
    }

    @Test
    fun `the venue is queried only once, and only after the order leaves the open list`() {
        var calls = 0

        PendingEntryResolver.resolve(
            intents = listOf(intent()),
            openOrders = listOf(openOrder(ORDER_ID)),
        ) {
            calls++
            null
        }

        assertThat(calls).isZero()
    }

    private fun resolve(
        intents: List<OrderIntent> = listOf(intent()),
        openOrders: List<CoinbaseOpenOrderSummary> = emptyList(),
        order: CoinbaseGetOrderResult? = null,
    ) = PendingEntryResolver.resolve(intents, openOrders) { order }

    private fun intent(
        status: OrderIntentStatus = OrderIntentStatus.RESTING,
        venueOrderId: String? = ORDER_ID,
        updatedAt: String = "2026-08-10T09:00:00Z",
    ) = OrderIntent(
        intentId = "BTCEUR#$updatedAt#BUY",
        sourceDecisionTimestamp = updatedAt,
        symbol = "BTCEUR",
        strategyVersion = "FUTURES_LIVE",
        experimentName = null,
        executionMode = ExecutionMode.FUTURES_LIVE,
        side = OrderSide.BUY,
        estimatedPrice = 57500.0,
        requestedTradeAllocationPercent = 20.0,
        estimatedNotionalEur = 17.25,
        estimatedQuantityBtc = 0.0003,
        riskApproved = true,
        strategyReason = "test",
        riskReason = "test",
        status = status,
        statusReason = "resting",
        createdAt = updatedAt,
        updatedAt = updatedAt,
        venueOrderId = venueOrderId,
        restingExpiresAt = "2026-08-10T09:30:00Z",
    )

    private fun openOrder(orderId: String) =
        CoinbaseOpenOrderSummary(
            orderId = orderId,
            productId = "BTC-PERP-INTX",
            side = "BUY",
            orderType = "LIMIT",
            status = "OPEN",
        )

    private fun order(
        status: String,
        filledSize: String,
    ) = CoinbaseGetOrderResult(
        success = true,
        orderId = ORDER_ID,
        status = status,
        rejectReason = null,
        rejectMessage = null,
        filledSize = filledSize,
        averageFilledPrice = "57500.1",
        totalFees = "0.005",
        feeCurrency = "EUR",
        errorMessage = null,
    )

    private companion object {
        const val ORDER_ID = "00000000-0000-4000-8000-000000000003"
    }
}
