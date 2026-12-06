package com.banjii.bot.execution.futures

import com.banjii.bot.model.OrderSide
import com.banjii.bot.model.PortfolioKey
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.persistence.PositionGuardianStatus
import java.time.Instant

/**
 * Turns a filled passive entry into the guardian state a market entry would have written inline.
 *
 * Kept separate from both the coordinator and the execution service because the only thing that can
 * go wrong here is silent: the guardian finds its state by `trackId` and `symbol`, so a key composed
 * even slightly differently from the one the rest of the system uses would write a row that is never
 * read — indistinguishable, in the logs, from the gap this exists to close. So the id is built with
 * [PortfolioKey.toLegacyPortfolioId], the same function every other track id comes from, rather than
 * by concatenating strings that happen to match today.
 */
internal object PassiveEntryGuardianHandoffFactory {
    fun toGuardianState(
        handoff: PassiveEntryCoordinator.GuardianHandoff,
        now: Instant,
    ): PositionGuardianState {
        val intent = handoff.intent
        val trackId =
            PortfolioKey(
                symbol = intent.symbol,
                executionMode = intent.executionMode.name,
                strategyVersion = intent.strategyVersion,
                experimentName = intent.experimentName,
            ).toLegacyPortfolioId()
        return PositionGuardianState(
            // Mirrors the market path's id: track, symbol, then the venue order that opened it.
            guardianId = listOf(trackId, intent.symbol, handoff.orderId).joinToString(separator = "#"),
            trackId = trackId,
            symbol = intent.symbol,
            side = handoff.intent.side.toPositionSide(),
            entryPrice = handoff.entryPrice,
            quantity = kotlin.math.abs(handoff.quantity),
            openedAt = now,
            sourceOrderId = handoff.orderId,
            currentStopPrice = handoff.stopPrice,
            lastSubmittedStopPrice = handoff.stopPrice,
            status = PositionGuardianStatus.ACTIVE,
            updatedAt = now,
        )
    }

    /**
     * A buy from flat opens a long and a sell from flat opens a short. Passive entry only ever
     * submits entries — lifecycle exits never rest — so there is no closing side to disambiguate.
     */
    private fun OrderSide.toPositionSide(): String =
        when (this) {
            OrderSide.BUY -> "LONG"
            OrderSide.SELL -> "SHORT"
        }
}
