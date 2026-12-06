package com.banjii.bot.persistence

import java.time.Instant

enum class PositionGuardianStatus {
    ACTIVE,
    FLAT,
    STALE,
    ERROR_COOLDOWN,
}

data class PositionGuardianState(
    val guardianId: String,
    val trackId: String,
    val symbol: String,
    val side: String,
    val entryPrice: Double,
    val quantity: Double,
    val openedAt: Instant,
    val sourceOrderId: String? = null,
    val currentStopPrice: Double? = null,
    val lastSubmittedStopPrice: Double? = null,
    val lastExchangeStopOrderId: String? = null,
    val bestFavorablePrice: Double? = null,
    val updateCount: Int = 0,
    val status: PositionGuardianStatus = PositionGuardianStatus.ACTIVE,
    val errorCooldownUntil: Instant? = null,
    val lastCheckedAt: Instant? = null,
    val updatedAt: Instant,
)

interface PositionGuardianStateRepository {
    fun load(
        trackId: String,
        symbol: String,
    ): PositionGuardianState?

    fun loadActive(): List<PositionGuardianState>

    fun save(state: PositionGuardianState)

    fun delete(
        trackId: String,
        symbol: String,
    )
}

class LocalPositionGuardianStateRepository : PositionGuardianStateRepository {
    private val states = mutableMapOf<String, PositionGuardianState>()

    override fun load(
        trackId: String,
        symbol: String,
    ): PositionGuardianState? = states[stateId(trackId, symbol)]

    override fun loadActive(): List<PositionGuardianState> =
        states.values.filter {
            it.status == PositionGuardianStatus.ACTIVE ||
                it.status == PositionGuardianStatus.ERROR_COOLDOWN ||
                it.status == PositionGuardianStatus.STALE
        }

    override fun save(state: PositionGuardianState) {
        states[stateId(state.trackId, state.symbol)] = state
    }

    override fun delete(
        trackId: String,
        symbol: String,
    ) {
        states.remove(stateId(trackId, symbol))
    }

    private fun stateId(
        trackId: String,
        symbol: String,
    ): String = "$trackId:$symbol"
}

class NoOpPositionGuardianStateRepository : PositionGuardianStateRepository {
    override fun load(
        trackId: String,
        symbol: String,
    ): PositionGuardianState? = null

    override fun loadActive(): List<PositionGuardianState> = emptyList()

    override fun save(state: PositionGuardianState) {
        // Intentionally ignored until persistent guardian storage is enabled.
    }

    override fun delete(
        trackId: String,
        symbol: String,
    ) {
        // Intentionally ignored until persistent guardian storage is enabled.
    }
}
