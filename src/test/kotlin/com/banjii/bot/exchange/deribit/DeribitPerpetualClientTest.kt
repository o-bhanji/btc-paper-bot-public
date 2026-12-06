package com.banjii.bot.exchange.deribit

import com.banjii.bot.exchange.coinbase.FakeHttpClient
import com.banjii.bot.exchange.coinbase.TEST_PEM
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The perpetual leg, against fixtures shaped like Deribit's published schema.
 *
 * **No response here has come from the live gateway** — Coinbase serves no traffic there until
 * 2026-09-09. The field names are the least certain part of this branch and should be the first thing
 * checked on the day.
 */
class DeribitPerpetualClientTest {
    private fun client(http: FakeHttpClient) =
        DeribitPerpetualClient(
            DeribitJsonRpcClient(
                authenticator =
                    DeribitAuthenticator(
                        apiKey = "organizations/example-organization/apiKeys/example-key",
                        rawSecret = TEST_PEM,
                        httpClient = FakeHttpClient(200, TOKEN),
                    ),
                httpClient = http,
            ),
        )

    @Test
    fun `perpetuals are filtered by settlement period, not by an invalid kind`() {
        // Verified against the live public endpoint: kind=perpetual is rejected as an invalid enum,
        // so the filter has to happen on the response.
        val http = FakeHttpClient(status = 200, body = INSTRUMENTS)

        val perps = client(http).perpetuals()

        assertThat(http.lastBody()).contains("\"kind\":\"future\"")
        assertThat(perps.map { it.instrumentName }).containsExactly("AERO_USDC-PERPETUAL", "BTC_USDC-PERPETUAL")
        assertThat(perps.first().baseCurrency).isEqualTo("AERO")
        assertThat(perps.first().tickSize).isEqualTo(0.0001)
        assertThat(perps.first().minTradeAmount).isEqualTo(1.0)
    }

    @Test
    fun `positions are keyed by base asset so they compare against a spot holding`() {
        val http = FakeHttpClient(status = 200, body = POSITIONS)

        val positions = client(http).positions()

        assertThat(positions.keys).containsExactlyInAnyOrder("AERO", "BTC")
        val aero = positions.getValue("AERO")
        assertThat(aero.size).isEqualTo(-12.375)
        assertThat(aero.isShort).isTrue()
        // Unsigned, because the spot side it offsets has no sign.
        assertThat(aero.units).isEqualTo(12.375)
        assertThat(positions.getValue("BTC").isShort).isFalse()
    }

    @Test
    fun `sizes parse whether the venue sends numbers or strings`() {
        // The new gateway sends JSON numbers; every existing adapter here expects decimal strings.
        val asStrings =
            FakeHttpClient(
                status = 200,
                body = """{"result":[{"instrument_name":"AERO_USDC-PERPETUAL","size":"-12.375","mark_price":"0.41"}]}""",
            )

        val position = client(asStrings).positions().getValue("AERO")

        assertThat(position.size).isEqualTo(-12.375)
        assertThat(position.markPrice).isEqualTo(0.41)
    }

    @Test
    fun `the account summary keeps the raw payload alongside the typed fields`() {
        // marginModel is what the strategy waits on, and the raw node means checking an unexpected
        // field on 2026-09-09 needs no code change.
        val http = FakeHttpClient(status = 200, body = SUMMARY)

        val summary = client(http).accountSummary()

        assertThat(summary.equity).isEqualTo(394.04)
        assertThat(summary.marginModel).isEqualTo("cross_pm")
        assertThat(summary.raw.text("some_field_we_did_not_anticipate")).isEqualTo("visible anyway")
    }

    @Test
    fun `opening the hedge is a market sell sized in base units`() {
        // Market, not limit: the leg exists to neutralise price, and a resting order leaves the spot
        // side unhedged for as long as it rests.
        val http = FakeHttpClient(status = 200, body = ORDER_PLACED)

        val orderId = client(http).sellToOpen("AERO_USDC-PERPETUAL", amount = 12.375, label = "carry-1")

        assertThat(orderId).isEqualTo("order-77")
        val body = http.lastBody()
        assertThat(http.lastUri()).endsWith("/api/v2/private/sell")
        assertThat(body).contains("\"amount\":12.375")
        assertThat(body).contains("\"type\":\"market\"")
        assertThat(body).contains("\"label\":\"carry-1\"")
    }

    @Test
    fun `closing uses close_position so the venue sizes it, not us`() {
        // Sizing it ourselves means reading the size, then racing a funding settlement or partial fill
        // before the order lands — and a close that misses leaves a residual short against no spot.
        val http = FakeHttpClient(status = 200, body = ORDER_PLACED)

        client(http).closePosition("AERO_USDC-PERPETUAL")

        assertThat(http.lastUri()).endsWith("/api/v2/private/close_position")
        assertThat(http.lastBody()).doesNotContain("amount")
    }

    @Test
    fun `an unreadable position is dropped rather than defaulted`() {
        val http =
            FakeHttpClient(
                status = 200,
                body = """{"result":[{"instrument_name":"AERO_USDC-PERPETUAL"},{"size":-1.0}]}""",
            )

        assertThat(client(http).positions()).isEmpty()
    }

    @Test
    fun `the instrument name follows the new symbology`() {
        assertThat(perpetualInstrumentName("AERO")).isEqualTo("AERO_USDC-PERPETUAL")
        assertThat(perpetualInstrumentName("BTC")).isEqualTo("BTC_USDC-PERPETUAL")
    }

    private companion object {
        const val TOKEN = """{"result":{"access_token":"access-abc","expires_in":900}}"""
        const val INSTRUMENTS = """
            {"result":[
              {"instrument_name":"AERO_USDC-PERPETUAL","base_currency":"AERO","settlement_period":"perpetual",
               "tick_size":0.0001,"min_trade_amount":1},
              {"instrument_name":"BTC_USDC-PERPETUAL","base_currency":"BTC","settlement_period":"perpetual",
               "tick_size":0.5,"min_trade_amount":0.001},
              {"instrument_name":"BTC-12JUN26","base_currency":"BTC","settlement_period":"month"}
            ]}
        """
        const val POSITIONS = """
            {"result":[
              {"instrument_name":"AERO_USDC-PERPETUAL","base_currency":"AERO","size":-12.375,"mark_price":0.41},
              {"instrument_name":"BTC_USDC-PERPETUAL","base_currency":"BTC","size":0.001,"mark_price":63000}
            ]}
        """
        const val SUMMARY = """
            {"result":{"currency":"USDC","equity":394.04,"available_funds":390.2,"margin_balance":394.04,
             "margin_model":"cross_pm","some_field_we_did_not_anticipate":"visible anyway"}}
        """
        const val ORDER_PLACED = """{"result":{"order":{"order_id":"order-77","order_state":"filled"}}}"""
    }
}
