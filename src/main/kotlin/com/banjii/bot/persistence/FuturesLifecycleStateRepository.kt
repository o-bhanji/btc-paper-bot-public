package com.banjii.bot.persistence

import java.time.Instant

data class FuturesLifecycleState(
    val trackId: String,
    val symbol: String,
    val side: String,
    val entryRegime: String? = null,
    val entryRangeBias: String? = null,
    val entryRangeNeutralContext: String? = null,
    val entryPrice: Double,
    val quantity: Double,
    val tp1Reached: Boolean = false,
    val partialTpTaken: Boolean = false,
    val partialTpSkippedSmallPosition: Boolean = false,
    val runnerProtectionActivated: Boolean = false,
    val stopMovedToProfitLock: Boolean = false,
    val preTp1ProfitLockActivated: Boolean = false,
    val preTp1ProfitLockActivatedAt: Instant? = null,
    val preTp1ProfitLockStopPrice: Double? = null,
    val preTp1ProfitLockTriggerPercent: Double? = null,
    val preTp1ProfitLockStopOffsetPercent: Double? = null,
    val regimeInvalidationPersistenceCount: Int = 0,
    val qualityInvalidationPersistenceCount: Int = 0,
    val bestFavorablePrice: Double? = null,
    val suggestedStopPrice: Double? = null,
    val lastTpSlActionAt: Instant? = null,
    val openedAt: Instant,
    val updatedAt: Instant,
)

interface FuturesLifecycleStateRepository {
    fun load(
        trackId: String,
        symbol: String,
    ): FuturesLifecycleState?

    fun loadAll(): List<FuturesLifecycleState> = emptyList()

    fun save(state: FuturesLifecycleState)

    fun delete(
        trackId: String,
        symbol: String,
    )
}
