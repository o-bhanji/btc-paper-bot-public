package com.banjii.bot.regime

import com.banjii.bot.model.Candle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal

/**
 * The defect this classifier exists to fix is that the deployed detector labels a market by its distance
 * from a five-hour mean, so a market can decline for weeks and never leave `RANGE`. These tests are
 * therefore mostly about **persistence**: drift alone must not be enough, and a long steady move must be
 * recognised however small each step is.
 */
class TrendClassifierTest {
    private val classifier = TrendClassifier(lookbackCandles = LOOKBACK)

    @Test
    fun `a slow steady decline is a downtrend, which is the case the deployed detector misses`() {
        // Never more than 0.1% from its own short mean at any point, yet down 9% over the window.
        val reading = requireNotNull(classifier.classify(series(start = 100.0) { it * 0.999 }))

        assertEquals(TrendState.DOWN, reading.state)
        assertTrue(reading.driftPercent < -1.0, "drift was ${reading.driftPercent}")
        assertTrue(reading.efficiency > 0.9, "a monotonic move is near-perfectly efficient")
    }

    @Test
    fun `a steady climb is an uptrend`() {
        val reading = requireNotNull(classifier.classify(series(start = 100.0) { it * 1.001 }))

        assertEquals(TrendState.UP, reading.state)
        assertTrue(reading.driftPercent > 1.0)
    }

    /**
     * The whole reason efficiency is measured. This series ends well above where it started, so drift
     * alone would call it a trend — but it got there by thrashing, and buying that as a trend is exactly
     * the mistake a drift-only rule makes.
     */
    @Test
    fun `a market that ends higher after thrashing is flat, because drift alone is not a trend`() {
        var up = true
        val reading =
            requireNotNull(
                classifier.classify(
                    series(start = 100.0) { previous ->
                        // 1.05 x 0.96 = 1.008, so each pair nets upward while travelling 9% to do it.
                        up = !up
                        if (up) previous * 1.05 else previous * 0.96
                    },
                ),
            )

        assertTrue(reading.driftPercent > 1.0, "the series really does end up: ${reading.driftPercent}")
        assertTrue(reading.efficiency < 0.25, "efficiency was ${reading.efficiency}")
        assertEquals(TrendState.FLAT, reading.state)
    }

    @Test
    fun `an efficient move too small to matter is flat`() {
        val reading = requireNotNull(classifier.classify(series(start = 100.0) { it * 1.00001 }))

        assertTrue(reading.efficiency > 0.9, "monotonic, so efficient")
        assertTrue(reading.driftPercent < 1.0, "but only ${reading.driftPercent}% in total")
        assertEquals(TrendState.FLAT, reading.state)
    }

    @Test
    fun `a perfectly flat series is flat rather than infinitely efficient`() {
        val reading = requireNotNull(classifier.classify(series(start = 100.0) { it }))

        assertEquals(TrendState.FLAT, reading.state)
        assertEquals(0.0, reading.efficiency)
    }

    /**
     * Too little history must be absent, not `FLAT`. A silent default here would enter the shadow record
     * as a real observation and read as "the market was calm" on every cold start.
     */
    @Test
    fun `too little history is null, not a quiet FLAT`() {
        assertNull(classifier.classify(candles(List(LOOKBACK - 1) { 100.0 })))
    }

    @Test
    fun `the window is the most recent candles, so old history cannot outvote the present`() {
        val ancientCrash = List(LOOKBACK) { 100.0 - it * 0.3 }
        val recentClimb = List(LOOKBACK) { 50.0 + it * 0.3 }
        val reading = requireNotNull(classifier.classify(candles(ancientCrash + recentClimb)))

        assertEquals(TrendState.UP, reading.state)
        assertEquals(LOOKBACK, reading.observedCandles)
    }

    private fun series(
        start: Double,
        next: (Double) -> Double,
    ): List<Candle> {
        val closes = mutableListOf(start)
        repeat(LOOKBACK - 1) { closes += next(closes.last()) }
        return candles(closes)
    }

    private fun candles(closes: List<Double>): List<Candle> =
        closes.mapIndexed { index, close ->
            val time = index * FIFTEEN_MINUTES
            Candle(
                openTime = time,
                open = BigDecimal.valueOf(close),
                high = BigDecimal.valueOf(close),
                low = BigDecimal.valueOf(close),
                close = BigDecimal.valueOf(close),
                volume = BigDecimal.ONE,
                closeTime = time + FIFTEEN_MINUTES,
            )
        }

    private companion object {
        const val LOOKBACK = 96
        const val FIFTEEN_MINUTES = 900_000L
    }
}
