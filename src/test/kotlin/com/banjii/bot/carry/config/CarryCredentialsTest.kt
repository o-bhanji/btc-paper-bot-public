package com.banjii.bot.carry.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CarryCredentialsTest {
    private val complete =
        mapOf(
            CarryCredentials.PRIMARY_KEY to "primary-key",
            CarryCredentials.PRIMARY_SECRET to "-----BEGIN EC PRIVATE KEY-----primary-----END EC PRIVATE KEY-----",
            CarryCredentials.PERPETUALS_KEY to "perps-key",
            CarryCredentials.PERPETUALS_SECRET to "-----BEGIN EC PRIVATE KEY-----perps-----END EC PRIVATE KEY-----",
        )

    @Test
    fun `both portfolios' credentials are read`() {
        val credentials = CarryCredentials.fromEnvironment(complete::get)
        assertEquals("primary-key", credentials.primaryApiKey)
        assertEquals("perps-key", credentials.perpetualsApiKey)
    }

    @Test
    fun `a missing credential names which one without printing it`() {
        complete.keys.forEach { missing ->
            val error =
                assertThrows<IllegalStateException> {
                    CarryCredentials.fromEnvironment((complete - missing)::get)
                }
            assertEquals("Missing required environment variable: $missing", error.message)
        }
    }

    @Test
    fun `a blank credential is treated as missing rather than used`() {
        val blanked = complete + (CarryCredentials.PRIMARY_SECRET to "   ")
        assertThrows<IllegalStateException> { CarryCredentials.fromEnvironment(blanked::get) }
    }

    @Test
    fun `toString never leaks a secret`() {
        val printed = CarryCredentials.fromEnvironment(complete::get).toString()
        assertFalse(printed.contains("BEGIN"), "a PEM must never reach a log line")
        assertFalse(printed.contains("primary-key"))
        assertFalse(printed.contains("perps-key"))
    }

    @Test
    fun `config describe carries no credential fields`() {
        // The two types are separate precisely so this stays true as fields are added to config.
        val described = CarryConfig.fromEnvironment(complete::get).describe()
        assertFalse(described.contains("BEGIN"))
        assertFalse(described.contains("key", ignoreCase = true))
    }
}
