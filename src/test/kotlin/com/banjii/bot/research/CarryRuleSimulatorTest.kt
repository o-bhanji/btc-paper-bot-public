package com.banjii.bot.research

import com.banjii.bot.carry.config.CarryConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class CarryRuleSimulatorTest {
    private val start: Instant = Instant.parse("2026-01-01T00:00:00Z")

    private val rule =
        CarryConfig(
            enabled = true,
            live = false,
            entryAnnualised = 0.30,
            exitAnnualised = 0.0,
            positionUsd = 50.0,
            maxPositions = 3,
            dustUsd = 2.0,
        )

    /** An hourly rate that annualises to [annual], which is the unit every threshold is expressed in. */
    private fun hourly(annual: Double) = annual / 8_760.0

    private fun history(
        rates: List<Double>,
        marks: List<Double> = rates.map { 100.0 },
        times: List<Instant> = rates.indices.map { start.plusSeconds(it * 3600L) },
    ) = FundingHistory("X-PERP", times, rates, marks)

    @Test
    fun `a coin whose funding never clears the entry bar is never traded`() {
        val result = CarryRuleSimulator.simulate(history(List(800) { hourly(0.10) }), rule)!!

        assertEquals(0, result.trips.size)
        assertEquals(0, result.hoursInPosition)
    }

    @Test
    fun `a coin that clears the bar and later turns negative produces one completed trip`() {
        val rates = List(400) { hourly(0.50) } + List(400) { hourly(-0.50) }

        val result = CarryRuleSimulator.simulate(history(rates), rule)!!

        assertEquals(1, result.trips.size)
        val trip = result.trips.single()
        assertTrue(trip.entry.isBefore(trip.exit), "a trip must close after it opens")
        assertTrue(trip.days > 0.0, "a trip must span measurable time")
    }

    @Test
    fun `funding collected is the sum of the rates received while the position was open`() {
        val rates = List(400) { hourly(0.50) } + List(400) { hourly(-0.50) }
        val series = history(rates)

        val result = CarryRuleSimulator.simulate(series, rule)!!

        // Entry pays nothing on its own hour — funding accrues from the following settlement onward.
        val trip = result.trips.single()
        val from = series.times.indexOf(trip.entry) + 1
        val to = series.times.indexOf(trip.exit)
        assertEquals(rates.subList(from, to + 1).sum(), trip.fundingCollected, 1e-12)
    }

    @Test
    fun `a position still open at the end of the series is dropped rather than closed`() {
        val result = CarryRuleSimulator.simulate(history(List(800) { hourly(0.50) }), rule)!!

        assertEquals(0, result.trips.size, "no exit was ever signalled, so no trip completed")
        assertTrue(result.hoursInPosition > 0, "but the position was open and that is still recorded")
    }

    @Test
    fun `the worst adverse move is the largest rise from a low seen during the hold`() {
        val rates = List(400) { hourly(0.50) } + List(400) { hourly(-0.50) }
        // Flat, then a dip to 90, then a peak at 135 — a 50% rise off the low, all inside the hold.
        val marks = List(200) { 100.0 } + List(100) { 90.0 } + List(100) { 135.0 } + List(400) { 120.0 }

        val result = CarryRuleSimulator.simulate(history(rates, marks), rule)!!

        assertEquals(0.50, result.trips.single().adverseMove, 1e-9)
    }

    @Test
    fun `the trailing window is bounded by time so a gap shortens it rather than reaching further back`() {
        // 100 hours of high funding, a 200-hour hole, then low funding. The window is 72 hours, so once
        // the hole is behind it nothing from before it may still be counted.
        val before = List(100) { hourly(1.00) }
        val after = List(100) { hourly(0.02) }
        val times =
            (0 until 100).map { start.plusSeconds(it * 3600L) } +
                (300 until 400).map { start.plusSeconds(it * 3600L) }

        val levels = CarryRuleSimulator.trailingAnnualised(history(before + after, times = times))

        assertNull(levels[100], "the first point after the gap stands alone, so no cadence is derivable")
        assertEquals(0.02, levels[101]!!, 1e-6, "the second is averaged only with its post-gap neighbour")
    }

    @Test
    fun `a series too short to evaluate is skipped rather than guessed at`() {
        assertNull(CarryRuleSimulator.simulate(history(List(100) { hourly(0.50) }), rule))
    }

    @Test
    fun `entering costs a round trip per completed trip and idle time still counts against the year`() {
        val rates = List(400) { hourly(0.50) } + List(400) { hourly(-0.50) }

        val result = CarryRuleSimulator.simulate(history(rates), rule)!!

        // 800 hours is under the quarter-year floor, so the floor is what annualises it.
        assertEquals(0.25, result.years, 1e-9)
        val netAfterFees = result.netOnCapital(weight = 0.85, roundTrip = 0.0038)
        val netBeforeFees = result.netOnCapital(weight = 0.85, roundTrip = 0.0)
        assertTrue(netAfterFees < netBeforeFees, "one completed trip must be charged one round trip")
    }
}
