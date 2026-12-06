package com.banjii.bot.strategy.adaptive

import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.RiskDecision

object AdaptiveDownsideTelemetryLogger {
    fun log(
        enabled: Boolean,
        decision: AdaptiveDownsideReleaseDecision,
        riskDecision: RiskDecision,
    ) {
        if (!enabled) return

        val attempts = if (decision.attempt) 1 else 0
        val approved = if (decision.attempt && riskDecision.approved) 1 else 0
        val rejected = if (decision.attempt && !riskDecision.approved) 1 else 0
        val capBlocked = if (decision.capBlocked) 1 else 0

        if (attempts == 0 && capBlocked == 0) return

        BotLogger.info(
            "Adaptive downside telemetry: attempts=$attempts, approved=$approved, " +
                "rejected=$rejected, capBlocked=$capBlocked",
        )
    }
}
