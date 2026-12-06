package com.banjii.bot.exchange.coinbase

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Which **key** signs each leg, which is invisible to a test that shares one fake between clients.
 *
 * A Coinbase key binds to exactly one portfolio, so a transfer must be signed by the key that owns the
 * source. Getting that wrong opens a position cleanly and then fails on the unwind, with collateral
 * posted that cannot be retrieved — so each client here gets its own recorder and the assertions are
 * about which one saw the request.
 */
class CoinbaseCarrySpotLegsTest {
    private val spotHttp = FakeHttpClient(200, SUCCESS_ORDER, routes = mapOf("/portfolios" to SPOT_ONLY))
    private val perpsHttp = FakeHttpClient(200, SUCCESS_ORDER, routes = mapOf("/portfolios" to PERPS_ONLY))

    private val legs =
        CoinbaseCarrySpotLegs(
            spot = CoinbaseSpotClient(apiKey = "primary", rawSecret = TEST_PEM, httpClient = spotHttp),
            perpetuals = CoinbaseSpotClient(apiKey = "perps", rawSecret = TEST_PEM, httpClient = perpsHttp),
        )

    // -----------------------------------------------------------------------------------------
    // Transfers are signed by whoever owns the source portfolio
    // -----------------------------------------------------------------------------------------

    @Test
    fun `moving coins into derivatives is signed by the spot key, because spot is the source`() {
        legs.transferToPerp("AERO", 12.375)

        val body = requireNotNull(spotHttp.bodySentTo("move_funds"))
        assertTrue(body.contains("\"source_portfolio_uuid\":\"$DEFAULT_UUID\""), body)
        assertTrue(body.contains("\"target_portfolio_uuid\":\"$INTX_UUID\""), body)
        assertEquals(null, perpsHttp.bodySentTo("move_funds"), "the perpetuals key must not sign this")
    }

    @Test
    fun `moving coins back is signed by the perpetuals key, because derivatives is the source`() {
        legs.transferToSpot("AERO", 12.375)

        val body = requireNotNull(perpsHttp.bodySentTo("move_funds"))
        assertTrue(body.contains("\"source_portfolio_uuid\":\"$INTX_UUID\""), body)
        assertTrue(body.contains("\"target_portfolio_uuid\":\"$DEFAULT_UUID\""), body)
        assertEquals(
            null,
            spotHttp.bodySentTo("move_funds"),
            "signing the unwind with the spot key strands the collateral",
        )
    }

    @Test
    fun `each portfolio uuid is resolved from the key that owns it, not assumed shared`() {
        // Neither fake can see the other's portfolio, which is the scoped-key case. A resolver that
        // enumerated both from one key would fail here.
        legs.transferToPerp("AERO", 1.0)
        legs.transferToSpot("AERO", 1.0)

        assertTrue(requireNotNull(spotHttp.bodySentTo("move_funds")).contains(DEFAULT_UUID))
        assertTrue(requireNotNull(perpsHttp.bodySentTo("move_funds")).contains(INTX_UUID))
    }

    // -----------------------------------------------------------------------------------------
    // Orders always go through the spot key
    // -----------------------------------------------------------------------------------------

    @Test
    fun `buying and selling are signed by the spot key and never touch the perpetuals one`() {
        legs.buySpot("AERO", 50.0)
        legs.sellSpot("AERO", 12.375)

        assertEquals(2, spotHttp.requestLog().count { it.first.contains("/orders") })
        assertTrue(perpsHttp.requestLog().none { it.first.contains("/orders") })
    }

    /** The quote currency must match the balance used for settlement. */
    @Test
    fun `both legs quote in USDC, because a USD order cannot spend a USDC balance`() {
        legs.buySpot("AERO", 50.0)
        legs.sellSpot("AERO", 12.375)

        val orders = spotHttp.requestLog().filter { it.first.contains("/orders") }.map { it.second }
        assertEquals(2, orders.size)
        orders.forEach { body ->
            assertTrue(body.contains("\"product_id\":\"AERO-USDC\""), body)
            assertFalse(body.contains("\"product_id\":\"AERO-USD\""), "a USD pair cannot be funded: $body")
        }
    }

    @Test
    fun `buying is quote-sized against the USDC product`() {
        legs.buySpot("AERO", 50.0)

        val body = requireNotNull(spotHttp.bodySentTo("/orders"))
        assertTrue(body.contains("\"product_id\":\"AERO-USDC\""), body)
        assertTrue(body.contains("\"quote_size\":\"50\""), body)
    }

    /** Fractional balances must be rounded down to the market increment. */
    @Test
    fun `a sale is rounded down to the product increment, since a balance is finer than a market`() {
        val legs =
            CoinbaseCarrySpotLegs(
                spot = CoinbaseSpotClient(apiKey = "p", rawSecret = TEST_PEM, httpClient = spotHttp),
                perpetuals = CoinbaseSpotClient(apiKey = "x", rawSecret = TEST_PEM, httpClient = perpsHttp),
                spotRules = { rules("0.01") },
            )

        legs.sellSpot("OP", 234.56789999)

        val body = requireNotNull(spotHttp.bodySentTo("/orders"))
        assertTrue(body.contains("\"base_size\":\"234.56\""), body)
    }

    @Test
    fun `rounding a sale is always down, because you cannot sell more than you hold`() {
        val legs =
            CoinbaseCarrySpotLegs(
                spot = CoinbaseSpotClient(apiKey = "p", rawSecret = TEST_PEM, httpClient = spotHttp),
                perpetuals = CoinbaseSpotClient(apiKey = "x", rawSecret = TEST_PEM, httpClient = perpsHttp),
                spotRules = { rules("0.1") },
            )

        legs.sellSpot("AERO", 123.49)

        val body = requireNotNull(spotHttp.bodySentTo("/orders"))
        assertTrue(body.contains("\"base_size\":\"123.4\""), body)
    }

    private fun rules(baseIncrement: String) =
        CoinbaseProductRules(
            productId = "X-USDC",
            baseCurrencyId = "X",
            quoteCurrencyId = "USDC",
            baseIncrement = baseIncrement,
            quoteIncrement = "0.0001",
            quoteMinSize = "1",
            quoteMaxSize = null,
            baseMinSize = baseIncrement,
            baseMaxSize = null,
            status = "online",
        )

    @Test
    fun `tiny quantities are plain decimals, never scientific notation`() {
        legs.sellSpot("PEPE", 0.00001234)

        // Asserted on the value: the product id "PEPE-USDC" contains "E-", so scanning the whole body
        // for an exponent marker finds the asset name rather than the number.
        val body = requireNotNull(spotHttp.bodySentTo("/orders"))
        val size = requireNotNull(Regex("\"base_size\":\"([^\"]+)\"").find(body)).groupValues[1]
        assertEquals("0.00001234", size)
    }

    // -----------------------------------------------------------------------------------------
    // Failures are loud
    // -----------------------------------------------------------------------------------------

    @Test
    fun `a key that cannot see its own portfolio fails loudly rather than transferring nowhere`() {
        val blind =
            CoinbaseCarrySpotLegs(
                spot = CoinbaseSpotClient(apiKey = "p", rawSecret = TEST_PEM, httpClient = spotHttp),
                perpetuals =
                    CoinbaseSpotClient(
                        apiKey = "x",
                        rawSecret = TEST_PEM,
                        httpClient = FakeHttpClient(200, SUCCESS_ORDER, routes = mapOf("/portfolios" to SPOT_ONLY)),
                    ),
            )

        val failure = assertThrows(IllegalStateException::class.java) { blind.transferToSpot("AERO", 1.0) }
        assertTrue(failure.message.orEmpty().contains("derivatives portfolio"), failure.message)
    }

    @Test
    fun `a rejected order throws rather than reporting a fill that did not happen`() {
        val rejecting =
            CoinbaseCarrySpotLegs(
                spot =
                    CoinbaseSpotClient(
                        apiKey = "p",
                        rawSecret = TEST_PEM,
                        httpClient = FakeHttpClient(400, REJECTED_ORDER),
                    ),
                perpetuals = CoinbaseSpotClient(apiKey = "x", rawSecret = TEST_PEM, httpClient = perpsHttp),
            )

        assertThrows(IllegalStateException::class.java) { rejecting.buySpot("AERO", 50.0) }
    }

    private companion object {
        const val DEFAULT_UUID = "11111111-1111-1111-1111-111111111111"
        const val INTX_UUID = "22222222-2222-2222-2222-222222222222"

        const val SUCCESS_ORDER = """{"success":true,"success_response":{"order_id":"o-1"}}"""
        const val REJECTED_ORDER = """{"success":false,"error_response":{"message":"insufficient funds"}}"""

        /** What a Primary-scoped key sees: its own portfolio and not the derivatives one. */
        const val SPOT_ONLY = """
            {"portfolios":[{"uuid":"$DEFAULT_UUID","name":"Default","type":"DEFAULT","deleted":false}]}
        """

        /** What a Perpetuals-scoped key sees. */
        const val PERPS_ONLY = """
            {"portfolios":[{"uuid":"$INTX_UUID","name":"Perpetuals","type":"INTX","deleted":false}]}
        """
    }
}
