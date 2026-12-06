package com.banjii.bot.exchange.coinbase

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * Covers the limit-order payload and how its outcomes are read back.
 *
 * The payload is the whole safety argument for passive entry. Three fields carry it: `post_only`
 * stops the order ever paying the taker fee, `end_time` stops it outliving its signal, and the
 * attached bracket stops a fill producing an unprotected position. Each is asserted here because a
 * silent omission would look exactly like success.
 */
class CoinbaseLimitOrderTest {
    @Test
    fun `createLimitOrder submits a good-till-date post-only limit order`() {
        val http = FakeHttpClient(status = 200, body = ACCEPTED)

        val result = client(http).createLimitOrder(request())

        assertThat(result.success).isTrue()
        assertThat(result.orderId).isEqualTo("abc-123")

        val body = http.lastBody()
        assertThat(body).contains("\"limit_limit_gtd\"")
        assertThat(body).contains("\"base_size\":\"0.00030000\"")
        assertThat(body).contains("\"limit_price\":\"57500.1\"")
        assertThat(body).contains("\"post_only\":true")
        assertThat(body).doesNotContain("market_market_ioc")
    }

    /** The venue rejects a malformed timestamp, and an expiry that never arrives is the failure. */
    @Test
    fun `end_time is sent as an ISO-8601 instant`() {
        val http = FakeHttpClient(status = 200, body = ACCEPTED)

        client(http).createLimitOrder(request(endTime = Instant.parse("2026-08-10T09:30:00Z")))

        assertThat(http.lastBody()).contains("\"end_time\":\"2026-08-10T09:30:00Z\"")
    }

    /**
     * The property the whole plan turned on. `attached_order_configuration` is top-level, not part of
     * `order_configuration`, so the bracket rides on a limit order exactly as on a market order and
     * a filled entry is protected from the moment it exists.
     */
    @Test
    fun `the protective bracket rides on the limit order unchanged`() {
        val http = FakeHttpClient(status = 200, body = ACCEPTED)

        client(http).createLimitOrder(
            request(
                bracket =
                    CoinbaseAttachedTriggerBracketGtc(
                        limitPrice = "60710.3",
                        stopTriggerPrice = "54319.7",
                    ),
            ),
        )

        val body = http.lastBody()
        assertThat(body).contains("\"attached_order_configuration\":{\"trigger_bracket_gtc\"")
        assertThat(body).contains("\"stop_trigger_price\":\"54319.7\"")
    }

    @Test
    fun `post_only can be disabled explicitly, and never is by default`() {
        val on = FakeHttpClient(status = 200, body = ACCEPTED)
        val off = FakeHttpClient(status = 200, body = ACCEPTED)

        client(on).createLimitOrder(request())
        client(off).createLimitOrder(request(postOnly = false))

        assertThat(on.lastBody()).contains("\"post_only\":true")
        assertThat(off.lastBody()).contains("\"post_only\":false")
    }

    @Test
    fun `a rejection surfaces the venue's reason`() {
        val body =
            """
            {"success":false,"error_response":{"preview_failure_reason":"PREVIEW_POST_ONLY_WOULD_CROSS"}}
            """.trimIndent()

        val result = client(FakeHttpClient(status = 200, body = body)).createLimitOrder(request())

        assertThat(result.success).isFalse()
        assertThat(result.orderId).isNull()
        assertThat(result.errorMessage).contains("POST_ONLY")
    }

    @Test
    fun `an HTTP failure is reported without an order id`() {
        val http = FakeHttpClient(status = 400, body = """{"error_response":{"message":"bad request"}}""")

        val result = client(http).createLimitOrder(request())

        assertThat(result.success).isFalse()
        assertThat(result.orderId).isNull()
        assertThat(result.errorMessage).contains("HTTP 400")
    }

    /** Extracting the shared submit path must not have altered what a market order sends. */
    @Test
    fun `the market path still sends market_market_ioc`() {
        val http = FakeHttpClient(status = 200, body = ACCEPTED)

        client(http).createMarketOrder(
            CoinbaseCreateOrderRequest(
                clientOrderId = "c1",
                productId = PERP,
                side = "BUY",
                baseSize = "0.00030000",
                leverage = "1.00",
            ),
        )

        val body = http.lastBody()
        assertThat(body).contains("\"market_market_ioc\"")
        assertThat(body).doesNotContain("limit_limit_gtd")
        assertThat(body).doesNotContain("post_only")
    }

    private fun client(http: FakeHttpClient) = CoinbaseOrderExecutionClient(apiKey = "key", rawSecret = TEST_PEM, httpClient = http)

    private fun request(
        endTime: Instant = Instant.parse("2026-08-10T09:30:00Z"),
        postOnly: Boolean = true,
        bracket: CoinbaseAttachedTriggerBracketGtc? = null,
    ) = CoinbaseCreateLimitOrderRequest(
        clientOrderId = "c1",
        productId = PERP,
        side = "BUY",
        baseSize = "0.00030000",
        limitPrice = "57500.1",
        endTime = endTime,
        leverage = "1.00",
        postOnly = postOnly,
        attachedTriggerBracketGtc = bracket,
    )

    private companion object {
        const val PERP = "BTC-PERP-INTX"
        const val ACCEPTED = """{"success":true,"success_response":{"order_id":"abc-123"}}"""
    }
}
