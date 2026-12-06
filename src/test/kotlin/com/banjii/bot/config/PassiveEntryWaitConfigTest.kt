package com.banjii.bot.config

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * `FPE_WAIT` is the only gate on passive entry: minutes to rest an entry order, where zero means the
 * market-order path every entry has used to date.
 *
 * One integer rather than an enabled flag plus a duration, because a timeout of zero already means
 * disabled and this system carries 84 environment variables per Lambda against a 4KB ceiling. The
 * default matters more than usual — the variable is absent from four of five Lambdas by design, so
 * "absent" is the production configuration, not an edge case.
 *
 * Scheduled for deletion once the experiment concludes; see `plans/passive-entry-execution-v1.md`.
 *
 * Rejection messages are asserted on the *root cause*: `ConfigLoader` wraps every failure in a flat
 * "Invalid environment configuration.", so the specific reason only survives on the cause chain.
 */
class PassiveEntryWaitConfigTest {
    @Test
    fun `absent means market orders, which is how every Lambda runs today`() {
        assertThat(load().passiveEntryWaitMinutes).isEqualTo(0)
    }

    @Test
    fun `zero means market orders, so the flag can be disabled without being removed`() {
        assertThat(load("FPE_WAIT" to "0").passiveEntryWaitMinutes).isEqualTo(0)
    }

    @Test
    fun `blank is treated as absent rather than as a parse failure`() {
        assertThat(load("FPE_WAIT" to "  ").passiveEntryWaitMinutes).isEqualTo(0)
    }

    @Test
    fun `a wait in minutes is carried through to execution config`() {
        val config = load("FPE_WAIT" to "30")

        assertThat(config.passiveEntryWaitMinutes).isEqualTo(30)
        assertThat(config.executionConfig().passiveEntryWaitMinutes).isEqualTo(30)
    }

    /**
     * A garbled value must not fall back to a default. With one variable controlling the whole
     * experiment, a silent default would make the run a coin toss nobody could see in the logs.
     */
    @Test
    fun `a non-numeric value fails loudly instead of defaulting`() {
        assertThatThrownBy { load("FPE_WAIT" to "thirty") }
            .hasRootCauseMessage(
                "FPE_WAIT='thirty' is not a whole number of minutes.",
            )
    }

    @Test
    fun `a negative value is refused and points at the disable path`() {
        assertThatThrownBy { load("FPE_WAIT" to "-5") }
            .hasRootCauseMessage(
                "FPE_WAIT='-5' must not be negative. Use 0 to submit market orders.",
            )
    }

    @Test
    fun `a wait beyond the ceiling is refused as a typo`() {
        assertThatThrownBy { load("FPE_WAIT" to "1440") }
            .rootCause()
            .hasMessageContaining("240-minute ceiling")
    }

    @Test
    fun `the ceiling itself is allowed`() {
        assertThat(load("FPE_WAIT" to "240").passiveEntryWaitMinutes).isEqualTo(240)
    }

    private fun load(vararg overrides: Pair<String, String>): AppConfig =
        ConfigLoader(
            configFile = Path.of("unused-config.json"),
            environmentProvider = { baseEnvironment() + overrides.toMap() },
        ).load()

    private fun baseEnvironment(): Map<String, String> =
        mapOf(
            "SYMBOL" to "BTCEUR",
            "INTERVAL" to "15m",
            "CANDLE_LIMIT" to "100",
            "VOLATILITY_THRESHOLD_PERCENT" to "3.0",
            "TRADE_ALLOCATION_PERCENT" to "20.0",
            "INITIAL_EUR_BALANCE" to "1000.0",
            "PERSISTENCE_MODE" to "LOCAL",
            "MAX_BTC_EXPOSURE_PERCENT" to "50.0",
            "BUY_COOLDOWN_MINUTES" to "60",
        )
}
