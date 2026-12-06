package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.research.RangeNeutralContext
import com.banjii.bot.research.RangeNeutralContextTelemetry
import com.banjii.bot.risk.RangeBias

object RangeNeutralLowerEdgeBuyConfirmationEvaluator {
    data class Input(
        val signal: TradeSignal,
        val marketRegime: MarketRegime,
        val rangeBias: RangeBias?,
        val rangeNeutralContext: RangeNeutralContextTelemetry?,
        val shortDriftPercent: Double?,
    )

    data class Outcome(
        val eligible: Boolean,
        val confirmed: Boolean,
        val distanceToRecentLowPercent: Double?,
        val shortDriftPercent: Double?,
        val rangeNeutralDriftPercent: Double?,
        val rangePositionPercent: Double?,
        val reasons: List<String>,
    ) {
        val summary: String
            get() =
                "eligible=$eligible, confirmed=$confirmed, " +
                    "shortDrift=${"%.2f".format(shortDriftPercent ?: 0.0)}%, " +
                    "rangeDrift=${"%.2f".format(rangeNeutralDriftPercent ?: 0.0)}%, " +
                    "distanceToLow=${"%.2f".format(distanceToRecentLowPercent ?: 0.0)}%, " +
                    "rangePosition=${"%.1f".format(rangePositionPercent ?: 0.0)}%, " +
                    "reasons=${reasons.joinToString("|")}"
    }

    fun evaluate(input: Input): Outcome {
        val context = input.rangeNeutralContext
        if (!input.isEligible(context)) {
            return Outcome(
                eligible = false,
                confirmed = false,
                distanceToRecentLowPercent = context?.distanceToRecentLowPercent,
                shortDriftPercent = input.shortDriftPercent,
                rangeNeutralDriftPercent = context?.driftPercent,
                rangePositionPercent = context?.rangePositionPercent,
                reasons = listOf(Reason.NOT_RANGE_NEUTRAL_LOWER_EDGE_BUY.name),
            )
        }

        val reasons = mutableListOf<String>()
        val distanceConfirmed =
            context?.distanceToRecentLowPercent
                ?.also {
                    if (it < MIN_DISTANCE_FROM_RECENT_LOW_PERCENT) {
                        reasons += Reason.PINNED_NEAR_RECENT_LOW.name
                    }
                }?.let { it >= MIN_DISTANCE_FROM_RECENT_LOW_PERCENT }
                ?: false.also { reasons += Reason.MISSING_RECENT_LOW_DISTANCE.name }
        val driftImproving =
            input.shortDriftPercent
                ?.also {
                    if (it < MIN_IMPROVING_SHORT_DRIFT_PERCENT) {
                        reasons += Reason.SHORT_DRIFT_NOT_IMPROVING.name
                    }
                }?.let { it >= MIN_IMPROVING_SHORT_DRIFT_PERCENT }
                ?: false.also { reasons += Reason.MISSING_SHORT_DRIFT.name }

        val confirmed = distanceConfirmed && driftImproving
        if (confirmed) reasons += Reason.CONFIRMED_RECOVERY_BEHAVIOR.name

        return Outcome(
            eligible = true,
            confirmed = confirmed,
            distanceToRecentLowPercent = context?.distanceToRecentLowPercent,
            shortDriftPercent = input.shortDriftPercent,
            rangeNeutralDriftPercent = context?.driftPercent,
            rangePositionPercent = context?.rangePositionPercent,
            reasons = reasons,
        )
    }

    private fun Input.isEligible(context: RangeNeutralContextTelemetry?): Boolean =
        signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_NEUTRAL &&
            context?.context == RangeNeutralContext.LOWER_EDGE_STABILIZING

    enum class Reason {
        NOT_RANGE_NEUTRAL_LOWER_EDGE_BUY,
        MISSING_SHORT_DRIFT,
        MISSING_RECENT_LOW_DISTANCE,
        SHORT_DRIFT_NOT_IMPROVING,
        PINNED_NEAR_RECENT_LOW,
        CONFIRMED_RECOVERY_BEHAVIOR,
    }

    private const val MIN_IMPROVING_SHORT_DRIFT_PERCENT = -0.10
    private const val MIN_DISTANCE_FROM_RECENT_LOW_PERCENT = 0.20
}
