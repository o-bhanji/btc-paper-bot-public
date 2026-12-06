package com.banjii.bot.carry.execution

import com.banjii.bot.carry.CarryIntent
import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.carry.persistence.CarryPositionRecord
import com.banjii.bot.carry.persistence.InMemoryCarryPositionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The whole cycle, driven without a venue.
 *
 * These cover what the decision-engine tests cannot: the cap, the ordering between exits and entries,
 * and what happens when the venue or the funding feed fails mid-cycle.
 */
class CarryRunnerTest {
    private val now = Instant.parse("2026-08-15T12:00:00Z")
    private val repository = InMemoryCarryPositionRepository()

    private fun config(vararg overrides: Pair<String, String>) =
        CarryConfig.fromEnvironment(
            (mapOf(CarryConfig.ENABLED to "true", CarryConfig.ENTRY_ANN to "0.30") + overrides)::get,
        )

    private fun runner(
        levels: Map<String, Double>,
        config: CarryConfig = config(),
        holdings: Map<String, CarryVenueHolding> = emptyMap(),
        fundingFails: Boolean = false,
        venueFails: Boolean = false,
    ) = CarryRunner(
        config = config,
        repository = repository,
        feeds =
            CarryVenueFeeds(
                fundingLevels = { if (fundingFails) error("venue down") else levels },
                venueHoldings = { assets ->
                    if (venueFails) error("venue down")
                    assets.associateWith { holdings[it] ?: flat(it) }
                },
            ),
        clock = { now },
    )

    private fun flat(asset: String) = CarryVenueHolding(asset, 0.0, 0.0, 0.0, 0.0)

    private fun holding(
        asset: String,
        openedAt: Instant = now,
    ) = CarryPositionRecord(asset, CarryIntent.HOLDING, null, 0.45, openedAt, openedAt)

    @Test
    fun `a qualifying coin opens and is written to the book as holding`() {
        val summary = runner(mapOf("ZORA" to 0.45, "SOL" to 0.05)).run()

        assertEquals(listOf("ZORA"), summary.opened)
        val record = repository.loadAll()["ZORA"]
        assertNotNull(record)
        // The dry run assumes every step filled, so the position never rests in a partial intent.
        assertEquals(CarryIntent.HOLDING, record?.intent)
        assertEquals(0.45, record?.entrySignalAnnualised)
    }

    @Test
    fun `the cap admits the highest payers, not the first alphabetically`() {
        val levels = mapOf("AERO" to 0.40, "ZORA" to 0.90, "PENGU" to 0.70, "BONK" to 0.50, "SOL" to 0.60)

        val summary = runner(levels, config(CarryConfig.MAX_POSITIONS to "3")).run()

        assertEquals(listOf("ZORA", "PENGU", "SOL"), summary.opened)
        assertEquals(setOf("ZORA", "PENGU", "SOL"), repository.loadAll().keys)
    }

    @Test
    fun `a position still paying is left alone`() {
        repository.save(holding("ZORA"))

        val summary = runner(mapOf("ZORA" to 0.45)).run()

        assertEquals(listOf("ZORA"), summary.held)
        assertTrue(summary.closed.isEmpty())
        assertTrue(repository.deleted.isEmpty(), "a paying position must not be touched")
    }

    @Test
    fun `a position that stops paying is closed and cleared from the book`() {
        repository.save(holding("ZORA", openedAt = now.minusSeconds(SEVENTY_TWO_HOURS)))

        val summary = runner(mapOf("ZORA" to -0.05)).run()

        assertEquals(listOf("ZORA"), summary.closed)
        assertEquals(listOf("ZORA"), repository.deleted)
        assertTrue(repository.loadAll().isEmpty())
    }

    @Test
    fun `a slot freed by an exit is filled in the same cycle`() {
        listOf("AERO", "BONK", "ZORA").forEach { repository.save(holding(it)) }

        // AERO stops paying while a better coin qualifies. With the cap at 3 and the book full, the
        // entry is only possible if the exit is counted before entries are considered.
        val summary =
            runner(
                mapOf("AERO" to -0.05, "BONK" to 0.40, "ZORA" to 0.40, "PENGU" to 0.90),
                config(CarryConfig.MAX_POSITIONS to "3"),
            ).run()

        assertEquals(listOf("AERO"), summary.closed)
        assertEquals(listOf("PENGU"), summary.opened)
        assertEquals(setOf("BONK", "ZORA", "PENGU"), repository.loadAll().keys)
    }

    @Test
    fun `funding that cannot be read holds the position rather than unwinding it`() {
        repository.save(holding("ZORA"))

        // ZORA absent from the levels map: the request for its history failed, which is not the same
        // as funding having gone to zero.
        val summary = runner(mapOf("SOL" to 0.05)).run()

        assertTrue(summary.closed.isEmpty())
        assertTrue(repository.deleted.isEmpty())
        assertEquals(setOf("ZORA"), repository.loadAll().keys)
    }

    @Test
    fun `a live flag with no executor refuses to run rather than dry-running quietly`() {
        val summary = runner(mapOf("ZORA" to 0.90), config(CarryConfig.LIVE to "true")).run()

        assertEquals(CarryRunSummary.EMPTY, summary)
        assertTrue(repository.loadAll().isEmpty(), "nothing may be booked when the run is refused")
    }

    @Test
    fun `a failed funding or venue read stands the cycle down without touching the book`() {
        repository.save(holding("ZORA"))

        assertEquals(CarryRunSummary.EMPTY, runner(mapOf("ZORA" to -0.05), fundingFails = true).run())
        assertEquals(CarryRunSummary.EMPTY, runner(mapOf("ZORA" to -0.05), venueFails = true).run())
        assertEquals(CarryRunSummary.EMPTY, runner(emptyMap()).run())

        assertTrue(repository.deleted.isEmpty(), "an unreadable cycle must not unwind anything")
        assertEquals(setOf("ZORA"), repository.loadAll().keys)
    }

    @Test
    fun `a venue holding the book does not know about is reported, never traded`() {
        val stray = CarryVenueHolding("PENGU", spotUnits = 100.0, 0.0, 0.0, 0.0)

        val summary = runner(mapOf("PENGU" to 0.90, "ZORA" to 0.90), holdings = mapOf("PENGU" to stray)).run()

        assertEquals(listOf("PENGU"), summary.unmanaged)
        // PENGU pays as well as ZORA and would otherwise qualify, but a coin already sitting at the
        // venue with no record is left for a human rather than booked over.
        assertEquals(listOf("ZORA"), summary.opened)
        assertEquals(setOf("ZORA"), repository.loadAll().keys)
    }

    @Test
    fun `a full round trip preserves the opening time across cycles`() {
        runner(mapOf("ZORA" to 0.45)).run()
        val openedAt = repository.loadAll().getValue("ZORA").openedAt

        runner(mapOf("ZORA" to 0.40)).run()
        assertEquals(openedAt, repository.loadAll().getValue("ZORA").openedAt, "a hold must not reset the clock")

        val summary = runner(mapOf("ZORA" to -0.01)).run()
        assertEquals(listOf("ZORA"), summary.closed)
        assertTrue(repository.loadAll().isEmpty())
    }

    private companion object {
        const val SEVENTY_TWO_HOURS = 259_200L
    }
}
