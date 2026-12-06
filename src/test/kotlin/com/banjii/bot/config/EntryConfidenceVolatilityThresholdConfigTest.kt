package com.banjii.bot.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * The scorer-only volatility threshold is deliberately a *separate* config value from
 * `VOLATILITY_THRESHOLD_PERCENT`, which also drives `RegimeDetector` and therefore position sizing,
 * runner protection and trailing enablement. These tests pin both halves of that contract: it
 * defaults to the regime value so introducing it changed nothing, and it moves independently once
 * set.
 *
 * Lives in its own class rather than `ConfigLoaderTest`, which is already at detekt's `LargeClass`
 * threshold. See `plans/entry-confidence-volatility-rescale-v1.md`.
 */
class EntryConfidenceVolatilityThresholdConfigTest {
    @Test
    fun `defaults to the regime threshold so the seam ships behaviour-neutral`() {
        val config = load()

        assertThat(config.entryConfidenceVolatilityThresholdPercent)
            .isEqualTo(config.volatilityThresholdPercent)
        assertThat(config.entryConfidenceVolatilityThresholdPercent).isEqualTo(3.0)
    }

    @Test
    fun `moves independently of the regime threshold once set`() {
        val config = load("ENTRY_CONFIDENCE_VOLATILITY_THRESHOLD_PERCENT" to "1.0")

        assertThat(config.entryConfidenceVolatilityThresholdPercent).isEqualTo(1.0)
        assertThat(config.volatilityThresholdPercent).isEqualTo(3.0)
    }

    @Test
    fun `retuning the regime threshold does not drag the scorer with it`() {
        // The inverse guard: someone tuning regime sensitivity must not silently move the scorer.
        val config = load("VOLATILITY_THRESHOLD_PERCENT" to "5.0")

        assertThat(config.volatilityThresholdPercent).isEqualTo(5.0)
        assertThat(config.entryConfidenceVolatilityThresholdPercent).isEqualTo(3.0)
    }

    @Test
    fun `the short EC_VOL_T alias is honoured`() {
        // SOL and the guardian sit within ~20 bytes of Lambda's 4KB environment limit, so the long
        // name cannot be set on them at all. Same alias pattern as EC_V2_GATE / EC_V2_MIN.
        val config = load("EC_VOL_T" to "1.0")

        assertThat(config.entryConfidenceVolatilityThresholdPercent).isEqualTo(1.0)
        assertThat(config.volatilityThresholdPercent).isEqualTo(3.0)
    }

    @Test
    fun `the long name wins over the short alias when both are set`() {
        val config =
            load(
                "EC_VOL_T" to "1.0",
                "ENTRY_CONFIDENCE_VOLATILITY_THRESHOLD_PERCENT" to "2.0",
            )

        assertThat(config.entryConfidenceVolatilityThresholdPercent).isEqualTo(2.0)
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
