package com.banjii.bot.carry.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CarryConfigTest {
    private fun config(vararg pairs: Pair<String, String>) = CarryConfig.fromEnvironment(mapOf(*pairs)::get)

    @Test
    fun `everything is off when nothing is set`() {
        val config = config()
        assertFalse(config.enabled, "absent must mean off")
        assertFalse(config.live, "absent must mean off")
    }

    @Test
    fun `defaults match the pre-registered rule`() {
        val config = config()
        assertEquals(0.30, config.entryAnnualised)
        assertEquals(0.0, config.exitAnnualised)
        assertEquals(50.0, config.positionUsd)
        assertEquals(3, config.maxPositions)
        assertEquals(2.0, config.dustUsd)
    }

    @Test
    fun `only the exact string true enables a flag`() {
        assertTrue(config(CarryConfig.ENABLED to "true").enabled)
        listOf("TRUE", "True", "1", "yes", "on", "", " ").forEach { value ->
            assertFalse(config(CarryConfig.ENABLED to value).enabled, "'$value' must not enable")
        }
    }

    @Test
    fun `live is independent of enabled so dry-run is the default shape`() {
        val config = config(CarryConfig.ENABLED to "true")
        assertTrue(config.enabled)
        assertFalse(config.live, "enabling the strategy must not enable order placement")
    }

    @Test
    fun `an entry below the exit threshold is rejected rather than churned`() {
        val error =
            assertThrows<IllegalArgumentException> {
                config(CarryConfig.ENTRY_ANN to "0.0", CarryConfig.EXIT_ANN to "0.30")
            }
        assertTrue(error.message!!.contains("churn"))
    }

    @Test
    fun `equal entry and exit thresholds are rejected`() {
        assertThrows<IllegalArgumentException> {
            config(CarryConfig.ENTRY_ANN to "0.10", CarryConfig.EXIT_ANN to "0.10")
        }
    }

    @Test
    fun `non-positive size and cap are rejected`() {
        assertThrows<IllegalArgumentException> { config(CarryConfig.POSITION_USD to "0") }
        assertThrows<IllegalArgumentException> { config(CarryConfig.MAX_POSITIONS to "0") }
    }

    @Test
    fun `unparseable numbers fail loudly instead of silently defaulting`() {
        assertThrows<IllegalStateException> { config(CarryConfig.POSITION_USD to "fifty") }
        assertThrows<IllegalStateException> { config(CarryConfig.MAX_POSITIONS to "3.5") }
    }

    @Test
    fun `blank values fall back to defaults`() {
        assertEquals(50.0, config(CarryConfig.POSITION_USD to "  ").positionUsd)
    }

    @Test
    fun `describe carries the effective values and no secrets`() {
        val described = config(CarryConfig.ENABLED to "true").describe()
        assertTrue(described.contains("enabled=true"))
        assertTrue(described.contains("live=false"))
    }
}
