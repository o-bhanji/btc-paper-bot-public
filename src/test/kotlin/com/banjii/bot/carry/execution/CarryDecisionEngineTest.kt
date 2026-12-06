package com.banjii.bot.carry.execution

import com.banjii.bot.carry.CarryAction
import com.banjii.bot.carry.CarryIntent
import com.banjii.bot.carry.CarryPhase
import com.banjii.bot.carry.config.CarryConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Every partial state, because the dangerous ones only occur when something fails halfway and are
 * therefore the hardest to reproduce against a live venue.
 */
class CarryDecisionEngineTest {
    private val config = CarryConfig.fromEnvironment(emptyMap<String, String>()::get)
    private val paying = 0.40
    private val notPaying = -0.05

    private fun act(
        phase: CarryPhase,
        intent: CarryIntent?,
        funding: Double = paying,
        openPositions: Int = 0,
    ) = decide("TEST", phase, intent, funding, config, openPositions).action

    @Test
    fun `a flat untracked coin opens only when funding qualifies`() {
        assertEquals(CarryAction.OPEN_BUY_SPOT, act(CarryPhase.FLAT, null, paying))
        assertEquals(CarryAction.NONE, act(CarryPhase.FLAT, null, 0.10))
    }

    @Test
    fun `an untracked venue holding is reported, never silently adopted or unwound`() {
        listOf(
            CarryPhase.SPOT_HELD,
            CarryPhase.COLLATERAL_PENDING,
            CarryPhase.COLLATERAL_POSTED,
            CarryPhase.HEDGED,
        ).forEach { phase ->
            val decision = decide("TEST", phase, null, paying, config, 0)
            assertEquals(CarryAction.NONE, decision.action, "$phase must not act")
            assertTrue(decision.reason.contains("UNMANAGED"), "$phase must be flagged")
        }
    }

    @Test
    fun `opening advances one step from wherever the assets are`() {
        assertEquals(CarryAction.OPEN_BUY_SPOT, act(CarryPhase.FLAT, CarryIntent.OPENING))
        assertEquals(CarryAction.OPEN_TRANSFER_IN, act(CarryPhase.SPOT_HELD, CarryIntent.OPENING))
        assertEquals(CarryAction.OPEN_AWAIT_COLLATERAL, act(CarryPhase.COLLATERAL_PENDING, CarryIntent.OPENING))
        assertEquals(CarryAction.OPEN_SHORT_PERP, act(CarryPhase.COLLATERAL_POSTED, CarryIntent.OPENING))
        assertEquals(CarryAction.NONE, act(CarryPhase.HEDGED, CarryIntent.OPENING))
    }

    @Test
    fun `the short is withheld until collateral is observed, not merely sent`() {
        // The whole reason COLLATERAL_PENDING exists: a 200 from transfer means accepted, not posted.
        assertNotEquals(CarryAction.OPEN_SHORT_PERP, act(CarryPhase.COLLATERAL_PENDING, CarryIntent.OPENING))
    }

    @Test
    fun `a half-built entry is abandoned when the funding reason evaporates`() {
        assertEquals(CarryAction.CLOSE_SELL_SPOT, act(CarryPhase.SPOT_HELD, CarryIntent.OPENING, notPaying))
        assertEquals(CarryAction.CLOSE_TRANSFER_OUT, act(CarryPhase.COLLATERAL_POSTED, CarryIntent.OPENING, notPaying))
    }

    @Test
    fun `a hedged position holds while funding pays and unwinds when it stops`() {
        assertEquals(CarryAction.NONE, act(CarryPhase.HEDGED, CarryIntent.HOLDING, paying))
        assertEquals(CarryAction.CLOSE_PERP, act(CarryPhase.HEDGED, CarryIntent.HOLDING, notPaying))
    }

    @Test
    fun `a vanished hedge unwinds rather than re-shorting`() {
        // A delisting force-closes the perp and leaves the coin. Rebuilding the short would rebuild a
        // position the venue may have removed deliberately.
        val decision = decide("TEST", CarryPhase.COLLATERAL_POSTED, CarryIntent.HOLDING, paying, config, 0)
        assertEquals(CarryAction.CLOSE_TRANSFER_OUT, decision.action)
        assertTrue(decision.reason.contains("hedge missing"))
    }

    @Test
    fun `closing unwinds in the only order the venue permits`() {
        assertEquals(CarryAction.CLOSE_PERP, act(CarryPhase.HEDGED, CarryIntent.CLOSING))
        assertEquals(CarryAction.CLOSE_TRANSFER_OUT, act(CarryPhase.COLLATERAL_POSTED, CarryIntent.CLOSING))
        assertEquals(CarryAction.CLOSE_SELL_SPOT, act(CarryPhase.SPOT_HELD, CarryIntent.CLOSING))
        assertEquals(CarryAction.NONE, act(CarryPhase.FLAT, CarryIntent.CLOSING))
    }

    @Test
    fun `closing keeps closing even when funding recovers`() {
        assertEquals(CarryAction.CLOSE_PERP, act(CarryPhase.HEDGED, CarryIntent.CLOSING, 0.99))
    }

    @Test
    fun `an in-flight transfer is waited out rather than unwound mid-move`() {
        assertEquals(CarryAction.OPEN_AWAIT_COLLATERAL, act(CarryPhase.COLLATERAL_PENDING, CarryIntent.CLOSING))
    }

    @Test
    fun `no tracked position is ever abandoned mid-sequence`() {
        // NONE while assets sit half-moved would strand them until someone noticed.
        val exposed = listOf(CarryPhase.SPOT_HELD, CarryPhase.COLLATERAL_PENDING, CarryPhase.COLLATERAL_POSTED)
        listOf(CarryIntent.OPENING, CarryIntent.HOLDING, CarryIntent.CLOSING).forEach { intent ->
            exposed.forEach { phase ->
                listOf(paying, notPaying).forEach { funding ->
                    assertNotEquals(
                        CarryAction.NONE,
                        act(phase, intent, funding),
                        "$intent at $phase with funding $funding must act",
                    )
                }
            }
        }
    }

    @Test
    fun `the position cap blocks entry but never an unwind`() {
        assertEquals(CarryAction.NONE, act(CarryPhase.FLAT, null, paying, openPositions = 3))
        assertEquals(CarryAction.CLOSE_PERP, act(CarryPhase.HEDGED, CarryIntent.HOLDING, notPaying, openPositions = 9))
    }
}
