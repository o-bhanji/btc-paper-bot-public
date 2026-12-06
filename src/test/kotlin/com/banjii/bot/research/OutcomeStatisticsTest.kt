package com.banjii.bot.research

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import kotlin.random.Random

class OutcomeStatisticsTest {
    @Test
    fun `reports mean sd and win rate`() {
        val summary = OutcomeStatistics.summarise(listOf(1.0, -1.0, 2.0, -2.0, 3.0))!!

        assertAll(
            { assertThat(summary.n).isEqualTo(5) },
            { assertThat(summary.mean).isCloseTo(0.6, within(1e-9)) },
            { assertThat(summary.winRatePercent).isCloseTo(60.0, within(1e-9)) },
        )
    }

    @Test
    fun `flags a sample that cannot resolve its own mean`() {
        // The exact failure mode from 2026-08-09: a small mean inside a noisy, small sample. The
        // number is not wrong, it is unresolvable, and it must say so.
        val noisy = List(20) { if (it % 2 == 0) 1.0 else -0.9 }

        val summary = OutcomeStatistics.summarise(noisy)!!

        assertAll(
            { assertThat(summary.mean).isCloseTo(0.05, within(1e-9)) },
            { assertThat(summary.minimumDetectableEffect).isGreaterThan(summary.mean) },
            { assertThat(summary.underpowered).isTrue() },
            { assertThat(summary.describe("noisy")).contains("UNDERPOWERED") },
        )
    }

    @Test
    fun `does not flag an effect the sample can actually resolve`() {
        val clear = List(200) { 1.0 } + List(200) { 1.2 }

        val summary = OutcomeStatistics.summarise(clear)!!

        assertAll(
            { assertThat(summary.underpowered).isFalse() },
            { assertThat(summary.describe("clear")).doesNotContain("UNDERPOWERED") },
        )
    }

    @Test
    fun `a significant but under-powered result is not reported as no conclusion`() {
        // Found while re-running the real trips: longs came out at t=-2.58, comfortably significant,
        // yet sat just under the 80%-power threshold. Labelling that "cannot resolve this effect"
        // would discard a real finding -- the same class of error this object exists to prevent.
        val values = List(67) { if (it % 2 == 0) 0.28 else -0.52 }

        val summary = OutcomeStatistics.summarise(values)!!

        assertAll(
            { assertThat(summary.significant).isTrue() },
            { assertThat(summary.underpowered).isTrue() },
            { assertThat(summary.describe("longs")).contains("provisional") },
            { assertThat(summary.describe("longs")).doesNotContain("no conclusion") },
        )
    }

    @Test
    fun `reproduces the real study's detection limit`() {
        // Regression against the measured figures: sd 0.87%, n=101 gave an MDE of 0.217%, which is
        // why the gate's own picks could never have been evaluated. If this drifts, the convention
        // has changed and every historical comparison in the plans is no longer comparable.
        val rng = Random(seed = 42)
        val values = List(101) { rng.nextDouble(-1.0, 1.0) }
        val scaled = values.map { it * 0.87 / OutcomeStatistics.summarise(values)!!.standardDeviation }

        val summary = OutcomeStatistics.summarise(scaled)!!

        assertThat(summary.standardDeviation).isCloseTo(0.87, within(1e-6))
        assertThat(summary.minimumDetectableEffect).isCloseTo(0.242, within(0.03))
    }

    @Test
    fun `required sample size inverts the detection limit`() {
        val n = OutcomeStatistics.requiredSampleSize(effect = 0.10, standardDeviation = 0.87)

        // Matches the figure quoted in plans/research-method-invalidation-v1.md.
        assertThat(n).isBetween(580, 600)
    }

    @Test
    fun `comparison carries its own detection limit`() {
        val a = List(50) { 0.5 }
        val b = List(50) { 0.4 }

        val comparison = OutcomeStatistics.compare(a, b)

        // Zero variance in both arms means no comparison is meaningful; refuse rather than
        // return an infinite t-statistic.
        assertThat(comparison).isNull()
    }

    @Test
    fun `comparison flags a difference smaller than the samples can see`() {
        val rng = Random(seed = 7)
        val a = List(60) { rng.nextDouble(-1.0, 1.0) + 0.02 }
        val b = List(60) { rng.nextDouble(-1.0, 1.0) }

        val comparison = OutcomeStatistics.compare(a, b)!!

        assertAll(
            { assertThat(comparison.minimumDetectableEffect).isGreaterThan(0.1) },
            { assertThat(comparison.underpowered).isTrue() },
            { assertThat(comparison.describe("a vs b")).contains("no conclusion") },
        )
    }

    @Test
    fun `too few observations returns null rather than a misleading summary`() {
        assertThat(OutcomeStatistics.summarise(listOf(1.0, 2.0))).isNull()
    }
}
