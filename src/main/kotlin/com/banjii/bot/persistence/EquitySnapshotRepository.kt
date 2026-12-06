package com.banjii.bot.persistence

import com.banjii.bot.model.EquitySnapshot

interface EquitySnapshotRepository {
    /**
     * Writes one day's snapshot. Must be idempotent on `snapshotId`: the bot wakes every five
     * minutes, so a naive append would write 288 rows a day and destroy the series it is meant to
     * create.
     */
    fun save(snapshot: EquitySnapshot)

    fun findAll(portfolio: String): List<EquitySnapshot>
}

/** Used when persistence is unavailable, so the capture path can be wired without being active. */
class NoOpEquitySnapshotRepository : EquitySnapshotRepository {
    override fun save(snapshot: EquitySnapshot) = Unit

    override fun findAll(portfolio: String): List<EquitySnapshot> = emptyList()
}
