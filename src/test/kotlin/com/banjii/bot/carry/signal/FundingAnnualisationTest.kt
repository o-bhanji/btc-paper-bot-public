package com.banjii.bot.carry.signal

import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient.FundingPoint
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The arithmetic that decides whether a coin clears the entry bar.
 *
 * It used to be `mean * 8760`, correct only while every print is an hour apart. Coinbase moves funding
 * to once-daily settlement on 2026-09-09, at which point that expression would have multiplied a daily
 * rate by the hours in a year and overstated every coin 24-fold — with nothing failing, and every coin
 * clearing the 30% threshold at once.
 */
class FundingAnnualisationTest {
    private val start = Instant.parse("2026-08-16T00:00:00Z")

    private fun series(
        count: Int,
        intervalSeconds: Long,
        rate: Double,
    ) = (0 until count).map {
        FundingPoint("X-PERP", start.plusSeconds(it * intervalSeconds), rate, null)
    }

    @Test
    fun `an hourly series annualises by the hours in a year`() {
        val annual = annualisedFunding(series(72, HOUR, 0.0001))
        assertEquals(0.0001 * 8_760, annual!!, 1e-9)
    }

    @Test
    fun `the same economics settled daily give the same answer, not twenty-four times it`() {
        // 0.0024 per day is 0.0001 per hour. Both are the same rate of pay, so both must annualise
        // to the same number. Under the old `mean * 8760` the daily series returned 24x the hourly one.
        val hourly = annualisedFunding(series(72, HOUR, 0.0001))!!
        val daily = annualisedFunding(series(3, DAY, 0.0024))!!

        assertEquals(hourly, daily, 1e-6)
        assertTrue(daily < 1.0, "0.01%/hour is about 88%/yr, not 2100%")
    }

    @Test
    fun `an eight-hourly venue is handled without being anticipated`() {
        val annual = annualisedFunding(series(9, 8 * HOUR, 0.0008))!!
        assertEquals(0.0008 * (365 * 3), annual, 1e-6)
    }

    @Test
    fun `a single print cannot establish a cadence and is refused`() {
        // Omitting the coin is the same choice made for an unreadable history: unknown is not zero.
        assertNull(annualisedFunding(series(1, HOUR, 0.0001)))
        assertNull(settlementSeconds(series(1, HOUR, 0.0001)))
    }

    @Test
    fun `one missing print does not distort the cadence`() {
        // A hole doubles a single gap. The median ignores it; a mean would carry it into every rate.
        val withHole = series(10, HOUR, 0.0001).filterIndexed { i, _ -> i != 4 }
        assertEquals(HOUR, settlementSeconds(withHole))
    }

    @Test
    fun `nonsense gaps are refused rather than scaled by`() {
        assertNull(settlementSeconds(series(5, 1L, 0.0001)), "one-second gaps are duplicate prints")
        assertNull(settlementSeconds(series(5, 30L * DAY, 0.0001)), "monthly gaps are a broken series")
    }

    @Test
    fun `duplicate timestamps do not divide by a zero interval`() {
        val duplicated = List(4) { FundingPoint("X-PERP", start, 0.0001, null) }
        assertNull(annualisedFunding(duplicated))
    }

    @Test
    fun `an empty series yields nothing`() {
        assertNull(annualisedFunding(emptyList()))
    }

    @Test
    fun `negative funding stays negative through the conversion`() {
        // The exit rule fires below zero, so a sign flip here would strand positions.
        assertTrue(annualisedFunding(series(72, HOUR, -0.00005))!! < 0.0)
    }

    private companion object {
        const val HOUR = 3_600L
        const val DAY = 86_400L
    }
}
