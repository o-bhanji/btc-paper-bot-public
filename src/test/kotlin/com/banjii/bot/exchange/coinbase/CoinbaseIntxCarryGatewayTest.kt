package com.banjii.bot.exchange.coinbase

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The INTX gateway and the spot legs it shares with the Deribit one.
 *
 * These cover the whole surface for the pre-cutover run, which is the only period this adapter exists
 * for. The perp assertions are what differ from `DeribitCarryGatewayTest`; the spot and transfer ones
 * are here because this is the composition that will actually run.
 */
class CoinbaseIntxCarryGatewayTest {
    private fun gateway(
        status: Int = 200,
        orderBody: String = SUCCESS_ORDER,
        portfolioBody: String = TWO_PORTFOLIOS,
    ): Pair<CoinbaseIntxCarryGateway, FakeHttpClient> {
        val http =
            FakeHttpClient(status = status, body = orderBody, routes = mapOf("/portfolios" to portfolioBody))
        // One fake for both keys here: these tests are about payload shape, not which key signs.
        // CoinbaseCarrySpotLegsTest covers the key routing with a recorder per client.
        val legs =
            CoinbaseCarrySpotLegs(
                spot = CoinbaseSpotClient(apiKey = "primary", rawSecret = TEST_PEM, httpClient = http),
                perpetuals = CoinbaseSpotClient(apiKey = "perps", rawSecret = TEST_PEM, httpClient = http),
            )
        val orders = CoinbaseOrderExecutionClient(apiKey = "k", rawSecret = TEST_PEM, httpClient = http)
        return CoinbaseIntxCarryGateway(legs, orders, perpRules = { rules }) to http
    }

    /** AERO's real contract: whole tenths of a coin. Overridden per test where the increment matters. */
    private var rules: CoinbaseProductRules? = productRules(baseIncrement = "0.1", baseMinSize = "0.1")

    private fun productRules(
        baseIncrement: String,
        baseMinSize: String,
    ) = CoinbaseProductRules(
        productId = "AERO-PERP-INTX",
        baseCurrencyId = "AERO",
        quoteCurrencyId = "USDC",
        baseIncrement = baseIncrement,
        quoteIncrement = "0.0001",
        quoteMinSize = "10",
        quoteMaxSize = null,
        baseMinSize = baseMinSize,
        baseMaxSize = null,
        status = "STANDARD",
    )

    // -----------------------------------------------------------------------------------------
    // The perp legs — what is INTX-specific
    // -----------------------------------------------------------------------------------------

    @Test
    fun `shorting addresses the INTX perp product at 1x, because the position is neutral not levered`() {
        val (carry, http) = gateway()

        carry.shortPerp("AERO", 12.375)

        val body = requireNotNull(http.bodySentTo("/orders"))
        assertTrue(body.contains("\"product_id\":\"AERO-PERP-INTX\""), body)
        assertTrue(body.contains("\"side\":\"SELL\""), body)
        // 12.375 spot units, but the contract trades in tenths — see the rounding tests below.
        assertTrue(body.contains("\"base_size\":\"12.3\""), body)
        assertTrue(body.contains("\"leverage\":\"1\""), body)
    }

    // -----------------------------------------------------------------------------------------
    // Sizing the short to the contract, which is what the spot leg cannot know
    // -----------------------------------------------------------------------------------------

    /** Verifies rounding to the contract increment. */
    @Test
    fun `a size finer than the contract increment is rounded to something the venue accepts`() {
        rules = productRules(baseIncrement = "1", baseMinSize = "10")
        val (carry, http) = gateway()

        carry.shortPerp("FARTCOIN", 123.45)

        val body = requireNotNull(http.bodySentTo("/orders"))
        assertTrue(body.contains("\"base_size\":\"123\""), body)
    }

    @Test
    fun `rounding is always down, because shorting more than the spot held is a naked short`() {
        rules = productRules(baseIncrement = "1", baseMinSize = "1")
        val (carry, http) = gateway()

        carry.shortPerp("FARTCOIN", 123.99)

        // 124 would be the nearest, and would leave a fraction of a coin short against no spot at all.
        val body = requireNotNull(http.bodySentTo("/orders"))
        assertTrue(body.contains("\"base_size\":\"123\""), body)
    }

    @Test
    fun `a size already on the increment is sent unchanged rather than reformatted`() {
        val (carry, http) = gateway()

        carry.shortPerp("AERO", 123.4)

        val body = requireNotNull(http.bodySentTo("/orders"))
        assertTrue(body.contains("\"base_size\":\"123.4\""), body)
    }

    @Test
    fun `too little collateral to reach one increment fails loudly instead of shorting nothing`() {
        rules = productRules(baseIncrement = "1", baseMinSize = "10")
        val (carry, _) = gateway()

        val failure = assertThrows(IllegalStateException::class.java) { carry.shortPerp("FARTCOIN", 4.0) }
        assertTrue(failure.message.orEmpty().contains("minimum"), failure.message)
    }

    @Test
    fun `unreadable contract rules refuse the leg rather than guessing a size`() {
        rules = null
        val (carry, http) = gateway()

        val failure = assertThrows(IllegalStateException::class.java) { carry.shortPerp("AERO", 123.4) }
        assertTrue(failure.message.orEmpty().contains("unreadable"), failure.message)
        // Nothing must reach the venue: a guessed size is how the position became naked in the first place.
        assertEquals(null, http.bodySentTo("/orders"))
    }

    @Test
    fun `closing goes to close_position and sends no size, so a flat position cannot become a long`() {
        val (carry, http) = gateway()

        carry.closePerp("AERO")

        val body = requireNotNull(http.bodySentTo("close_position"))
        assertTrue(body.contains("\"product_id\":\"AERO-PERP-INTX\""), body)
        assertFalse(body.contains("base_size"), "an offsetting buy would open a long: $body")
        assertFalse(body.contains("\"side\""), body)
    }

    @Test
    fun `a rejected short throws rather than reporting a hedge that does not exist`() {
        val (carry, _) = gateway(status = 400, orderBody = REJECTED_ORDER)

        val failure = assertThrows(IllegalStateException::class.java) { carry.shortPerp("AERO", 1.0) }
        assertTrue(failure.message.orEmpty().contains("perp short"), failure.message)
    }

    @Test
    fun `a rejected close throws, because a silent failure would leave an unhedged short`() {
        val (carry, _) = gateway(status = 400, orderBody = REJECTED_ORDER)

        assertThrows(IllegalStateException::class.java) { carry.closePerp("AERO") }
    }

    // -----------------------------------------------------------------------------------------
    // The shared spot legs, in the composition that will actually run
    // -----------------------------------------------------------------------------------------

    @Test
    fun `buying is quote-sized against the USDC spot product, not the perp`() {
        val (carry, http) = gateway()

        carry.buySpot("AERO", 50.0)

        val body = requireNotNull(http.bodySentTo("/orders"))
        assertTrue(body.contains("\"product_id\":\"AERO-USDC\""), body)
        assertTrue(body.contains("\"quote_size\":\"50\""), body)
    }

    @Test
    fun `tiny quantities are plain decimals, never scientific notation`() {
        val (carry, http) = gateway()

        carry.sellSpot("PEPE", 0.00001234)

        // Asserted on the value: the product id "PEPE-USDC" contains "E-", so scanning the whole body
        // for an exponent marker finds the asset name rather than the number.
        val body = requireNotNull(http.bodySentTo("/orders"))
        val size = requireNotNull(Regex("\"base_size\":\"([^\"]+)\"").find(body)).groupValues[1]
        assertEquals("0.00001234", size)
    }

    @Test
    fun `transfers point the right way and swap cleanly`() {
        val (carry, http) = gateway()

        carry.transferToPerp("AERO", 12.375)

        val body = requireNotNull(http.bodySentTo("move_funds"))
        assertTrue(body.contains("\"source_portfolio_uuid\":\"$DEFAULT_UUID\""), body)
        assertTrue(body.contains("\"target_portfolio_uuid\":\"$INTX_UUID\""), body)
    }

    @Test
    fun `portfolios resolve by type, so a rename cannot misdirect a transfer`() {
        val (carry, http) = gateway(portfolioBody = MISLEADING_NAMES)

        carry.transferToSpot("AERO", 1.0)

        val body = requireNotNull(http.bodySentTo("move_funds"))
        assertTrue(body.contains("\"source_portfolio_uuid\":\"$INTX_UUID\""), body)
        assertTrue(body.contains("\"target_portfolio_uuid\":\"$DEFAULT_UUID\""), body)
    }

    private companion object {
        const val DEFAULT_UUID = "11111111-1111-1111-1111-111111111111"
        const val INTX_UUID = "22222222-2222-2222-2222-222222222222"

        const val SUCCESS_ORDER = """{"success":true,"success_response":{"order_id":"o-1"}}"""
        const val REJECTED_ORDER = """{"success":false,"error_response":{"message":"insufficient funds"}}"""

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
    }
}
