package com.banjii.bot.carry.execution

import com.banjii.bot.carry.CarryPhase
import com.banjii.bot.carry.config.CarryConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CarryDustThresholdTest {
    private val logged = mutableListOf<String>()
    private val config = CarryConfig.fromEnvironment(mapOf(CarryConfig.DUST_USD to "2")::get)

    private fun threshold(prices: Map<String, Double>) = CarryDustThreshold(config, { prices[it] }, logged::add)

    @Test
    fun `the cash threshold becomes a unit count at the coin's price`() {
        val units = threshold(mapOf("AERO" to 0.40)).unitsFor("AERO")
        assertEquals(5.0, units, 1e-9, "$2 of a $0.40 coin is 5 units")
    }

    @Test
    fun `a coin with no price treats every residue as a real holding`() {
        // Zero units is the safe direction: it over-reports holdings rather than declaring a coin gone
        // that is still owned, which would leave it unhedged and unwatched.
        assertEquals(0.0, threshold(emptyMap()).unitsFor("AERO"))
        assertTrue(logged.single().contains("AERO"))
    }

    @Test
    fun `a nonsense price is treated as no price rather than dividing by it`() {
        listOf(0.0, -1.0).forEach { price ->
            assertEquals(0.0, threshold(mapOf("AERO" to price)).unitsFor("AERO"))
        }
    }

    @Test
    fun `a price lookup that throws does not take the invocation down`() {
        val exploding = CarryDustThreshold(config, { error("venue down") }, logged::add)
        assertEquals(0.0, exploding.unitsFor("AERO"))
    }

    @Test
    fun `the price is fetched once per coin, not once per question`() {
        var calls = 0
        val counting =
            CarryDustThreshold(config, {
                calls++
                0.40
            }, logged::add)
        repeat(5) { counting.unitsFor("AERO") }
        counting.unitsFor("OP")
        assertEquals(2, calls, "one lookup per distinct coin per invocation")
    }

    @Test
    fun `small synthetic residues resolve to flat`() {
        // Synthetic small balances exercise dust classification.
        val dust = threshold(mapOf("EURC" to 1.08, "AERO" to 0.40))
        val eurc = CarryVenueHolding("EURC", spotUnits = 0.012345, 0.0, 0.0, 0.0)
        val aero = CarryVenueHolding("AERO", spotUnits = 0.0000000012345678, 0.0, 0.0, 0.0)

        assertEquals(CarryPhase.FLAT, eurc.phase(dust.unitsFor("EURC")))
        assertEquals(CarryPhase.FLAT, aero.phase(dust.unitsFor("AERO")))
    }

    @Test
    fun `a real position is not mistaken for dust`() {
        val dust = threshold(mapOf("AERO" to 0.40))
        // A fractional transfer amount exercises precision handling.
        val held = CarryVenueHolding("AERO", spotUnits = 0.0, collateralUnits = 12.375, 0.0, 0.0)

        assertEquals(CarryPhase.COLLATERAL_POSTED, held.phase(dust.unitsFor("AERO")))
    }
}
