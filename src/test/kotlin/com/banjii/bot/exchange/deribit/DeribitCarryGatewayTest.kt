package com.banjii.bot.exchange.deribit

import com.banjii.bot.exchange.coinbase.CoinbaseCarrySpotLegs
import com.banjii.bot.exchange.coinbase.CoinbaseSpotClient
import com.banjii.bot.exchange.coinbase.FakeHttpClient
import com.banjii.bot.exchange.coinbase.TEST_PEM
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeribitCarryGatewayTest {
    private fun gateway(
        status: Int = 200,
        orderBody: String = SUCCESS_ORDER,
        portfolioBody: String = TWO_PORTFOLIOS,
    ): Pair<DeribitCarryGateway, FakeHttpClient> {
        val http =
            FakeHttpClient(
                status = status,
                body = orderBody,
                routes = mapOf("/portfolios" to portfolioBody, "/api/v2" to DERIBIT_ORDER),
            )
        // One fake for both keys here: these tests are about payload shape, not which key signs.
        // CoinbaseCarrySpotLegsTest covers the key routing with a recorder per client.
        val legs =
            CoinbaseCarrySpotLegs(
                spot = CoinbaseSpotClient(apiKey = "primary", rawSecret = TEST_PEM, httpClient = http),
                perpetuals = CoinbaseSpotClient(apiKey = "perps", rawSecret = TEST_PEM, httpClient = http),
            )
        val perps =
            DeribitPerpetualClient(
                DeribitJsonRpcClient(
                    DeribitAuthenticator(apiKey = "k", rawSecret = TEST_PEM, httpClient = http),
                    httpClient = http,
                ),
            )
        return DeribitCarryGateway(legs, perps) to http
    }

    // -----------------------------------------------------------------------------------------
    // The spot leg stays on Coinbase
    // -----------------------------------------------------------------------------------------

    @Test
    fun `buying goes to the Coinbase order path, quote-sized, against the USDC product`() {
        val (carry, http) = gateway()

        carry.buySpot("AERO", 50.0)

        val body = requireNotNull(http.bodySentTo("/orders"))
        assertTrue(body.contains("\"product_id\":\"AERO-USDC\""), body)
        assertTrue(body.contains("\"quote_size\":\"50\""), body)
        assertTrue(body.contains("\"side\":\"BUY\""), body)
    }

    @Test
    fun `selling is base-sized, because an exit must clear the holding rather than raise an amount`() {
        val (carry, http) = gateway()

        carry.sellSpot("AERO", 12.375)

        val body = requireNotNull(http.bodySentTo("/orders"))
        assertTrue(body.contains("\"base_size\":\"12.375\""), body)
        assertTrue(body.contains("\"side\":\"SELL\""), body)
    }

    /**
     * `Double.toString` renders 0.0001 as `1.0E-4`, which the venue rejects as a malformed amount. Coins
     * in this universe trade at fractions of a cent, so this is the common case and not an edge one.
     */
    @Test
    fun `tiny quantities are sent as plain decimals, never in scientific notation`() {
        val (carry, http) = gateway()

        carry.sellSpot("PEPE", 0.00001234)

        // Asserted on the value alone: the product id "PEPE-USDC" contains "E-", so scanning the whole
        // body for an exponent marker finds the asset name and not the number.
        val body = requireNotNull(http.bodySentTo("/orders"))
        val size = requireNotNull(Regex("\"base_size\":\"([^\"]+)\"").find(body)).groupValues[1]
        assertEquals("0.00001234", size)
        assertFalse(size.contains("E", ignoreCase = true), "scientific notation would be rejected: $size")
    }

    @Test
    fun `a rejected spot order throws rather than reporting success`() {
        val (carry, _) = gateway(status = 400, orderBody = REJECTED_ORDER)

        assertThrows(IllegalStateException::class.java) { carry.buySpot("AERO", 50.0) }
    }

    // -----------------------------------------------------------------------------------------
    // Transfers stay on Coinbase too, and must point the right way
    // -----------------------------------------------------------------------------------------

    @Test
    fun `transferring in moves from the default portfolio to the derivatives one`() {
        val (carry, http) = gateway()

        carry.transferToPerp("AERO", 12.375)

        val body = requireNotNull(http.bodySentTo("move_funds"))
        assertTrue(body.contains("\"source_portfolio_uuid\":\"$DEFAULT_UUID\""), body)
        assertTrue(body.contains("\"target_portfolio_uuid\":\"$INTX_UUID\""), body)
        assertTrue(body.contains("\"currency\":\"AERO\""), body)
    }

    @Test
    fun `transferring out is the same call with the portfolios swapped`() {
        val (carry, http) = gateway()

        carry.transferToSpot("AERO", 12.375)

        val body = requireNotNull(http.bodySentTo("move_funds"))
        assertTrue(body.contains("\"source_portfolio_uuid\":\"$INTX_UUID\""), body)
        assertTrue(body.contains("\"target_portfolio_uuid\":\"$DEFAULT_UUID\""), body)
    }

    @Test
    fun `portfolios are resolved by type, never by their user-editable names`() {
        // Names are deliberately misleading: resolving by name would pick the wrong one both times.
        val (carry, http) = gateway(portfolioBody = MISLEADING_NAMES)

        carry.transferToPerp("AERO", 1.0)

        val body = requireNotNull(http.bodySentTo("move_funds"))
        assertTrue(body.contains("\"target_portfolio_uuid\":\"$INTX_UUID\""), body)
    }

    @Test
    fun `a deleted derivatives portfolio is not addressable and fails loudly`() {
        val (carry, _) = gateway(portfolioBody = DELETED_INTX)

        val failure = assertThrows(IllegalStateException::class.java) { carry.transferToPerp("AERO", 1.0) }
        assertTrue(failure.message.orEmpty().contains("derivatives portfolio"), failure.message)
    }

    @Test
    fun `portfolios are resolved once per key and reused across every transfer`() {
        val (carry, http) = gateway()

        carry.transferToPerp("AERO", 1.0)
        carry.transferToSpot("AERO", 1.0)
        carry.transferToPerp("AERO", 2.0)
        carry.transferToSpot("AERO", 2.0)

        // Two, not four: one lookup per key. Both keys resolve because a transfer is signed by whoever
        // owns the source portfolio, and each resolves its own rather than assuming it can see the
        // other's. UUIDs are account facts, not market data, so they are never re-fetched per transfer.
        val lookups = http.requestLog().count { it.first.contains("/portfolios") && !it.first.contains("move") }
        assertEquals(2, lookups)
    }

    // -----------------------------------------------------------------------------------------
    // The perp leg goes to the new gateway
    // -----------------------------------------------------------------------------------------

    @Test
    fun `shorting addresses the migrated instrument name on the Deribit gateway`() {
        val (carry, http) = gateway()

        carry.shortPerp("AERO", 12.375)

        // Matched on the method, not the URI: JSON-RPC posts every call to the same path, so the auth
        // exchange and the order are indistinguishable by URL.
        val body = requireNotNull(http.requestLog().map { it.second }.firstOrNull { it.contains("private/sell") })
        assertTrue(body.contains("AERO_USDC-PERPETUAL"), body)
        assertTrue(body.contains("\"type\":\"market\""), body)
    }

    @Test
    fun `closing the hedge sends no size, letting the venue close exactly what is open`() {
        val (carry, http) = gateway()

        carry.closePerp("AERO")

        val body =
            requireNotNull(http.requestLog().map { it.second }.firstOrNull { it.contains("close_position") })
        assertFalse(body.contains("\"amount\""), "sizing it ourselves risks a residual short: $body")
    }

    private companion object {
        const val DEFAULT_UUID = "11111111-1111-1111-1111-111111111111"
        const val INTX_UUID = "22222222-2222-2222-2222-222222222222"

        const val SUCCESS_ORDER = """{"success":true,"success_response":{"order_id":"o-1"}}"""
        const val REJECTED_ORDER = """{"success":false,"error_response":{"message":"insufficient funds"}}"""
        const val DERIBIT_ORDER = """{"result":{"order":{"order_id":"d-1"},"access_token":"t","expires_in":900}}"""

        const val TWO_PORTFOLIOS = """
            {"portfolios":[
              {"uuid":"$DEFAULT_UUID","name":"Default","type":"DEFAULT","deleted":false},
              {"uuid":"$INTX_UUID","name":"Perpetuals","type":"INTX","deleted":false}
            ]}
        """

        const val MISLEADING_NAMES = """
            {"portfolios":[
              {"uuid":"$DEFAULT_UUID","name":"Perpetuals","type":"DEFAULT","deleted":false},
              {"uuid":"$INTX_UUID","name":"Default","type":"INTX","deleted":false}
            ]}
        """

        const val DELETED_INTX = """
            {"portfolios":[
              {"uuid":"$DEFAULT_UUID","name":"Default","type":"DEFAULT","deleted":false},
              {"uuid":"$INTX_UUID","name":"Perpetuals","type":"INTX","deleted":true}
            ]}
        """
    }
}
