package com.banjii.bot.config

import com.banjii.bot.model.MarketRegime
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Guards the JVM's 255-slot constructor limit on [AppConfig].
 *
 * Kotlin emits a synthetic `$default` constructor taking every property, plus one bitmask int per
 * 32 properties, plus a marker. `Double` and `Long` occupy **two** slots each. [AppConfig] sits a
 * few slots below the ceiling, so adding a single `Double` pushes it over.
 *
 * That failure is invisible to `compileKotlin`. The class compiles and then throws
 * `ClassFormatError: Too many arguments in method signature` at **class load**, which surfaces as a
 * JUnit *discovery* error in whichever unrelated test class happens to touch config first — it
 * reads like a broken test rather than a config defect.
 *
 * This test exists to turn that into an obvious failure with a name attached. It was verified to
 * fail by temporarily padding the constructor before the `regimeAware*` extraction; see
 * `plans/app-config-slot-limit-v1.md`.
 *
 * **If this test fails, do not add the property.** Extract a cluster into a nested settings class
 * first — the plan ranks the candidates by slots freed per file touched.
 */
class AppConfigSlotLimitTest {
    @Test
    fun `AppConfig can be constructed from its defaults`() {
        // Loading the class is the assertion. Invoking the synthetic $default constructor - which
        // is what omitting defaulted arguments does - is what trips the limit.
        val config =
            AppConfig(
                symbol = "BTCEUR",
                interval = "15m",
                candleLimit = 300,
                volatilityThresholdPercent = 3.0,
                tradeAllocationPercent = 10.0,
                initialEurBalance = 1_000.0,
            )

        assertThat(config.symbol).isEqualTo("BTCEUR")
        assertThat(config.volatilityThresholdPercent).isEqualTo(3.0)
    }

    @Test
    fun `riskConfig can be derived without loading errors`() {
        // riskConfig() reads the regimeAware* cluster. Constructing it here means the extraction
        // of that cluster into a nested settings class is covered by a behavioural assertion too.
        val config =
            AppConfig(
                symbol = "ETHEUR",
                interval = "15m",
                candleLimit = 100,
                volatilityThresholdPercent = 3.0,
                tradeAllocationPercent = 10.0,
                initialEurBalance = 1_000.0,
            )

        val risk = config.riskConfig()

        assertThat(risk.volatilityThresholdPercent).isEqualTo(3.0)
    }

    @Test
    fun `nesting the regime-aware cluster preserves the mapping`() {
        // The extraction moved 19 flat properties into RegimeAwareSettings. Nothing outside the
        // config layer reads them - they reach the risk engine through regimeAwarePolicyConfig() -
        // so that mapping is the whole behavioural surface of the refactor.
        val config =
            AppConfig(
                symbol = "SOLEUR",
                interval = "15m",
                candleLimit = 100,
                volatilityThresholdPercent = 3.0,
                tradeAllocationPercent = 10.0,
                initialEurBalance = 1_000.0,
                regimeAware =
                    RegimeAwareSettings(
                        policyEnabled = true,
                        policyLogOnly = false,
                        applyRegimes = "TREND_UP,RANGE",
                        volatilityWeight = 0.42,
                        trendInstabilityAtStreak = 9,
                        maxBuyCooldownIncrease = 2.75,
                    ),
            )

        val policy = config.regimeAwarePolicyConfig()

        assertThat(policy.enabled).isTrue()
        assertThat(policy.logOnly).isFalse()
        assertThat(policy.applyRegimes)
            .containsExactlyInAnyOrder(MarketRegime.TREND_UP, MarketRegime.RANGE)
        assertThat(policy.volatilityWeight).isEqualTo(0.42)
        assertThat(policy.trendInstabilityAtStreak).isEqualTo(9)
        assertThat(policy.maxBuyCooldownIncrease).isEqualTo(2.75)
    }

    @Test
    fun `regime-aware defaults are unchanged by the nesting`() {
        val policy = RegimeAwareSettings()

        assertThat(policy.policyEnabled).isFalse()
        assertThat(policy.policyLogOnly).isTrue()
        assertThat(policy.applyRegimes).isEqualTo("RANGE,HIGH_VOLATILITY")
        assertThat(policy.volatilityWeight).isEqualTo(0.35)
        assertThat(policy.trendInstabilityWeight).isEqualTo(0.25)
        assertThat(policy.smaDislocationWeight).isEqualTo(0.20)
        assertThat(policy.downsideWeight).isEqualTo(0.20)
        assertThat(policy.maxTrendStabilityScoreIncrease).isEqualTo(12.0)
    }
}
