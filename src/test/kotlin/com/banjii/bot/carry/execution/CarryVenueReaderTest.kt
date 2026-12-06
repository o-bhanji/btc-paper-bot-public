package com.banjii.bot.carry.execution

import com.banjii.bot.carry.CarryPhase
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.exchange.coinbase.FakeHttpClient
import com.banjii.bot.exchange.coinbase.TEST_PEM
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What the reader says when it cannot see the venue.
 *
 * This matters more than the happy path. Every phase in the strategy is derived from these three reads,
 * and an empty answer and a failed one lead to opposite actions: "no short against this collateral" is
 * a delisting worth unwinding for, while "I could not reach the positions endpoint" must never unwind
 * anything. Confusing the two moves collateral out from under a live short.
 */
class CarryVenueReaderTest {
    private fun reader(
        accounts: String = SPOT_ACCOUNTS,
        balances: String = INTX_BALANCES,
        positions: String = INTX_POSITIONS,
        failing: Map<String, Int> = emptyMap(),
    ): CarryVenueReader {
        val http =
            FakeHttpClient(
                status = 200,
                body = "{}",
                routes =
                    mapOf(
                        "/brokerage/accounts" to accounts,
                        "/intx/balances" to balances,
                        "/intx/positions" to positions,
                    ),
                statusRoutes = failing,
            )
        val client = CoinbaseReadOnlyClient(apiKey = "k", rawSecret = TEST_PEM, httpClient = http)
        return CarryVenueReader(spotClient = client, intxClient = client, portfolioUuid = PORTFOLIO)
    }

    // -----------------------------------------------------------------------------------------
    // The happy path, so the failure cases below are read against a known-good baseline
    // -----------------------------------------------------------------------------------------

    @Test
    fun `a hedged coin reads as collateral plus a short`() {
        val holding = requireNotNull(reader().read(listOf("AERO"))["AERO"])

        assertEquals(12.34, holding.collateralUnits)
        assertEquals(12.34, holding.shortUnits)
        assertEquals(CarryPhase.HEDGED, holding.phase(dustUnits = 0.0))
    }

    @Test
    fun `held units are reported separately, because they cannot be moved or sold`() {
        val holding = requireNotNull(reader().read(listOf("AERO"))["AERO"])

        // hold 0.5 + transfer_hold 0.25 — both commit the units, and the executor sizes against neither.
        assertEquals(0.75, holding.heldUnits)
    }

    @Test
    fun `a coin the venue does not mention is flat rather than missing`() {
        val holding = requireNotNull(reader().read(listOf("NOTHING"))["NOTHING"])

        assertEquals(CarryPhase.FLAT, holding.phase(dustUnits = 0.0))
    }

    // -----------------------------------------------------------------------------------------
    // A failed read is never an empty one
    // -----------------------------------------------------------------------------------------

    /**
     * The dangerous pairing, and the reason this class throws at all: balances answer, positions do not.
     * Reported as zeros it reads as collateral with no hedge, which the engine unwinds — pulling
     * collateral out from under a short that is still open.
     */
    @Test
    fun `a failed positions read throws rather than reporting a hedged coin as unhedged`() {
        val failure =
            assertThrows(IllegalStateException::class.java) {
                reader(failing = mapOf("/intx/positions" to 500)).read(listOf("AERO"))
            }

        assertTrue(failure.message.orEmpty().contains("INTX positions"), failure.message)
    }

    @Test
    fun `a failed balances read throws rather than reporting posted collateral as absent`() {
        val failure =
            assertThrows(IllegalStateException::class.java) {
                reader(failing = mapOf("/intx/balances" to 503)).read(listOf("AERO"))
            }

        assertTrue(failure.message.orEmpty().contains("INTX balances"), failure.message)
    }

    /**
     * A spot read that fails quietly is the double-buy path: the coin looks unbought, and an `OPENING`
     * position buys a second one.
     */
    @Test
    fun `a failed spot read throws rather than reporting a bought coin as never bought`() {
        val failure =
            assertThrows(IllegalStateException::class.java) {
                reader(failing = mapOf("/brokerage/accounts" to 500)).read(listOf("AERO"))
            }

        assertTrue(failure.message.orEmpty().contains("spot balances"), failure.message)
    }

    // -----------------------------------------------------------------------------------------
    // Empty is a real answer; unreadable is not
    // -----------------------------------------------------------------------------------------

    @Test
    fun `no open positions is data, and reads as a missing hedge`() {
        val holding = requireNotNull(reader(positions = NO_POSITIONS).read(listOf("AERO"))["AERO"])

        // A delisting force-closes the perp and looks exactly like this. Unwinding is the right response,
        // which is precisely why an unreadable answer must not be allowed to imitate it.
        assertEquals(0.0, holding.shortUnits)
        assertEquals(CarryPhase.COLLATERAL_POSTED, holding.phase(dustUnits = 0.0))
    }

    @Test
    fun `a position whose size field is unrecognised throws instead of reading as no hedge`() {
        val failure =
            assertThrows(IllegalStateException::class.java) {
                reader(positions = UNKNOWN_SIZE_FIELD).read(listOf("AERO"))
            }

        assertTrue(failure.message.orEmpty().contains("AERO-PERP-INTX"), failure.message)
    }

    @Test
    fun `a response missing its top-level node is schema drift, not an empty account`() {
        val failure =
            assertThrows(IllegalStateException::class.java) {
                reader(balances = """{"unexpected":[]}""").read(listOf("AERO"))
            }

        assertTrue(failure.message.orEmpty().contains("schema changed"), failure.message)
    }

    private companion object {
        const val PORTFOLIO = "11111111-1111-1111-1111-111111111111"

        const val SPOT_ACCOUNTS = """
            {"accounts":[
              {"uuid":"a1","currency":"USDC","available_balance":{"value":"120.5","currency":"USDC"},
               "platform":"ACCOUNT_PLATFORM_CONSUMER"}
            ]}
        """

        const val INTX_BALANCES = """
            {"portfolio_balances":[
              {"balances":[
                {"asset":{"asset_name":"AERO"},"quantity":"12.34","hold":"0.5","transfer_hold":"0.25"}
              ]}
            ]}
        """

        const val INTX_POSITIONS = """
            {"positions":[{"symbol":"AERO-PERP-INTX","net_size":"12.34"}]}
        """

        const val NO_POSITIONS = """{"positions":[]}"""

        const val UNKNOWN_SIZE_FIELD = """
            {"positions":[{"symbol":"AERO-PERP-INTX","contracts_open":"12.34"}]}
        """
    }
}
