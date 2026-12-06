package com.banjii.bot.execution.futures

import com.banjii.bot.config.PositionGuardianConfig
import com.banjii.bot.config.PositionGuardianMode
import com.banjii.bot.persistence.PositionGuardianState
import java.time.Instant
import kotlin.math.abs

enum class PositionGuardianAction {
    NOOP_DISABLED,
    NOOP_FLAT,
    NOOP_STALE,
    NOOP_ERROR_COOLDOWN,
    NOOP_UPDATE_LIMIT_REACHED,
    NOOP_NO_POLICY_STOP,
    NOOP_STOP_ALREADY_ADEQUATE,
    WOULD_RECREATE_MISSING_STOP,
    WOULD_IMPROVE_STOP,
}

data class PositionGuardianEvent(
    val guardianId: String,
    val trackId: String,
    val symbol: String,
    val triggeredAt: Instant,
)

data class PositionGuardianDecision(
    val guardianId: String,
    val trackId: String,
    val symbol: String,
    val action: PositionGuardianAction,
    val mode: PositionGuardianMode,
    val currentStopPrice: Double?,
    val recommendedStopPrice: Double?,
    val improvementPercent: Double?,
    val reason: String,
    val wouldSubmit: Boolean,
)

class PositionGuardianService {
    data class EvaluateRequest(
        val event: PositionGuardianEvent,
        val state: PositionGuardianState?,
        val position: FuturesLiveExecutionService.PositionSnapshot?,
        val policyRecommendedStopPrice: Double?,
        val config: PositionGuardianConfig,
        val now: Instant,
    )

    fun evaluate(request: EvaluateRequest): PositionGuardianDecision {
        val event = request.event
        val config = request.config
        if (!config.enabled) {
            return decision(
                event = event,
                action = PositionGuardianAction.NOOP_DISABLED,
                mode = config.mode,
                reason = "position guardian disabled",
            )
        }

        val state =
            request.state
                ?: return decision(
                    event = event,
                    action = PositionGuardianAction.NOOP_FLAT,
                    mode = config.mode,
                    reason = "no guardian state for position",
                )

        val position = request.position
        if (position == null || abs(position.positionAmt) <= 0.0) {
            return decision(
                event = event,
                action = PositionGuardianAction.NOOP_FLAT,
                mode = config.mode,
                reason = "exchange reports flat position",
            )
        }

        val cooldownUntil = state.errorCooldownUntil
        if (cooldownUntil != null && cooldownUntil.isAfter(request.now)) {
            return decision(
                event = event,
                action = PositionGuardianAction.NOOP_ERROR_COOLDOWN,
                mode = config.mode,
                reason = "guardian state is in error cooldown",
            )
        }

        if (state.updateCount >= config.maxUpdatesPerPosition) {
            return decision(
                event = event,
                action = PositionGuardianAction.NOOP_UPDATE_LIMIT_REACHED,
                mode = config.mode,
                reason = "guardian update limit reached",
            )
        }

        val currentStop = state.currentStopPrice ?: state.lastSubmittedStopPrice
        val recommendedStop = request.policyRecommendedStopPrice
        if (recommendedStop == null || recommendedStop <= 0.0) {
            return decision(
                event = event,
                action = PositionGuardianAction.NOOP_NO_POLICY_STOP,
                mode = config.mode,
                currentStopPrice = currentStop,
                reason = "no policy stop recommendation",
            )
        }

        if (currentStop == null || currentStop <= 0.0) {
            return decision(
                event = event,
                action = PositionGuardianAction.WOULD_RECREATE_MISSING_STOP,
                mode = config.mode,
                currentStopPrice = currentStop,
                recommendedStopPrice = recommendedStop,
                reason = "protective stop missing",
                wouldSubmit = config.mode == PositionGuardianMode.ENFORCE,
            )
        }

        val improvementPercent =
            stopImprovementPercent(
                side = state.side,
                currentStop = currentStop,
                recommendedStop = recommendedStop,
            )

        if (improvementPercent < config.minStopImprovementPercent) {
            return decision(
                event = event,
                action = PositionGuardianAction.NOOP_STOP_ALREADY_ADEQUATE,
                mode = config.mode,
                currentStopPrice = currentStop,
                recommendedStopPrice = recommendedStop,
                improvementPercent = improvementPercent,
                reason = "recommended stop does not improve enough",
            )
        }

        return decision(
            event = event,
            action = PositionGuardianAction.WOULD_IMPROVE_STOP,
            mode = config.mode,
            currentStopPrice = currentStop,
            recommendedStopPrice = recommendedStop,
            improvementPercent = improvementPercent,
            reason = "recommended stop improves protection",
            wouldSubmit = config.mode == PositionGuardianMode.ENFORCE,
        )
    }

    private fun stopImprovementPercent(
        side: String,
        currentStop: Double,
        recommendedStop: Double,
    ): Double =
        when (side.uppercase()) {
            "LONG" -> ((recommendedStop - currentStop) / currentStop) * 100.0
            "SHORT" -> ((currentStop - recommendedStop) / currentStop) * 100.0
            else -> 0.0
        }

    private fun decision(
        event: PositionGuardianEvent,
        action: PositionGuardianAction,
        mode: PositionGuardianMode,
        currentStopPrice: Double? = null,
        recommendedStopPrice: Double? = null,
        improvementPercent: Double? = null,
        reason: String,
        wouldSubmit: Boolean = false,
    ): PositionGuardianDecision =
        PositionGuardianDecision(
            guardianId = event.guardianId,
            trackId = event.trackId,
            symbol = event.symbol,
            action = action,
            mode = mode,
            currentStopPrice = currentStopPrice,
            recommendedStopPrice = recommendedStopPrice,
            improvementPercent = improvementPercent,
            reason = reason,
            wouldSubmit = wouldSubmit,
        )
}
