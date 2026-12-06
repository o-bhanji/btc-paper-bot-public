package com.banjii.bot.execution.futures

import com.banjii.bot.persistence.FuturesLifecycleState
import com.banjii.bot.persistence.FuturesLifecycleStateRepository
import com.banjii.bot.persistence.PositionGuardianState
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class PositionGuardianLifecycleStopSynchronizerTest {
    private val now = Instant.parse("2026-07-16T14:30:00Z")

    @Test
    fun `syncs long stop from lifecycle when lifecycle stop is more protective`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val state = guardianState(side = "LONG", currentStopPrice = 1814.86)
        repository.save(lifecycleState(side = "LONG", suggestedStopPrice = 1833.00))
        val synchronizer = PositionGuardianLifecycleStopSynchronizer(repository)

        val synced = synchronizer.sync(state)

        assertThat(synced.currentStopPrice).isEqualTo(1833.00)
        assertThat(synced.lastSubmittedStopPrice).isEqualTo(1833.00)
    }

    @Test
    fun `keeps long stop when lifecycle stop is less protective`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val state = guardianState(side = "LONG", currentStopPrice = 1833.00)
        repository.save(lifecycleState(side = "LONG", suggestedStopPrice = 1814.86))
        val synchronizer = PositionGuardianLifecycleStopSynchronizer(repository)

        val synced = synchronizer.sync(state)

        assertThat(synced.currentStopPrice).isEqualTo(1833.00)
        assertThat(synced.lastSubmittedStopPrice).isEqualTo(1833.00)
    }

    @Test
    fun `syncs short stop from lifecycle when lifecycle stop is more protective`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val state = guardianState(side = "SHORT", currentStopPrice = 78.20)
        repository.save(lifecycleState(side = "SHORT", suggestedStopPrice = 77.80))
        val synchronizer = PositionGuardianLifecycleStopSynchronizer(repository)

        val synced = synchronizer.sync(state)

        assertThat(synced.currentStopPrice).isEqualTo(77.80)
        assertThat(synced.lastSubmittedStopPrice).isEqualTo(77.80)
    }

    private fun guardianState(
        side: String,
        currentStopPrice: Double,
    ): PositionGuardianState =
        PositionGuardianState(
            guardianId = "guardian-1",
            trackId = "ETHEUR#FUTURES_LIVE",
            symbol = "ETHEUR",
            side = side,
            entryPrice = 1828.58,
            quantity = 0.1052,
            openedAt = now.minusSeconds(120),
            currentStopPrice = currentStopPrice,
            lastSubmittedStopPrice = currentStopPrice,
            updatedAt = now,
        )

    private fun lifecycleState(
        side: String,
        suggestedStopPrice: Double,
    ): FuturesLifecycleState =
        FuturesLifecycleState(
            trackId = "ETHEUR#FUTURES_LIVE",
            symbol = "ETHEUR",
            side = side,
            entryPrice = 1828.58,
            quantity = 0.1052,
            suggestedStopPrice = suggestedStopPrice,
            openedAt = now.minusSeconds(120),
            updatedAt = now,
        )

    private class InMemoryFuturesLifecycleStateRepository : FuturesLifecycleStateRepository {
        private val states = mutableMapOf<String, FuturesLifecycleState>()

        override fun load(
            trackId: String,
            symbol: String,
        ): FuturesLifecycleState? = states["$trackId:$symbol"]

        override fun save(state: FuturesLifecycleState) {
            states["${state.trackId}:${state.symbol}"] = state
        }

        override fun delete(
            trackId: String,
            symbol: String,
        ) {
            states.remove("$trackId:$symbol")
        }
    }
}
