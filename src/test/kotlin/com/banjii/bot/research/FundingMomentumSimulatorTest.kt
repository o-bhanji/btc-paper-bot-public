package com.banjii.bot.research

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class FundingMomentumSimulatorTest {
    private val simulator = FundingMomentumSimulator()
    private val start: Instant = Instant.parse("2026-01-01T00:00:00Z")

    private fun history(
        instrument: String,
        rates: List<Double>,
    ): FundingHistory {
        val times = rates.indices.map { start.plusSeconds(it * 3600L) }
        return FundingHistory(instrument, times, rates, rates.map { 100.0 })
    }

    private fun settings(
        entry: Double = 0.20,
        exit: Double = 0.05,
    ) = FundingMomentumSimulator.Settings(
        entryAnnualised = entry,
        exitAnnualised = exit,
        spotFee = 0.0,
        delistSlippage = 0.0,
    )

    @Test
    fun `a coin funding below the entry threshold is never traded`() {
        // 0.000001/h annualises to 0.88%, far below a 20% entry bar.
        val universe = mapOf("A-PERP" to history("A-PERP", List(HOURS) { 0.000001 }))
        val result = simulator.run(universe, emptySet(), start, start.plusSeconds(HOURS * 3600L), settings())
        assertEquals(0, result.cycles)
        assertEquals(0, result.coinsTraded)
    }

    @Test
    fun `a persistently high funder is entered once and held`() {
        // 0.00005/h annualises to 43.8%, above entry and never below exit.
        val universe = mapOf("A-PERP" to history("A-PERP", List(HOURS) { 0.00005 }))
        val result = simulator.run(universe, emptySet(), start, start.plusSeconds(HOURS * 3600L), settings())
        assertEquals(1, result.cycles, "entered once, no churn")
        assertTrue(result.netOnCapital > 0.0)
    }

    @Test
    fun `fees are charged per cycle and reduce the return`() {
        val universe = mapOf("A-PERP" to history("A-PERP", List(HOURS) { 0.00005 }))
        val free = simulator.run(universe, emptySet(), start, start.plusSeconds(HOURS * 3600L), settings())
        val costly =
            simulator.run(
                universe,
                emptySet(),
                start,
                start.plusSeconds(HOURS * 3600L),
                FundingMomentumSimulator.Settings(0.20, 0.05, spotFee = 0.006, delistSlippage = 0.0),
            )
        assertTrue(costly.netOnCapital < free.netOnCapital, "a 0.6% spot fee must cost something")
    }

    @Test
    fun `delisting slippage only hits coins that are actually delisted`() {
        val rates = List(HOURS) { 0.00005 }
        val universe = mapOf("A-PERP" to history("A-PERP", rates))
        val window = start.plusSeconds((HOURS + 48) * 3600L)
        val penalised =
            simulator.run(
                universe,
                delisted = setOf("A-PERP"),
                from = start,
                to = window,
                settings = FundingMomentumSimulator.Settings(0.20, 0.05, 0.0, delistSlippage = 0.05),
            )
        val survivor =
            simulator.run(
                universe,
                delisted = emptySet(),
                from = start,
                to = window,
                settings = FundingMomentumSimulator.Settings(0.20, 0.05, 0.0, delistSlippage = 0.05),
            )
        assertTrue(penalised.netOnCapital < survivor.netOnCapital, "force-closure must cost the delisted coin")
    }

    @Test
    fun `idle capital drags the return below the deployed rate`() {
        // Funding is high for the first half and zero after, so the position closes midway.
        val rates = List(HOURS / 2) { 0.00005 } + List(HOURS / 2) { 0.0 }
        val universe = mapOf("A-PERP" to history("A-PERP", rates))
        val result = simulator.run(universe, emptySet(), start, start.plusSeconds(HOURS * 3600L), settings())
        assertTrue(result.hoursDeployed < result.totalHours, "must record idle hours")
        assertTrue(result.cycles >= 1)
    }

    @Test
    fun `buy and hold earns the raw funding of the coins it holds`() {
        val universe = mapOf("A-PERP" to history("A-PERP", List(HOURS) { 0.00005 }))
        val control =
            simulator.buyAndHold(
                universe,
                coins = setOf("A-PERP"),
                from = start,
                to = start.plusSeconds(HOURS * 3600L),
                settings = settings(),
            )
        assertTrue(control.netOnCapital > 0.0)
    }

    private companion object {
        const val HOURS = 2_000
    }
}
