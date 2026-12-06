package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseAttachedTriggerBracketGtc
import com.banjii.bot.exchange.coinbase.CoinbaseBestQuote
import com.banjii.bot.exchange.coinbase.CoinbaseProductRules
import com.banjii.bot.model.OrderSide
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The planner's job is small and its failure modes are asymmetric.
 *
 * Refusing to rest costs nothing — the caller submits the market order that is already production
 * behaviour. Resting at a wrong price costs either a rejection, or worse, a fill on the wrong side of
 * the spread paying the taker fee this whole change exists to avoid. So every test here is either
 * "it refused when it should have" or "the price cannot have crossed".
 */
class PassiveEntryOrderPlannerTest {
    @Test
    fun `a buy rests on the bid and expires after the configured wait`() {
        val decision = plan(side = OrderSide.BUY)

        val plan = requireNotNull(decision.plan)
        assertThat(decision.refusal).isNull()
        assertThat(plan.request.limitPrice).isEqualTo("57500.1")
        assertThat(plan.request.side).isEqualTo("BUY")
        assertThat(plan.request.postOnly).isTrue()
        assertThat(plan.expiresAt).isEqualTo(NOW.plusSeconds(1800))
        assertThat(plan.request.endTime).isEqualTo(plan.expiresAt)
    }

    @Test
    fun `a sell rests on the ask`() {
        val plan = requireNotNull(plan(side = OrderSide.SELL).plan)

        assertThat(plan.request.limitPrice).isEqualTo("57501.9")
        assertThat(plan.request.side).isEqualTo("SELL")
    }

    /**
     * The rounding direction is the whole safety property. On a coarse `quote_increment`, rounding a
     * buy up can lift the price through the ask, and `post_only` answers that with a rejection.
     * Rounding outward only ever costs queue position.
     */
    @Test
    fun `a buy rounds down onto the increment and a sell rounds up`() {
        val coarse = rules(quoteIncrement = "10")
        val quote = quote(bid = 57505.0, ask = 57515.0)

        val buy = requireNotNull(plan(side = OrderSide.BUY, quote = quote, rules = coarse).plan)
        val sell = requireNotNull(plan(side = OrderSide.SELL, quote = quote, rules = coarse).plan)

        assertThat(buy.request.limitPrice).isEqualTo("57500")
        assertThat(sell.request.limitPrice).isEqualTo("57520")
        assertThat(buy.request.limitPrice.toBigDecimal().toDouble()).isLessThanOrEqualTo(quote.bidPrice)
        assertThat(sell.request.limitPrice.toBigDecimal().toDouble()).isGreaterThanOrEqualTo(quote.askPrice)
    }

    @Test
    fun `the protective bracket is carried onto the resting order`() {
        val bracket = CoinbaseAttachedTriggerBracketGtc(stopTriggerPrice = "54319.7")

        val plan = requireNotNull(plan(bracket = bracket).plan)

        assertThat(plan.request.attachedTriggerBracketGtc).isEqualTo(bracket)
    }

    @Test
    fun `a zero wait refuses, which is how every Lambda runs today`() {
        val decision = plan(waitMinutes = 0)

        assertThat(decision.plan).isNull()
        assertThat(decision.refusal).isEqualTo(PassiveEntryOrderPlanner.Refusal.DISABLED)
    }

    @Test
    fun `no quote refuses rather than pricing from anything else`() {
        val decision = plan(quote = null)

        assertThat(decision.plan).isNull()
        assertThat(decision.refusal).isEqualTo(PassiveEntryOrderPlanner.Refusal.NO_QUOTE)
    }

    /** Both passive prices are through the other side, so post_only would reject either one. */
    @Test
    fun `a crossed book refuses`() {
        val decision = plan(quote = quote(bid = 57502.0, ask = 57500.0))

        assertThat(decision.plan).isNull()
        assertThat(decision.refusal).isEqualTo(PassiveEntryOrderPlanner.Refusal.CROSSED_BOOK)
    }

    /** Historical account-specific details omitted from the public source. */
    @Test
    fun `an order below the venue minimum notional refuses`() {
        val decision = plan(baseSize = "0.0001", rules = rules(quoteMinSize = "10"))

        assertThat(decision.plan).isNull()
        assertThat(decision.refusal).isEqualTo(PassiveEntryOrderPlanner.Refusal.BELOW_MIN_NOTIONAL)
    }

    @Test
    fun `an order at the venue minimum notional is allowed`() {
        val decision = plan(baseSize = "0.0003", rules = rules(quoteMinSize = "10"))

        assertThat(decision.plan).isNotNull()
    }

    @Test
    fun `an unusable size refuses`() {
        listOf("0", "-0.001", "not-a-number", "").forEach { size ->
            assertThat(plan(baseSize = size).refusal)
                .describedAs(size)
                .isEqualTo(PassiveEntryOrderPlanner.Refusal.INVALID_SIZE)
        }
    }

    @Suppress("LongParameterList")
    private fun plan(
        side: OrderSide = OrderSide.BUY,
        quote: CoinbaseBestQuote? = quote(bid = 57500.1, ask = 57501.9),
        rules: CoinbaseProductRules? = rules(),
        baseSize: String = "0.00030000",
        waitMinutes: Long = 30,
        bracket: CoinbaseAttachedTriggerBracketGtc? = null,
    ) = PassiveEntryOrderPlanner.plan(
        clientOrderId = "c1",
        productId = "BTC-PERP-INTX",
        side = side,
        baseSize = baseSize,
        leverage = "1.00",
        quote = quote,
        productRules = rules,
        waitMinutes = waitMinutes,
        attachedTriggerBracketGtc = bracket,
        now = NOW,
    )

    private fun quote(
        bid: Double,
        ask: Double,
    ) = CoinbaseBestQuote(
        productId = "BTC-PERP-INTX",
        bidPrice = bid,
        bidSize = 1.0,
        askPrice = ask,
        askSize = 1.0,
        at = null,
    )

    private fun rules(
        quoteIncrement: String = "0.1",
        quoteMinSize: String? = null,
    ) = CoinbaseProductRules(
        productId = "BTC-PERP-INTX",
        baseCurrencyId = "BTC",
        quoteCurrencyId = "EUR",
        baseIncrement = "0.0001",
        quoteIncrement = quoteIncrement,
        quoteMinSize = quoteMinSize,
        quoteMaxSize = null,
        baseMinSize = "0.0001",
        baseMaxSize = null,
        status = "online",
    )

    private companion object {
        val NOW: Instant = Instant.parse("2026-08-10T09:00:00Z")
    }
}
