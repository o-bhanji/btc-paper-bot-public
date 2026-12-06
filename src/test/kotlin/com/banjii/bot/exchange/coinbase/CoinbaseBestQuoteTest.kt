package com.banjii.bot.exchange.coinbase

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Covers `fetchBestQuote` and the quote it returns.
 *
 * The value under test is narrow but load-bearing: a passive entry priced from the wrong number is
 * either rejected by `post_only` or silently crosses the spread and pays the taker fee the whole
 * change exists to avoid. So these assert the reference is the touch, that a malformed book fails
 * loudly rather than defaulting to zero, and that a crossed book is surfaced rather than hidden.
 */
class CoinbaseBestQuoteTest {
    @Test
    fun `fetchBestQuote reads top of book for the requested product`() {
        val http = FakeHttpClient(status = 200, body = bookResponse(bid = "57500.1", ask = "57501.9"))

        val quote = client(http).fetchBestQuote(PERP)

        assertThat(quote.productId).isEqualTo(PERP)
        assertThat(quote.bidPrice).isEqualTo(57500.1)
        assertThat(quote.askPrice).isEqualTo(57501.9)
        assertThat(quote.bidSize).isEqualTo(0.42)
        assertThat(quote.askSize).isEqualTo(1.5)
        assertThat(quote.at).isEqualTo("2026-08-10T09:00:00Z")
    }

    @Test
    fun `fetchBestQuote requests only the product asked for`() {
        val http = FakeHttpClient(status = 200, body = bookResponse(bid = "1", ask = "2"))

        client(http).fetchBestQuote(PERP)

        assertThat(http.lastUri()).isEqualTo("${CoinbaseApi.BASE_URL}${CoinbaseApi.BEST_BID_ASK_PATH}?product_ids=$PERP")
    }

    /** A multi-product response must never be read positionally — the wrong book prices the order. */
    @Test
    fun `fetchBestQuote selects the matching book when the venue returns several`() {
        val body =
            """
            {"pricebooks":[
              {"product_id":"ETH-PERP-INTX","bids":[{"price":"2500","size":"1"}],
               "asks":[{"price":"2501","size":"1"}],"time":"2026-08-10T09:00:00Z"},
              {"product_id":"$PERP","bids":[{"price":"57500","size":"1"}],
               "asks":[{"price":"57501","size":"1"}],"time":"2026-08-10T09:00:00Z"}
            ]}
            """.trimIndent()

        val quote = client(FakeHttpClient(status = 200, body = body)).fetchBestQuote(PERP)

        assertThat(quote.bidPrice).isEqualTo(57500.0)
    }

    @Test
    fun `fetchBestQuote fails when the product is absent from the response`() {
        val body = """{"pricebooks":[{"product_id":"ETH-PERP-INTX","bids":[],"asks":[]}]}"""

        assertThatThrownBy { client(FakeHttpClient(status = 200, body = body)).fetchBestQuote(PERP) }
            .hasMessageContaining("Missing best bid/ask book")
    }

    @Test
    fun `fetchBestQuote fails on an empty side rather than inventing a price`() {
        val body = """{"pricebooks":[{"product_id":"$PERP","bids":[],"asks":[{"price":"1","size":"1"}]}]}"""

        assertThatThrownBy { client(FakeHttpClient(status = 200, body = body)).fetchBestQuote(PERP) }
            .hasMessageContaining("Empty bid side")
    }

    @Test
    fun `fetchBestQuote rejects a non-positive price`() {
        val http = FakeHttpClient(status = 200, body = bookResponse(bid = "0", ask = "57501"))

        assertThatThrownBy { client(http).fetchBestQuote(PERP) }
            .hasMessageContaining("Invalid bid price")
    }

    @Test
    fun `fetchBestQuote rejects an unparseable price`() {
        val http = FakeHttpClient(status = 200, body = bookResponse(bid = "57500", ask = "n/a"))

        assertThatThrownBy { client(http).fetchBestQuote(PERP) }
            .hasMessageContaining("Invalid ask price")
    }

    /** Missing sizes are cosmetic — depth informs queue expectations but never prices the order. */
    @Test
    fun `fetchBestQuote tolerates a missing size`() {
        val body =
            """
            {"pricebooks":[{"product_id":"$PERP","bids":[{"price":"57500"}],"asks":[{"price":"57501"}]}]}
            """.trimIndent()

        val quote = client(FakeHttpClient(status = 200, body = body)).fetchBestQuote(PERP)

        assertThat(quote.bidSize).isEqualTo(0.0)
        assertThat(quote.at).isNull()
    }

    @Test
    fun `a buy rests on the bid and a sell rests on the ask`() {
        val quote = quote(bid = 57500.0, ask = 57502.0)

        assertThat(quote.restingPriceFor("BUY")).isEqualTo(57500.0)
        assertThat(quote.restingPriceFor("SELL")).isEqualTo(57502.0)
        assertThat(quote.restingPriceFor("buy")).isEqualTo(57500.0)
    }

    @Test
    fun `an unknown side is refused rather than defaulted`() {
        assertThrows<IllegalStateException> { quote(bid = 1.0, ask = 2.0).restingPriceFor("LONG") }
    }

    @Test
    fun `mid and spread describe the cost of immediacy`() {
        val quote = quote(bid = 57500.0, ask = 57502.0)

        assertThat(quote.midPrice).isEqualTo(57501.0)
        assertThat(quote.spreadPercent).isCloseTo(0.003478, within(TOLERANCE))
    }

    @Test
    fun `a crossed book is reported, not thrown`() {
        assertThat(quote(bid = 57502.0, ask = 57500.0).crossed).isTrue()
        assertThat(quote(bid = 57500.0, ask = 57500.0).crossed).isTrue()
        assertThat(quote(bid = 57500.0, ask = 57502.0).crossed).isFalse()
    }

    private fun client(http: FakeHttpClient) = CoinbaseReadOnlyClient(apiKey = "key", rawSecret = TEST_PEM, httpClient = http)

    private fun quote(
        bid: Double,
        ask: Double,
    ) = CoinbaseBestQuote(
        productId = PERP,
        bidPrice = bid,
        bidSize = 1.0,
        askPrice = ask,
        askSize = 1.0,
        at = null,
    )

    private fun bookResponse(
        bid: String,
        ask: String,
    ): String =
        """
        {"pricebooks":[{"product_id":"$PERP",
          "bids":[{"price":"$bid","size":"0.42"}],
          "asks":[{"price":"$ask","size":"1.5"}],
          "time":"2026-08-10T09:00:00Z"}]}
        """.trimIndent()

    private fun within(tolerance: Double) = org.assertj.core.data.Offset.offset(tolerance)

    private companion object {
        const val PERP = "BTC-PERP-INTX"
        const val TOLERANCE = 1e-6
    }
}
