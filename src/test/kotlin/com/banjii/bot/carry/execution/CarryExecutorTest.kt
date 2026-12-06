package com.banjii.bot.carry.execution

import com.banjii.bot.carry.CarryAction
import com.banjii.bot.carry.CarryDecision
import com.banjii.bot.carry.CarryIntent
import com.banjii.bot.carry.CarryPhase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CarryExecutorTest {
    private val gateway = RecordingGateway()
    private val executor = CarryExecutor(gateway, positionUsd = 50.0)

    private fun decision(action: CarryAction) =
        CarryDecision(
            asset = ASSET,
            action = action,
            phase = CarryPhase.FLAT,
            intent = CarryIntent.OPENING,
            signalAnnualised = 0.40,
            reason = "test",
        )

    private fun holding(
        spot: Double = 0.0,
        collateral: Double = 0.0,
        held: Double = 0.0,
        short: Double = 0.0,
    ) = CarryVenueHolding(ASSET, spotUnits = spot, collateralUnits = collateral, heldUnits = held, shortUnits = short)

    // -----------------------------------------------------------------------------------------
    // The happy path, leg by leg
    // -----------------------------------------------------------------------------------------

    @Test
    fun `buying spot is sized in dollars from config, not from the holding`() {
        val result = executor.execute(decision(CarryAction.OPEN_BUY_SPOT), holding())

        assertTrue(result.performed)
        assertEquals(listOf("buySpot $ASSET 50.0"), gateway.calls)
        assertEquals(null, result.units, "a quote-sized buy has no unit count until the balance is read")
    }

    @Test
    fun `transferring in moves the free spot units`() {
        val result = executor.execute(decision(CarryAction.OPEN_TRANSFER_IN), holding(spot = 12.5))

        assertTrue(result.performed)
        assertEquals(listOf("transferToPerp $ASSET 12.5"), gateway.calls)
        assertEquals(12.5, result.units)
    }

    @Test
    fun `shorting is sized from posted collateral, not from the spot balance`() {
        val result = executor.execute(decision(CarryAction.OPEN_SHORT_PERP), holding(spot = 99.0, collateral = 12.5))

        assertTrue(result.performed)
        assertEquals(listOf("shortPerp $ASSET 12.5"), gateway.calls)
    }

    @Test
    fun `closing the perp needs no size because it is reduce-only`() {
        val result = executor.execute(decision(CarryAction.CLOSE_PERP), holding(collateral = 12.5, short = 12.5))

        assertTrue(result.performed)
        assertEquals(listOf("closePerp $ASSET"), gateway.calls)
        assertEquals(12.5, result.units)
    }

    @Test
    fun `transferring out moves the collateral back`() {
        executor.execute(decision(CarryAction.CLOSE_TRANSFER_OUT), holding(collateral = 12.5))

        assertEquals(listOf("transferToSpot $ASSET 12.5"), gateway.calls)
    }

    @Test
    fun `selling spot sells the free units`() {
        executor.execute(decision(CarryAction.CLOSE_SELL_SPOT), holding(spot = 12.5))

        assertEquals(listOf("sellSpot $ASSET 12.5"), gateway.calls)
    }

    @Test
    fun `aborting a half-built entry sells the coin back`() {
        executor.execute(decision(CarryAction.ABORT_ENTRY), holding(spot = 12.5))

        assertEquals(listOf("sellSpot $ASSET 12.5"), gateway.calls)
    }

    // -----------------------------------------------------------------------------------------
    // Held units — the accounting that stops a venue rejection
    // -----------------------------------------------------------------------------------------

    @Test
    fun `held units are excluded from what can be moved`() {
        executor.execute(decision(CarryAction.OPEN_TRANSFER_IN), holding(spot = 12.5, held = 2.5))

        assertEquals(listOf("transferToPerp $ASSET 10.0"), gateway.calls)
    }

    @Test
    fun `a balance entirely held is not touched at all`() {
        val result = executor.execute(decision(CarryAction.CLOSE_SELL_SPOT), holding(spot = 12.5, held = 12.5))

        assertTrue(result.performed, "nothing to do is not a failure")
        assertTrue(gateway.calls.isEmpty(), "sizing zero units would be rejected by the venue")
    }

    // -----------------------------------------------------------------------------------------
    // Missing prerequisites — a leg whose input is not there
    // -----------------------------------------------------------------------------------------

    @Test
    fun `shorting without posted collateral does nothing rather than shorting naked`() {
        val result = executor.execute(decision(CarryAction.OPEN_SHORT_PERP), holding(spot = 12.5))

        assertTrue(gateway.calls.isEmpty(), "an unhedged short is the one thing this must never do")
        assertTrue(result.performed)
        assertTrue(result.detail.contains("no collateral"))
    }

    @Test
    fun `closing a perp that is not open does nothing`() {
        executor.execute(decision(CarryAction.CLOSE_PERP), holding(collateral = 12.5))

        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `waiting for collateral is deliberately idle, not a failure`() {
        val result = executor.execute(decision(CarryAction.OPEN_AWAIT_COLLATERAL), holding(spot = 12.5))

        assertTrue(result.performed)
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `NONE touches the venue not at all`() {
        val result = executor.execute(decision(CarryAction.NONE), holding(collateral = 12.5, short = 12.5))

        assertTrue(result.performed)
        assertTrue(gateway.calls.isEmpty())
    }

    // -----------------------------------------------------------------------------------------
    // Failure is data, never an exception
    // -----------------------------------------------------------------------------------------

    @Test
    fun `a venue rejection is reported, not thrown`() {
        gateway.failWith = IllegalStateException("insufficient funds")

        val result = executor.execute(decision(CarryAction.OPEN_BUY_SPOT), holding())

        assertFalse(result.performed)
        assertEquals("insufficient funds", result.detail)
    }

    @Test
    fun `a failure carries no units, so nothing downstream can size from it`() {
        gateway.failWith = RuntimeException("timeout")

        val result = executor.execute(decision(CarryAction.OPEN_TRANSFER_IN), holding(spot = 12.5))

        assertFalse(result.performed)
        assertEquals(null, result.units)
    }

    @Test
    fun `a failure on one leg leaves the venue untouched by any other`() {
        gateway.failWith = RuntimeException("venue down")

        executor.execute(decision(CarryAction.CLOSE_PERP), holding(collateral = 12.5, short = 12.5))

        assertEquals(listOf("closePerp $ASSET"), gateway.calls, "exactly one leg is attempted per call")
    }

    private companion object {
        const val ASSET = "AERO"
    }
}

/** Records what it was asked to do, and fails on command. */
private class RecordingGateway : CarryVenueGateway {
    val calls = mutableListOf<String>()
    var failWith: Throwable? = null

    private fun record(call: String) {
        calls += call
        failWith?.let { throw it }
    }

    override fun buySpot(
        asset: String,
        quoteUsd: Double,
    ) = record("buySpot $asset $quoteUsd")

    override fun transferToPerp(
        asset: String,
        units: Double,
    ) = record("transferToPerp $asset $units")

    override fun shortPerp(
        asset: String,
        units: Double,
    ) = record("shortPerp $asset $units")

    override fun closePerp(asset: String) = record("closePerp $asset")

    override fun transferToSpot(
        asset: String,
        units: Double,
    ) = record("transferToSpot $asset $units")

    override fun sellSpot(
        asset: String,
        units: Double,
    ) = record("sellSpot $asset $units")
}
