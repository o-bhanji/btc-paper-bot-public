package com.banjii.bot.research

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import kotlin.random.Random

class MarketExposureFitTest {
    private fun expectedPeriods(fit: MarketExposureFit.Fit): Int {
        val ratio = fit.alphaMinimumDetectableEffect / kotlin.math.abs(fit.alpha)
        return Math.ceil(fit.n * ratio * ratio).toInt()
    }

    private val market = listOf(-3.0, -1.5, -0.5, 0.5, 1.0, 2.0, 3.0, -2.0, 0.0, 1.5)

    @Test
    fun `a fixed short is recognised as beta, not skill`() {
        // The failure mode this exists to catch: a strategy that only ever shorts looks brilliant
        // in a falling market. Beta near -1 with no alpha is the signature.
        val returns = market.map { -it }

        val fit = MarketExposureFit.fit(returns, market)!!

        assertAll(
            { assertThat(fit.beta).isCloseTo(-1.0, within(1e-9)) },
            { assertThat(fit.alpha).isCloseTo(0.0, within(1e-9)) },
            { assertThat(fit.rSquared).isCloseTo(1.0, within(1e-9)) },
        )
    }

    @Test
    fun `a market-independent gain is alpha with no beta`() {
        val returns = market.map { 0.5 }

        val fit = MarketExposureFit.fit(returns, market)!!

        assertAll(
            { assertThat(fit.beta).isCloseTo(0.0, within(1e-9)) },
            { assertThat(fit.alpha).isCloseTo(0.5, within(1e-9)) },
        )
    }

    @Test
    fun `alpha is separated from the market move rather than absorbed into it`() {
        // Half-short plus a genuine 0.2% per period. Reading the total return alone would credit
        // all of it to skill in a falling market, and none of it in a rising one.
        val returns = market.map { -0.5 * it + 0.2 }

        val fit = MarketExposureFit.fit(returns, market)!!

        assertAll(
            { assertThat(fit.beta).isCloseTo(-0.5, within(1e-9)) },
            { assertThat(fit.alpha).isCloseTo(0.2, within(1e-9)) },
        )
    }

    @Test
    fun `a noisy alpha is reported as unresolved rather than as a finding`() {
        val rng = Random(seed = 3)
        val returns = market.map { -0.5 * it + rng.nextDouble(-2.0, 2.0) }

        val fit = MarketExposureFit.fit(returns, market)!!

        assertAll(
            { assertThat(fit.alphaUnderpowered).isTrue() },
            { assertThat(fit.describe("noisy")).contains("alpha unresolved") },
        )
    }

    @Test
    fun `it says how many periods would resolve the alpha it found`() {
        // For a slow strategy this is often the real finding: not "no edge" but "not provable yet".
        // Deterministic: a tiny alpha buried in large alternating noise, so it is unambiguously
        // beyond this sample's reach rather than borderline.
        val returns = market.mapIndexed { i, m -> -0.2 * m + 0.05 + if (i % 2 == 0) 3.0 else -3.0 }

        val fit = MarketExposureFit.fit(returns, market)!!
        val needed = fit.periodsNeededForAlpha()!!

        assertAll(
            { assertThat(fit.alphaUnderpowered).isTrue() },
            { assertThat(needed).isGreaterThan(fit.n) },
            // Sample size scales with the square of how far short of the limit the estimate falls.
            { assertThat(needed).isCloseTo(expectedPeriods(fit), within(1)) },
        )
    }

    @Test
    fun `a market that never moved cannot separate exposure from skill`() {
        // With no spread in the regressor any beta is an artefact of the arithmetic. Refuse.
        val flat = List(10) { 0.0 }

        assertThat(MarketExposureFit.fit(List(10) { 1.0 }, flat)).isNull()
    }

    @Test
    fun `too few periods yields nothing`() {
        assertThat(MarketExposureFit.fit(listOf(1.0, 2.0), listOf(0.5, 1.0))).isNull()
    }
}
