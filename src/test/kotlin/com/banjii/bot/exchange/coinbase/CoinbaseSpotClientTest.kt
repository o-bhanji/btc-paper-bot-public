package com.banjii.bot.exchange.coinbase

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Account-specific historical notes omitted from the public source. */
class CoinbaseSpotClientTest {
    private fun client(http: FakeHttpClient) = CoinbaseSpotClient(apiKey = "test-key", rawSecret = TEST_PEM, httpClient = http)

    @Test
    fun `a spot buy is sized in cash and carries no futures fields`() {
        val http = FakeHttpClient(status = 200, body = ACCEPTED)

        val result = client(http).buy("AERO-USD", quoteSize = "50", clientOrderId = "carry-1")

        assertThat(result.success).isTrue()
        assertThat(result.orderId).isEqualTo("order-1")
        val body = http.lastBody()
        assertThat(body).contains("\"quote_size\":\"50\"")
        assertThat(body).contains("\"side\":\"BUY\"")
        assertThat(body).contains("\"market_market_ioc\"")
        // The reason this client exists rather than a branch in the futures one.
        assertThat(body).doesNotContain("leverage")
        assertThat(body).doesNotContain("margin_type")
    }

    @Test
    fun `a spot sell is sized in units so the exit clears the holding`() {
        val http = FakeHttpClient(status = 200, body = ACCEPTED)

        client(http).sell("AERO-USD", baseSize = "12.375", clientOrderId = "carry-2")

        val body = http.lastBody()
        assertThat(body).contains("\"base_size\":\"12.375\"")
        assertThat(body).contains("\"side\":\"SELL\"")
        assertThat(body).doesNotContain("quote_size")
    }

    @Test
    fun `a rejected order reports the venue's reason, not a generic one`() {
        val http = FakeHttpClient(status = 400, body = REJECTED)

        val result = client(http).buy("AERO-USD", quoteSize = "0.5", clientOrderId = "carry-3")

        assertThat(result.success).isFalse()
        assertThat(result.errorMessage).contains("order size is too small")
    }

    @Test
    fun `a 200 carrying success false is a failure, not a fill`() {
        val http = FakeHttpClient(status = 200, body = """{"success":false,"error_response":{"message":"no"}}""")

        assertThat(client(http).buy("AERO-USD", "50", "carry-4").success).isFalse()
    }

    @Test
    fun `a transfer names the token and its units, and posts to the surviving endpoint`() {
        val http = FakeHttpClient(status = 200, body = "{}")

        val result =
            client(http).moveFunds(
                CoinbaseMoveFundsRequest(
                    units = "12.375",
                    currency = "AERO",
                    sourcePortfolioUuid = "src-uuid",
                    targetPortfolioUuid = "dst-uuid",
                ),
            )

        assertThat(result.accepted).isTrue()
        // Not intx/allocate, which Coinbase retires on 2026-09-09.
        assertThat(http.lastUri()).endsWith("/api/v3/brokerage/portfolios/move_funds")
        val body = http.lastBody()
        assertThat(body).contains("\"value\":\"12.375\"")
        assertThat(body).contains("\"currency\":\"AERO\"")
        assertThat(body).contains("\"source_portfolio_uuid\":\"src-uuid\"")
        assertThat(body).contains("\"target_portfolio_uuid\":\"dst-uuid\"")
    }

    @Test
    fun `a refused transfer is not reported as accepted`() {
        val http = FakeHttpClient(status = 403, body = """{"message":"transfer not permitted"}""")

        val result =
            client(http).moveFunds(CoinbaseMoveFundsRequest("1", "AERO", "src-uuid", "dst-uuid"))

        assertThat(result.accepted).isFalse()
        assertThat(result.errorMessage).contains("transfer not permitted")
    }

    @Test
    fun `portfolios come back with the type a transfer resolves against`() {
        val http = FakeHttpClient(status = 200, body = PORTFOLIOS)

        val portfolios = client(http).portfolios()

        assertThat(portfolios).hasSize(2)
        // Names are user-editable; the type is what identifies which portfolio is which.
        assertThat(portfolios.single { it.type == "INTX" }.uuid).isEqualTo("perp-uuid")
        assertThat(portfolios.single { it.type == "DEFAULT" }.uuid).isEqualTo("default-uuid")
    }

    @Test
    fun `an unreadable portfolio list yields nothing rather than a partial answer`() {
        val http = FakeHttpClient(status = 500, body = "gateway error")

        assertThat(client(http).portfolios()).isEmpty()
    }

    private companion object {
        const val ACCEPTED = """{"success":true,"success_response":{"order_id":"order-1"}}"""
        const val REJECTED = """{"error_response":{"message":"order size is too small"}}"""
        const val PORTFOLIOS = """
            {"portfolios":[
              {"uuid":"default-uuid","name":"Default","type":"DEFAULT","deleted":false},
              {"uuid":"perp-uuid","name":"Perpetuals","type":"INTX","deleted":false}
            ]}
        """
    }
}
