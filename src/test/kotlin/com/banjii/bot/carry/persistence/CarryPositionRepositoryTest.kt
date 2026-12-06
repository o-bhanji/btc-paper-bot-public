package com.banjii.bot.carry.persistence

import com.banjii.bot.carry.CarryIntent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class CarryPositionRepositoryTest {
    private val now: Instant = Instant.parse("2026-08-15T18:00:00Z")

    private fun record(
        asset: String,
        intent: CarryIntent,
        transferredUnits: Double? = null,
    ) = CarryPositionRecord(
        asset = asset,
        intent = intent,
        transferredUnits = transferredUnits,
        entrySignalAnnualised = 0.42,
        openedAt = now,
        updatedAt = now,
    )

    @Test
    fun `a cold start reloads intent for every open position`() {
        val repository = InMemoryCarryPositionRepository()
        repository.save(record("FARTCOIN", CarryIntent.HOLDING))
        repository.save(record("AERO", CarryIntent.OPENING))

        val loaded = repository.loadAll()
        assertEquals(setOf("FARTCOIN", "AERO"), loaded.keys)
        assertEquals(CarryIntent.HOLDING, loaded.getValue("FARTCOIN").intent)
        assertEquals(CarryIntent.OPENING, loaded.getValue("AERO").intent)
    }

    @Test
    fun `transferred units survive a restart because the venue cannot supply them`() {
        val repository = InMemoryCarryPositionRepository()
        repository.save(record("ZORA", CarryIntent.OPENING, transferredUnits = 1234.0))

        // Without this the position cannot tell "collateral landed" from "still in flight".
        assertEquals(1234.0, repository.loadAll().getValue("ZORA").transferredUnits)
    }

    @Test
    fun `transferred units are absent before a transfer is attempted`() {
        val repository = InMemoryCarryPositionRepository()
        repository.save(record("OP", CarryIntent.OPENING))
        assertNull(repository.loadAll().getValue("OP").transferredUnits)
    }

    @Test
    fun `saving the same asset replaces rather than duplicates`() {
        val repository = InMemoryCarryPositionRepository()
        repository.save(record("AERO", CarryIntent.OPENING))
        repository.save(record("AERO", CarryIntent.HOLDING))

        assertEquals(1, repository.loadAll().size)
        assertEquals(CarryIntent.HOLDING, repository.loadAll().getValue("AERO").intent)
    }

    @Test
    fun `a closed position is deleted so the table stays small`() {
        val repository = InMemoryCarryPositionRepository()
        repository.save(record("SEI", CarryIntent.CLOSING))
        repository.delete("SEI")

        assertTrue(repository.loadAll().isEmpty())
        assertEquals(listOf("SEI"), repository.deleted)
    }

    @Test
    fun `an empty table loads cleanly rather than failing`() {
        assertTrue(InMemoryCarryPositionRepository().loadAll().isEmpty())
    }
}
