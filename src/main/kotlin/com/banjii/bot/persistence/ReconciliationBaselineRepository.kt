package com.banjii.bot.persistence

import com.banjii.bot.model.ExecutionMode
import java.time.Instant

data class ReconciliationBaseline(
    val executionMode: ExecutionMode,
    val symbol: String,
    val eurBalance: Double,
    val btcBalance: Double,
    val capturedAt: Instant,
)

interface ReconciliationBaselineRepository {
    fun load(
        executionMode: ExecutionMode,
        symbol: String,
    ): ReconciliationBaseline?

    fun save(baseline: ReconciliationBaseline)
}
