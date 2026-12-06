package com.banjii.bot.exchange.coinbase

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test

class CoinbaseFundingRateUnitTest {
    @Test
    fun `decimal fraction is scaled to percent per hour`() {
        // Coinbase sends 0.000013, meaning 0.0013% per hour. See plans/funding-rate-unit-fix-v1.md.
        assertThat("0.000013".fundingRateFractionToPercentPerHour()).isCloseTo(0.0013, within(1e-12))
    }

    @Test
    fun `negative funding rates keep their sign`() {
        assertThat("-0.000009".fundingRateFractionToPercentPerHour()).isCloseTo(-0.0009, within(1e-12))
    }

    @Test
    fun `zero stays zero`() {
        assertThat("0".fundingRateFractionToPercentPerHour()).isEqualTo(0.0)
    }

    @Test
    fun `surrounding whitespace and a percent suffix still parse`() {
        assertThat("  0.000013%  ".fundingRateFractionToPercentPerHour()).isCloseTo(0.0013, within(1e-12))
    }

    @Test
    fun `unparseable input returns null so callers choose their own failure mode`() {
        assertThat("".fundingRateFractionToPercentPerHour()).isNull()
        assertThat("n/a".fundingRateFractionToPercentPerHour()).isNull()
    }

    @Test
    fun `observed rates annualise to plausible perp funding`() {
        // The sanity check that identified the bug: read as a fraction the mean rate annualises to
        // ~3%, which is a plausible perp funding rate. Read as an already-percent value it would
        // annualise to ~0.03%, which is not.
        val annualised = "0.0000035".fundingRateFractionToPercentPerHour()!! * 24 * 365

        assertThat(annualised).isBetween(2.0, 4.0)
    }
}
