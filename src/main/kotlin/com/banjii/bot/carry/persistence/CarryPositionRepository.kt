package com.banjii.bot.carry.persistence

import com.banjii.bot.carry.CarryIntent
import java.time.Instant

/**
 * The durable half of a position: where it is trying to get to, and the one fact the venue cannot
 * supply afterwards.
 *
 * Holdings are deliberately absent — those are re-read from the venue every run. What is stored is only
 * what cannot be observed: the direction of travel, and [transferredUnits].
 *
 * **Why [transferredUnits] has to be persisted.** Confirming that collateral has posted means comparing
 * the INTX balance against the units actually handed to the transfer. That number exists only at the
 * moment of transfer — afterwards the venue shows a balance but not what was expected — so losing it
 * across a Lambda restart would leave the position unable to tell "collateral landed" from "collateral
 * still in flight", and it would either short against nothing or wait forever.
 */
data class CarryPositionRecord(
    val asset: String,
    val intent: CarryIntent,
    /** Units handed to the transfer, or null before one has been attempted. */
    val transferredUnits: Double?,
    /** The signal that justified opening, kept for attribution in the dry-run logs. */
    val entrySignalAnnualised: Double?,
    val openedAt: Instant?,
    val updatedAt: Instant,
)

/**
 * Stores intent for coins the strategy is working on.
 *
 * Only open work is kept: a position that reaches flat is deleted rather than marked closed, so the
 * table holds at most [com.banjii.bot.carry.config.CarryConfig.maxPositions] rows plus anything
 * mid-unwind. That keeps the cold-start load a single small read.
 */
interface CarryPositionRepository {
    /** Every position the strategy currently has work outstanding on, keyed by asset. */
    fun loadAll(): Map<String, CarryPositionRecord>

    fun save(record: CarryPositionRecord)

    /** Called only once a position is confirmed flat at the venue, never merely believed to be. */
    fun delete(asset: String)
}
