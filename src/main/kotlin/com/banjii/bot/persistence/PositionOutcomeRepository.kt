package com.banjii.bot.persistence

import com.banjii.bot.model.PositionOutcome

interface PositionOutcomeRepository {
    /**
     * Records a closed position, **once**.
     *
     * The guardian re-evaluates a flat position on later ticks, and by then its state has been
     * degraded — the peak is gone and the stop may have been cleared. So the first write wins:
     * a second one would replace the answer with a worse version of it.
     */
    fun save(outcome: PositionOutcome)

    fun findAll(): List<PositionOutcome>
}

/** Used when persistence is unavailable, so the record path can be wired without being active. */
class NoOpPositionOutcomeRepository : PositionOutcomeRepository {
    override fun save(outcome: PositionOutcome) = Unit

    override fun findAll(): List<PositionOutcome> = emptyList()
}
