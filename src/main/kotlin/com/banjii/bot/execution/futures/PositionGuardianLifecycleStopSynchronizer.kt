package com.banjii.bot.execution.futures

import com.banjii.bot.persistence.FuturesLifecycleStateRepository
import com.banjii.bot.persistence.PositionGuardianState

class PositionGuardianLifecycleStopSynchronizer(
    private val lifecycleStateRepository: FuturesLifecycleStateRepository,
) {
    fun sync(state: PositionGuardianState): PositionGuardianState {
        val lifecycleState = lifecycleStateRepository.load(state.trackId, state.symbol) ?: return state
        if (!state.side.equals(lifecycleState.side, ignoreCase = true)) return state
        val lifecycleStop = lifecycleState.suggestedStopPrice?.takeIf { it > 0.0 } ?: return state
        val currentStop = state.currentStopPrice ?: state.lastSubmittedStopPrice
        if (currentStop != null && !improvesKnownStop(state.side, lifecycleStop, currentStop)) return state
        return state.copy(
            currentStopPrice = lifecycleStop,
            lastSubmittedStopPrice = lifecycleStop,
        )
    }

    private fun improvesKnownStop(
        side: String,
        candidate: Double,
        current: Double,
    ): Boolean =
        when (side.uppercase()) {
            "LONG" -> candidate > current
            "SHORT" -> candidate < current
            else -> false
        }
}
