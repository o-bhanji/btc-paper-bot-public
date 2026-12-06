package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseAttachedTriggerBracketGtc
import com.banjii.bot.exchange.coinbase.CoinbaseBestQuote
import com.banjii.bot.exchange.coinbase.CoinbaseCreateLimitOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderResult
import com.banjii.bot.exchange.coinbase.CoinbaseGetOrderResult
import com.banjii.bot.exchange.coinbase.CoinbaseOpenOrderSummary
import com.banjii.bot.exchange.coinbase.CoinbaseProductRules
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import com.banjii.bot.persistence.OrderIntentRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The coordinator is where passive entry meets the live path, so the first thing worth proving is
 * that it does nothing at all while the flag is off — which is how every deployed Lambda is
 * configured, and will remain so until someone sets `FPE_WAIT` on one asset deliberately.
 *
 * After that, the tests are about the two ways this can go wrong in production: entering twice
 * because a resting order was forgotten, and escalating a post-only rejection into the market order
 * it was protecting against.
 */
class PassiveEntryCoordinatorTest {
    @Test
    fun `disabled coordinator never blocks and never submits`() {
        val venue = RecordingVenue()
        val coordinator = coordinator(venue, waitMinutes = 0)

        assertThat(coordinator.enabled).isFalse()
        assertThat(coordinator.blocksNewEntry(SYMBOL)).isFalse()
        assertThat(coordinator.submitRestingEntry(intent(), "c1", OrderSide.BUY, "0.0003", "1.00", null)).isNull()
        assertThat(venue.openOrderCalls).isZero()
        assertThat(venue.submitted).isEmpty()
    }

    @Test
    fun `an entry is rested at the bid with its bracket attached`() {
        val venue = RecordingVenue()
        val repository = InMemoryIntents()
        val bracket = CoinbaseAttachedTriggerBracketGtc(stopTriggerPrice = "54319.7")

        val result =
            coordinator(venue, repository = repository)
                .submitRestingEntry(intent(), "c1", OrderSide.BUY, "0.00030000", "1.00", bracket)

        assertThat(result?.success).isTrue()
        val submitted = venue.submitted.single()
        assertThat(submitted.limitPrice).isEqualTo("57500.1")
        assertThat(submitted.postOnly).isTrue()
        assertThat(submitted.attachedTriggerBracketGtc).isEqualTo(bracket)
        assertThat(submitted.endTime).isEqualTo(NOW.plusSeconds(1800))
    }

    @Test
    fun `a rested entry is persisted with its order id and expiry`() {
        val repository = InMemoryIntents()

        coordinator(RecordingVenue(), repository = repository)
            .submitRestingEntry(intent(), "c1", OrderSide.BUY, "0.00030000", "1.00", null)

        val saved = repository.saved.single()
        assertThat(saved.status).isEqualTo(OrderIntentStatus.RESTING)
        assertThat(saved.venueOrderId).isEqualTo(ORDER_ID)
        assertThat(saved.restingExpiresAt).isEqualTo(NOW.plusSeconds(1800).toString())
    }

    /** Falling back to a market order is production behaviour, so a refusal must never be fatal. */
    @Test
    fun `an unquotable product falls back to the market path`() {
        val venue = RecordingVenue(quote = null)

        val result =
            coordinator(venue).submitRestingEntry(intent(), "c1", OrderSide.BUY, "0.0003", "1.00", null)

        assertThat(result).isNull()
        assertThat(venue.submitted).isEmpty()
    }

    @Test
    fun `a quote lookup that throws falls back rather than propagating`() {
        val venue = RecordingVenue(quoteFails = true)

        val result =
            coordinator(venue).submitRestingEntry(intent(), "c1", OrderSide.BUY, "0.0003", "1.00", null)

        assertThat(result).isNull()
    }

    /**
     * The rejection means the market moved and the order would have crossed. Escalating to a market
     * order would pay the taker fee the rejection just prevented, so the cycle is skipped instead.
     */
    @Test
    fun `a post-only rejection is reported, not escalated to a market order`() {
        val venue = RecordingVenue(submitResult = rejected("PREVIEW_POST_ONLY_WOULD_CROSS"))
        val repository = InMemoryIntents()

        val result =
            coordinator(venue, repository = repository)
                .submitRestingEntry(intent(), "c1", OrderSide.BUY, "0.0003", "1.00", null)

        assertThat(result).isNotNull()
        assertThat(result?.success).isFalse()
        assertThat(repository.saved).noneMatch { it.status == OrderIntentStatus.RESTING }
    }

    @Test
    fun `an open limit order blocks a new entry even with no persisted intent`() {
        val venue = RecordingVenue(openOrders = listOf(openOrder("limit_limit_gtd")))

        assertThat(coordinator(venue, repository = InMemoryIntents()).blocksNewEntry(SYMBOL)).isTrue()
    }

    /** A resting stop is not a resting entry; blocking on one would freeze the bot permanently. */
    @Test
    fun `an open protective stop does not block a new entry`() {
        val venue = RecordingVenue(openOrders = listOf(openOrder("stop_limit_stop_limit_gtc")))

        assertThat(coordinator(venue, repository = InMemoryIntents()).blocksNewEntry(SYMBOL)).isFalse()
    }

    @Test
    fun `an unreadable open-order list blocks rather than assuming nothing is pending`() {
        val venue = RecordingVenue(openOrdersFail = true)

        assertThat(coordinator(venue, repository = InMemoryIntents()).blocksNewEntry(SYMBOL)).isTrue()
    }

    @Test
    fun `a resolved expiry is written back and stops blocking`() {
        val repository = InMemoryIntents(intent(status = OrderIntentStatus.RESTING))
        val venue = RecordingVenue(order = order(status = "EXPIRED", filledSize = "0"))

        val blocks = coordinator(venue, repository = repository).blocksNewEntry(SYMBOL)

        assertThat(blocks).isFalse()
        assertThat(repository.saved.single().status).isEqualTo(OrderIntentStatus.EXPIRED)
    }

    @Test
    fun `a resolved fill is written back`() {
        val repository = InMemoryIntents(intent(status = OrderIntentStatus.RESTING))
        val venue = RecordingVenue(order = order(status = "FILLED", filledSize = "0.0003"))

        coordinator(venue, repository = repository).blocksNewEntry(SYMBOL)

        assertThat(repository.saved.single().status).isEqualTo(OrderIntentStatus.FILLED)
    }

    /**
     * The experiment's headline number. A passive entry never passes through the market path's
     * capture call, and the deferred-capture retry historically looked only at `SUBMITTED` intents —
     * so without this hook a resting fill produced no cost row, and the maker rate the whole change
     * exists to demonstrate would have been unmeasurable.
     */
    @Test
    fun `a fill captures its real execution cost`() {
        val repository = InMemoryIntents(intent(status = OrderIntentStatus.RESTING))
        val venue = RecordingVenue(order = order(status = "FILLED", filledSize = "0.0003"))
        val captured = mutableListOf<Pair<OrderIntent, String>>()

        coordinator(venue, repository = repository, captureRealCost = { i, id -> captured += i to id })
            .blocksNewEntry(SYMBOL)

        assertThat(captured).hasSize(1)
        assertThat(captured.single().second).isEqualTo(ORDER_ID)
        assertThat(captured.single().first.status).isEqualTo(OrderIntentStatus.FILLED)
    }

    @Test
    fun `a partial fill also captures its cost, because a real position exists`() {
        val repository = InMemoryIntents(intent(status = OrderIntentStatus.RESTING))
        val venue = RecordingVenue(order = order(status = "EXPIRED", filledSize = "0.0001"))
        val captured = mutableListOf<Pair<OrderIntent, String>>()

        coordinator(venue, repository = repository, captureRealCost = { i, id -> captured += i to id })
            .blocksNewEntry(SYMBOL)

        assertThat(captured).hasSize(1)
    }

    @Test
    fun `an expiry captures nothing, because nothing was traded`() {
        val repository = InMemoryIntents(intent(status = OrderIntentStatus.RESTING))
        val venue = RecordingVenue(order = order(status = "EXPIRED", filledSize = "0"))
        val captured = mutableListOf<Pair<OrderIntent, String>>()

        coordinator(venue, repository = repository, captureRealCost = { i, id -> captured += i to id })
            .blocksNewEntry(SYMBOL)

        assertThat(captured).isEmpty()
    }

    /** The deferred-capture retry finds orders by parsing this field, so the id must survive. */
    @Test
    fun `the resolved intent keeps its order id in the status reason`() {
        val repository = InMemoryIntents(intent(status = OrderIntentStatus.RESTING))
        val venue = RecordingVenue(order = order(status = "FILLED", filledSize = "0.0003"))

        coordinator(venue, repository = repository).blocksNewEntry(SYMBOL)

        assertThat(repository.saved.single().statusReason).contains("orderId=$ORDER_ID")
        assertThat(repository.saved.single().venueOrderId).isEqualTo(ORDER_ID)
    }

    /** Capture must not be lost when the write-back fails; the cost row is the evidence. */
    @Test
    fun `a failed write-back does not prevent the cost capture`() {
        val venue = RecordingVenue(order = order(status = "FILLED", filledSize = "0.0003"))
        val captured = mutableListOf<Pair<OrderIntent, String>>()

        coordinator(
            venue,
            repository = FailingSaveIntents(intent(status = OrderIntentStatus.RESTING)),
            captureRealCost = { i, id -> captured += i to id },
        ).blocksNewEntry(SYMBOL)

        assertThat(captured).hasSize(1)
    }

    @Test
    fun `a repository that throws blocks rather than entering blind`() {
        val venue = RecordingVenue()

        assertThat(coordinator(venue, repository = ThrowingIntents()).blocksNewEntry(SYMBOL)).isTrue()
    }

    /**
     * The stop is carried rather than recomputed, so the handoff can hand the guardian the number
     * the venue is actually holding. Recomputing it at fill time — minutes later, at a different
     * price — would produce a stop that exists nowhere.
     */
    @Test
    fun `a rested entry records the stop submitted with it`() {
        val repository = InMemoryIntents()

        coordinator(RecordingVenue(), repository = repository)
            .submitRestingEntry(
                intent(),
                "c1",
                OrderSide.BUY,
                "0.00030000",
                "1.00",
                CoinbaseAttachedTriggerBracketGtc(stopTriggerPrice = "54319.7"),
            )

        assertThat(repository.saved.single().attachedStopPrice).isEqualTo(54319.7)
    }

    @Test
    fun `a rested entry with no bracket records no stop`() {
        val repository = InMemoryIntents()

        coordinator(RecordingVenue(), repository = repository)
            .submitRestingEntry(intent(), "c1", OrderSide.BUY, "0.00030000", "1.00", null)

        assertThat(repository.saved.single().attachedStopPrice).isNull()
    }

    /** Account-specific historical notes omitted from the public source. */
    @Test
    fun `a fill hands the position to the guardian with the venue's price and the submitted stop`() {
        val repository = InMemoryIntents(intent(status = OrderIntentStatus.RESTING, attachedStopPrice = 54319.7))
        val venue = RecordingVenue(order = order(status = "FILLED", filledSize = "0.0003"))
        val handoffs = mutableListOf<PassiveEntryCoordinator.GuardianHandoff>()

        coordinator(venue, repository = repository, recordGuardianHandoff = { handoffs += it }).blocksNewEntry(SYMBOL)

        val handoff = handoffs.single()
        assertThat(handoff.orderId).isEqualTo(ORDER_ID)
        assertThat(handoff.entryPrice).isEqualTo(57500.1)
        assertThat(handoff.quantity).isEqualTo(0.0003)
        assertThat(handoff.stopPrice).isEqualTo(54319.7)
    }

    @Test
    fun `a partial fill is handed off too, because a real position exists`() {
        val repository = InMemoryIntents(intent(status = OrderIntentStatus.RESTING, attachedStopPrice = 54319.7))
        val venue = RecordingVenue(order = order(status = "EXPIRED", filledSize = "0.0001"))
        val handoffs = mutableListOf<PassiveEntryCoordinator.GuardianHandoff>()

        coordinator(venue, repository = repository, recordGuardianHandoff = { handoffs += it }).blocksNewEntry(SYMBOL)

        assertThat(handoffs.single().quantity).isEqualTo(0.0001)
    }

    @Test
    fun `an expiry hands off nothing, because no position exists`() {
        val repository = InMemoryIntents(intent(status = OrderIntentStatus.RESTING, attachedStopPrice = 54319.7))
        val venue = RecordingVenue(order = order(status = "EXPIRED", filledSize = "0"))
        val handoffs = mutableListOf<PassiveEntryCoordinator.GuardianHandoff>()

        coordinator(venue, repository = repository, recordGuardianHandoff = { handoffs += it }).blocksNewEntry(SYMBOL)

        assertThat(handoffs).isEmpty()
    }

    /**
     * A guessed stop is worse than none. The guardian moves a real stop relative to the entry, so a
     * plausible wrong number relocates live protection, while refusing leaves the venue's own
     * bracket in charge — which is what protected every passive fill before this existed.
     */
    @Test
    fun `a fill with no recorded stop is refused rather than handed off incomplete`() {
        val repository = InMemoryIntents(intent(status = OrderIntentStatus.RESTING, attachedStopPrice = null))
        val venue = RecordingVenue(order = order(status = "FILLED", filledSize = "0.0003"))
        val handoffs = mutableListOf<PassiveEntryCoordinator.GuardianHandoff>()

        coordinator(venue, repository = repository, recordGuardianHandoff = { handoffs += it }).blocksNewEntry(SYMBOL)

        assertThat(handoffs).isEmpty()
    }

    @Test
    fun `a fill with no venue price is refused rather than falling back to the estimate`() {
        val repository = InMemoryIntents(intent(status = OrderIntentStatus.RESTING, attachedStopPrice = 54319.7))
        val venue = RecordingVenue(order = order(status = "FILLED", filledSize = "0.0003", averageFilledPrice = null))
        val handoffs = mutableListOf<PassiveEntryCoordinator.GuardianHandoff>()

        coordinator(venue, repository = repository, recordGuardianHandoff = { handoffs += it }).blocksNewEntry(SYMBOL)

        assertThat(handoffs).isEmpty()
    }

    /** Measurement and protection must never be able to stop the bot trading. */
    @Test
    fun `a throwing handoff does not prevent the write-back or the cost capture`() {
        val repository = InMemoryIntents(intent(status = OrderIntentStatus.RESTING, attachedStopPrice = 54319.7))
        val venue = RecordingVenue(order = order(status = "FILLED", filledSize = "0.0003"))
        val captured = mutableListOf<Pair<OrderIntent, String>>()

        val blocks =
            coordinator(
                venue,
                repository = repository,
                captureRealCost = { i, id -> captured += i to id },
                recordGuardianHandoff = { error("dynamo unavailable") },
            ).blocksNewEntry(SYMBOL)

        assertThat(blocks).isFalse()
        assertThat(captured).hasSize(1)
        assertThat(repository.saved.single().status).isEqualTo(OrderIntentStatus.FILLED)
    }

    private fun coordinator(
        venue: RecordingVenue,
        repository: OrderIntentRepository? = InMemoryIntents(),
        waitMinutes: Long = 30,
        captureRealCost: (OrderIntent, String) -> Unit = { _, _ -> },
        recordGuardianHandoff: (PassiveEntryCoordinator.GuardianHandoff) -> Unit = { },
    ) = PassiveEntryCoordinator(
        PassiveEntryCoordinator.Dependencies(
            productId = PRODUCT,
            waitMinutes = waitMinutes,
            orderIntentRepository = repository,
            bestQuoteProvider = { venue.quote() },
            productRulesProvider = { RULES },
            openOrdersProvider = { venue.openOrders() },
            orderLookup = { venue.order },
            limitOrderSubmitter = { venue.submit(it) },
            captureRealCost = captureRealCost,
            recordGuardianHandoff = recordGuardianHandoff,
            clock = { NOW },
        ),
    )

    private class RecordingVenue(
        private val quote: CoinbaseBestQuote? =
            CoinbaseBestQuote(PRODUCT, bidPrice = 57500.1, bidSize = 1.0, askPrice = 57501.9, askSize = 1.0, at = null),
        private val quoteFails: Boolean = false,
        private val openOrders: List<CoinbaseOpenOrderSummary> = emptyList(),
        private val openOrdersFail: Boolean = false,
        private val submitResult: CoinbaseCreateOrderResult =
            CoinbaseCreateOrderResult(success = true, orderId = ORDER_ID, errorMessage = null),
        val order: CoinbaseGetOrderResult? = null,
    ) {
        val submitted = mutableListOf<CoinbaseCreateLimitOrderRequest>()
        var openOrderCalls = 0
            private set

        fun quote(): CoinbaseBestQuote? = if (quoteFails) error("venue unreachable") else quote

        fun openOrders(): List<CoinbaseOpenOrderSummary> {
            openOrderCalls++
            if (openOrdersFail) error("venue unreachable")
            return openOrders
        }

        fun submit(request: CoinbaseCreateLimitOrderRequest): CoinbaseCreateOrderResult {
            submitted += request
            return submitResult
        }
    }

    private open class InMemoryIntents(vararg existing: OrderIntent) : OrderIntentRepository {
        private val existing = existing.toList()
        val saved = mutableListOf<OrderIntent>()

        override fun save(intent: OrderIntent) {
            saved += intent
        }

        override fun findByIntentId(intentId: String): OrderIntent? = existing.firstOrNull { it.intentId == intentId }

        override fun findAll(symbol: String): List<OrderIntent> = existing
    }

    private class ThrowingIntents : InMemoryIntents() {
        override fun findAll(symbol: String): List<OrderIntent> = error("dynamo unavailable")
    }

    private class FailingSaveIntents(vararg existing: OrderIntent) : InMemoryIntents(*existing) {
        override fun save(intent: OrderIntent) = error("dynamo unavailable")
    }

    private fun intent(
        status: OrderIntentStatus = OrderIntentStatus.CREATED,
        attachedStopPrice: Double? = null,
    ) = OrderIntent(
        intentId = "$SYMBOL#2026-08-10T09:00:00Z#BUY",
        sourceDecisionTimestamp = "2026-08-10T09:00:00Z",
        symbol = SYMBOL,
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
        statusReason = "test",
        createdAt = "2026-08-10T09:00:00Z",
        updatedAt = "2026-08-10T09:00:00Z",
        venueOrderId = ORDER_ID.takeIf { status == OrderIntentStatus.RESTING },
        attachedStopPrice = attachedStopPrice,
    )

    private fun openOrder(configurationType: String) =
        CoinbaseOpenOrderSummary(
            orderId = ORDER_ID,
            productId = PRODUCT,
            side = "BUY",
            orderType = "LIMIT",
            status = "OPEN",
            orderConfigurationType = configurationType,
        )

    private fun order(
        status: String,
        filledSize: String,
        averageFilledPrice: String? = "57500.1",
    ) = CoinbaseGetOrderResult(
        success = true,
        orderId = ORDER_ID,
        status = status,
        rejectReason = null,
        rejectMessage = null,
        filledSize = filledSize,
        averageFilledPrice = averageFilledPrice,
        totalFees = "0.005",
        feeCurrency = "EUR",
        errorMessage = null,
    )

    private fun rejected(reason: String) = CoinbaseCreateOrderResult(success = false, orderId = null, errorMessage = reason)

    private companion object {
        const val SYMBOL = "BTCEUR"
        const val PRODUCT = "BTC-PERP-INTX"
        const val ORDER_ID = "00000000-0000-4000-8000-000000000003"
        val NOW: Instant = Instant.parse("2026-08-10T09:00:00Z")
        val RULES =
            CoinbaseProductRules(
                productId = PRODUCT,
                baseCurrencyId = "BTC",
                quoteCurrencyId = "EUR",
                baseIncrement = "0.0001",
                quoteIncrement = "0.1",
                quoteMinSize = "10",
                quoteMaxSize = null,
                baseMinSize = "0.0001",
                baseMaxSize = null,
                status = "online",
            )
    }
}
