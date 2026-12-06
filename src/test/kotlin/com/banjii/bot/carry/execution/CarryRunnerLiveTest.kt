package com.banjii.bot.carry.execution

import com.banjii.bot.carry.CarryIntent
import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.carry.persistence.CarryPositionRecord
import com.banjii.bot.carry.persistence.InMemoryCarryPositionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The live path, which differs from the dry run in more than whether an order is sent.
 *
 * A paper position has no venue footprint, so its phase is inferred from stored intent and every step is
 * assumed to have filled. A live one is read from the venue every cycle, and the stored intent records
 * only which direction it is travelling. These cover the difference.
 */
class CarryRunnerLiveTest {
    private val now = Instant.parse("2026-08-16T12:00:00Z")
    private val repository = InMemoryCarryPositionRepository()
    private val gateway = ScriptedGateway()

    private fun liveConfig() =
        CarryConfig.fromEnvironment(
            mapOf(
                CarryConfig.ENABLED to "true",
                CarryConfig.LIVE to "true",
                CarryConfig.ENTRY_ANN to "0.30",
            )::get,
        )

    private fun runner(
        levels: Map<String, Double>,
        holdings: Map<String, CarryVenueHolding> = emptyMap(),
        withExecutor: Boolean = true,
    ) = CarryRunner(
        config = liveConfig(),
        repository = repository,
        feeds =
            CarryVenueFeeds(
                fundingLevels = { levels },
                venueHoldings = { assets -> assets.associateWith { holdings[it] ?: flat(it) } },
            ),
        clock = { now },
        executor = if (withExecutor) CarryExecutor(gateway, positionUsd = 50.0) else null,
    )

    private fun flat(asset: String) = CarryVenueHolding(asset, 0.0, 0.0, 0.0, 0.0)

    private fun record(intent: CarryIntent) = CarryPositionRecord("AERO", intent, null, 0.45, now, now)

    // -----------------------------------------------------------------------------------------
    // The flag without an executor must not quietly dry-run
    // -----------------------------------------------------------------------------------------

    @Test
    fun `live without an executor refuses the whole cycle rather than dry-running`() {
        val summary = runner(mapOf("AERO" to 0.45), withExecutor = false).run()

        assertEquals(0, summary.coins, "a refusal must not look like a quiet market")
        assertTrue(repository.loadAll().isEmpty())
        assertTrue(gateway.calls.isEmpty())
    }

    // -----------------------------------------------------------------------------------------
    // Opening records where it IS, not where it is going
    // -----------------------------------------------------------------------------------------

    @Test
    fun `a new entry buys spot and records OPENING, not HOLDING`() {
        runner(mapOf("AERO" to 0.45)).run()

        assertEquals(listOf("buySpot AERO 50.0"), gateway.calls)
        // The dry run would store HOLDING here. Live has bought a coin and nothing else.
        assertEquals(CarryIntent.OPENING, repository.loadAll()["AERO"]?.intent)
    }

    @Test
    fun `phase comes from the venue, so a coin sitting in spot transfers rather than re-buying`() {
        repository.save(record(CarryIntent.OPENING))

        runner(
            mapOf("AERO" to 0.45),
            holdings = mapOf("AERO" to CarryVenueHolding("AERO", spotUnits = 12.34, 0.0, 0.0, 0.0)),
        ).run()

        assertEquals(listOf("transferToPerp AERO 12.34"), gateway.calls)
    }

    @Test
    fun `collateral posted shorts the perp and is still only OPENING`() {
        repository.save(record(CarryIntent.OPENING))

        runner(
            mapOf("AERO" to 0.45),
            holdings = mapOf("AERO" to CarryVenueHolding("AERO", 0.0, collateralUnits = 12.34, 0.0, 0.0)),
        ).run()

        assertEquals(listOf("shortPerp AERO 12.34"), gateway.calls)
        assertEquals(CarryIntent.OPENING, repository.loadAll()["AERO"]?.intent)
    }

    @Test
    fun `intent is promoted to HOLDING only once the venue reports a hedge`() {
        repository.save(record(CarryIntent.OPENING))

        runner(
            mapOf("AERO" to 0.45),
            holdings = mapOf("AERO" to CarryVenueHolding("AERO", 0.0, 12.34, 0.0, shortUnits = 12.34)),
        ).run()

        assertTrue(gateway.calls.isEmpty(), "a hedged position needs no leg")
        assertEquals(CarryIntent.HOLDING, repository.loadAll()["AERO"]?.intent)
    }

    // -----------------------------------------------------------------------------------------
    // Unwinding, and the row surviving until the venue says otherwise
    // -----------------------------------------------------------------------------------------

    @Test
    fun `funding below exit closes the perp first and records CLOSING`() {
        repository.save(record(CarryIntent.HOLDING))

        runner(
            mapOf("AERO" to -0.05),
            holdings = mapOf("AERO" to CarryVenueHolding("AERO", 0.0, 12.34, 0.0, shortUnits = 12.34)),
        ).run()

        assertEquals(listOf("closePerp AERO"), gateway.calls)
        assertEquals(CarryIntent.CLOSING, repository.loadAll()["AERO"]?.intent)
    }

    @Test
    fun `a position mid-unwind keeps unwinding even when funding recovers`() {
        repository.save(record(CarryIntent.CLOSING))

        runner(
            mapOf("AERO" to 0.80),
            holdings = mapOf("AERO" to CarryVenueHolding("AERO", 0.0, collateralUnits = 12.34, 0.0, 0.0)),
        ).run()

        assertEquals(listOf("transferToSpot AERO 12.34"), gateway.calls)
        assertEquals(CarryIntent.CLOSING, repository.loadAll()["AERO"]?.intent)
    }

    @Test
    fun `the row is deleted only when the venue reports flat`() {
        repository.save(record(CarryIntent.CLOSING))

        runner(mapOf("AERO" to -0.05), holdings = mapOf("AERO" to flat("AERO"))).run()

        assertNull(repository.loadAll()["AERO"], "flat at the venue is the only thing that closes the book")
    }

    @Test
    fun `a coin still holding spot mid-unwind is sold and the row survives`() {
        repository.save(record(CarryIntent.CLOSING))

        runner(
            mapOf("AERO" to -0.05),
            holdings = mapOf("AERO" to CarryVenueHolding("AERO", spotUnits = 12.34, 0.0, 0.0, 0.0)),
        ).run()

        assertEquals(listOf("sellSpot AERO 12.34"), gateway.calls)
        assertNotNull(repository.loadAll()["AERO"], "the coin is still there, so the position is not closed")
    }

    // -----------------------------------------------------------------------------------------
    // Failure leaves the position exactly where it was
    // -----------------------------------------------------------------------------------------

    @Test
    fun `a rejected leg does not advance the position and does not abort the cycle`() {
        repository.save(record(CarryIntent.OPENING))
        gateway.failWith = IllegalStateException("insufficient funds")

        val summary =
            runner(
                mapOf("AERO" to 0.45),
                holdings = mapOf("AERO" to CarryVenueHolding("AERO", spotUnits = 12.34, 0.0, 0.0, 0.0)),
            ).run()

        assertEquals(CarryIntent.OPENING, repository.loadAll()["AERO"]?.intent, "still mid-open")
        assertEquals(1, summary.coins, "the cycle completed rather than throwing")
    }

    @Test
    fun `a failed close keeps the position on the book so the next cycle retries`() {
        repository.save(record(CarryIntent.HOLDING))
        gateway.failWith = RuntimeException("venue down")

        runner(
            mapOf("AERO" to -0.05),
            holdings = mapOf("AERO" to CarryVenueHolding("AERO", 0.0, 12.34, 0.0, shortUnits = 12.34)),
        ).run()

        assertEquals(CarryIntent.CLOSING, repository.loadAll()["AERO"]?.intent)
    }

    @Test
    fun `a failed leg is named in the summary, not only in the error log`() {
        repository.save(record(CarryIntent.OPENING))
        gateway.failWith = IllegalStateException("transfers disabled for this asset")

        val summary =
            runner(
                mapOf("AERO" to 0.45),
                holdings = mapOf("AERO" to CarryVenueHolding("AERO", spotUnits = 12.34, 0.0, 0.0, 0.0)),
            ).run()

        // Without this the run reads as healthy: the book is unchanged either way, which is the whole
        // point of re-deriving phase from the venue, so nothing else distinguishes a stuck leg.
        assertEquals(listOf("AERO OPEN_TRANSFER_IN"), summary.failedLegs)
        assertTrue(summary.describe().contains("failed=1"), summary.describe())
    }

    // -----------------------------------------------------------------------------------------
    // Rows that track nothing must not hold a slot
    // -----------------------------------------------------------------------------------------

    @Test
    fun `an entry abandoned before it ever bought is removed rather than left on the book`() {
        // The buy failed last cycle, so the row says OPENING while the venue holds nothing. Funding has
        // since fallen below the entry bar, so the engine gives up — and the row now describes nothing.
        repository.save(record(CarryIntent.OPENING))

        runner(mapOf("AERO" to 0.10), holdings = mapOf("AERO" to flat("AERO"))).run()

        assertNull(repository.loadAll()["AERO"], "a row for a position that was never opened holds a slot")
        assertTrue(gateway.calls.isEmpty(), "nothing to unwind — there is nothing there")
    }

    @Test
    fun `the slot an abandoned entry held is available to a coin that still qualifies`() {
        repository.save(CarryPositionRecord("A", CarryIntent.OPENING, null, 0.45, now, now))
        repository.save(CarryPositionRecord("B", CarryIntent.OPENING, null, 0.45, now, now))
        repository.save(CarryPositionRecord("C", CarryIntent.OPENING, null, 0.45, now, now))

        // A and B gave up; C is still worth opening. Without the row being dropped, all three slots stay
        // occupied by positions that do not exist and D can never open.
        val summary = runner(mapOf("A" to 0.10, "B" to 0.10, "C" to 0.45, "D" to 0.90)).run()

        assertEquals(listOf("buySpot C 50.0", "buySpot D 50.0"), gateway.calls)
        assertEquals(listOf("D"), summary.opened.filterNot { it == "C" })
    }

    @Test
    fun `a holding whose assets vanished underneath it is removed rather than retried for ever`() {
        // Sold by hand, or force-liquidated. The venue is the authority and it says there is nothing.
        repository.save(record(CarryIntent.HOLDING))

        runner(mapOf("AERO" to 0.45), holdings = mapOf("AERO" to flat("AERO"))).run()

        assertNull(repository.loadAll()["AERO"])
    }

    @Test
    fun `a position part-way in keeps its row, because the venue still holds the coin`() {
        repository.save(record(CarryIntent.OPENING))

        runner(
            mapOf("AERO" to 0.45),
            holdings = mapOf("AERO" to CarryVenueHolding("AERO", spotUnits = 12.34, 0.0, 0.0, 0.0)),
        ).run()

        assertNotNull(repository.loadAll()["AERO"], "removing this row would orphan a real holding")
    }

    // -----------------------------------------------------------------------------------------
    // The cap still binds when legs are real
    // -----------------------------------------------------------------------------------------

    @Test
    fun `the position cap limits how many coins are opened in a live cycle`() {
        runner(mapOf("A" to 0.90, "B" to 0.80, "C" to 0.70, "D" to 0.60)).run()

        assertEquals(3, gateway.calls.size, "three slots, three buys")
        assertEquals(listOf("buySpot A 50.0", "buySpot B 50.0", "buySpot C 50.0"), gateway.calls)
    }

    @Test
    fun `an unmanaged venue holding is never traded over`() {
        runner(
            mapOf("AERO" to 0.45),
            holdings = mapOf("AERO" to CarryVenueHolding("AERO", spotUnits = 5.0, 0.0, 0.0, 0.0)),
        ).run()

        assertTrue(gateway.calls.isEmpty(), "a stray holding is left for a human, not built on")
        assertTrue(repository.loadAll().isEmpty())
    }
}

/** Records the legs it was asked for, and fails on command. */
private class ScriptedGateway : CarryVenueGateway {
    val calls = mutableListOf<String>()
    var failWith: Throwable? = null

    private fun record(call: String) {
        calls += call
        failWith?.let { throw it }
    }

    override fun buySpot(
        asset: String,
        quoteUsd: Double,
    ) = record("buySpot $asset $quoteUsd")

    override fun transferToPerp(
        asset: String,
        units: Double,
    ) = record("transferToPerp $asset $units")

    override fun shortPerp(
        asset: String,
        units: Double,
    ) = record("shortPerp $asset $units")

    override fun closePerp(asset: String) = record("closePerp $asset")

    override fun transferToSpot(
        asset: String,
        units: Double,
    ) = record("transferToSpot $asset $units")

    override fun sellSpot(
        asset: String,
        units: Double,
    ) = record("sellSpot $asset $units")
}
