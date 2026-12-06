package com.banjii.bot.config

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path

class ConfigLoaderValidationTest {
    @Test
    fun `live mode is no longer supported`() {
        val environment =
            baseEnvironment() +
                mapOf(
                    "EXECUTION_MODE" to "LIVE",
                )

        val exception =
            assertThrows<IllegalStateException> {
                newLoader(environment).load()
            }

        assertThat(exception.message).contains("EXECUTION_MODE='LIVE'")
    }

    @Test
    fun `paper mode does not require exchange credentials`() {
        val environment =
            baseEnvironment() +
                mapOf(
                    "EXECUTION_MODE" to "PAPER",
                )

        assertThatCode { newLoader(environment).load() }.doesNotThrowAnyException()
    }

    private fun newLoader(environment: Map<String, String>): ConfigLoader =
        ConfigLoader(
            configFile = Path.of("config-does-not-matter.json"),
            configProfilesDir = Path.of("config/profiles"),
            environmentProvider = { environment },
        )

    private fun baseEnvironment(): Map<String, String> =
        mapOf(
            "SYMBOL" to "BTCEUR",
            "INTERVAL" to "15m",
            "CANDLE_LIMIT" to "100",
            "VOLATILITY_THRESHOLD_PERCENT" to "3.0",
            "TRADE_ALLOCATION_PERCENT" to "20.0",
            "INITIAL_EUR_BALANCE" to "1000.0",
            "PERSISTENCE_MODE" to "DYNAMODB",
            "MAX_BTC_EXPOSURE_PERCENT" to "50.0",
            "BUY_COOLDOWN_MINUTES" to "60",
        )
}
