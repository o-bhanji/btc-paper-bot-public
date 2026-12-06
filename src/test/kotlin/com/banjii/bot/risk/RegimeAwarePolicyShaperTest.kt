package com.banjii.bot.risk

import com.banjii.bot.model.MarketRegime
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset
import org.junit.jupiter.api.Test

class RegimeAwarePolicyShaperTest {
    private val shaper = RegimeAwarePolicyShaper()
    private val config = RegimeAwarePolicyConfig()

    @Test
    fun `uses fast attack when pressure increases`() {
        val context =
            PolicyContext(
                regime = MarketRegime.HIGH_VOLATILITY,
                volatilityPercent = 8.0,
                sma20PremiumPercent = 5.0,
                trendUpStreak = 0,
                recentRejectedSellCount = 4,
            )

        val (_, trace, state) = shaper.shape(context, config, PolicyState(effectivePressure = 0.2))

        assertThat(trace.usedFastAttack).isTrue()
        assertThat(trace.effectivePressure).isEqualTo(trace.rawPressure)
        assertThat(state.effectivePressure).isEqualTo(trace.effectivePressure)
    }

    @Test
    fun `uses slow release when pressure decreases`() {
        val context =
            PolicyContext(
                regime = MarketRegime.RANGE,
                volatilityPercent = 0.5,
                sma20PremiumPercent = 0.1,
                trendUpStreak = 20,
                recentRejectedSellCount = 0,
            )

        val (_, trace, state) = shaper.shape(context, config, PolicyState(effectivePressure = 0.8))

        assertThat(trace.usedFastAttack).isFalse()
        assertThat(trace.effectivePressure).isCloseTo(0.72, Offset.offset(1e-9))
        assertThat(state.effectivePressure).isCloseTo(0.72, Offset.offset(1e-9))
    }

    @Test
    fun `adjustments tighten with higher pressure`() {
        val lowContext =
            PolicyContext(
                regime = MarketRegime.RANGE,
                volatilityPercent = 0.5,
                sma20PremiumPercent = 0.1,
                trendUpStreak = 10,
                recentRejectedSellCount = 0,
            )
        val highContext =
            PolicyContext(
                regime = MarketRegime.HIGH_VOLATILITY,
                volatilityPercent = 8.0,
                sma20PremiumPercent = 6.0,
                trendUpStreak = 0,
                recentRejectedSellCount = 4,
            )

        val (lowAdjustments, _, _) = shaper.shape(lowContext, config, PolicyState())
        val (highAdjustments, _, _) = shaper.shape(highContext, config, PolicyState())

        assertThat(highAdjustments.exposureCapMultiplier)
            .isLessThan(lowAdjustments.exposureCapMultiplier)
        assertThat(highAdjustments.sellCooldownMultiplier)
            .isGreaterThan(lowAdjustments.sellCooldownMultiplier)
        assertThat(highAdjustments.buyCooldownMultiplier)
            .isGreaterThan(lowAdjustments.buyCooldownMultiplier)
        assertThat(highAdjustments.trendStabilityMinScoreOffset)
            .isGreaterThan(lowAdjustments.trendStabilityMinScoreOffset)
    }
}
