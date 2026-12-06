package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias

object RangeBearishDriftBuyConfirmationEvaluator {
    data class Input(
        val signal: TradeSignal,
        val marketRegime: MarketRegime,
        val rangeBias: RangeBias?,
        val latestPrice: Double,
        val indicators: MarketIndicators,
        val v3Verdict: EntryConfidenceV3Evaluator.Verdict?,
        val shortDriftPercent: Double?,
    )

    data class Outcome(
        val eligible: Boolean,
        val confirmed: Boolean,
        val distanceToRecentLowPercent: Double?,
        val shortDriftPercent: Double?,
        val reasons: List<String>,
    ) {
        val summary: String
            get() =
                "eligible=$eligible, confirmed=$confirmed, " +
                    "shortDrift=${"%.2f".format(shortDriftPercent ?: 0.0)}%, " +
                    "distanceToLow=${"%.2f".format(distanceToRecentLowPercent ?: 0.0)}%, " +
                    "reasons=${reasons.joinToString("|")}"
    }

    fun evaluate(input: Input): Outcome {
        if (!input.isEligible()) {
            return Outcome(
                eligible = false,
                confirmed = false,
                distanceToRecentLowPercent = distanceToRecentLowPercent(input),
                shortDriftPercent = input.shortDriftPercent,
                reasons = listOf(Reason.NOT_RANGE_BEARISH_DRIFT_BUY.name),
            )
        }

        val distanceToLow = distanceToRecentLowPercent(input)
        val reasons = mutableListOf<String>()
        val driftConfirmed =
            input.shortDriftPercent
                ?.also {
                    if (it < MIN_CONFIRMING_SHORT_DRIFT_PERCENT) {
                        reasons += Reason.SHORT_DRIFT_NOT_POSITIVE.name
                    }
                }?.let { it >= MIN_CONFIRMING_SHORT_DRIFT_PERCENT }
                ?: false.also { reasons += Reason.MISSING_SHORT_DRIFT.name }
        val distanceConfirmed =
            distanceToLow
                ?.also {
                    if (it < MIN_DISTANCE_FROM_RECENT_LOW_PERCENT) {
                        reasons += Reason.PINNED_NEAR_RECENT_LOW.name
                    }
                }?.let { it >= MIN_DISTANCE_FROM_RECENT_LOW_PERCENT }
                ?: false.also { reasons += Reason.MISSING_RECENT_LOW_DISTANCE.name }

        val confirmed = driftConfirmed && distanceConfirmed
        if (confirmed) reasons += Reason.CONFIRMED_REVERSAL_BEHAVIOR.name

        return Outcome(
            eligible = true,
            confirmed = confirmed,
            distanceToRecentLowPercent = distanceToLow,
            shortDriftPercent = input.shortDriftPercent,
            reasons = reasons,
        )
    }

    private fun Input.isEligible(): Boolean =
        signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v3Verdict in CONFIRMATION_ELIGIBLE_VERDICTS

    private fun distanceToRecentLowPercent(input: Input): Double? {
        val recentLow = input.indicators.recentLow
        if (recentLow <= 0.0 || input.latestPrice <= 0.0) return null
        return ((input.latestPrice - recentLow) / recentLow) * PERCENT
    }

    enum class Reason {
        NOT_RANGE_BEARISH_DRIFT_BUY,
        MISSING_SHORT_DRIFT,
        MISSING_RECENT_LOW_DISTANCE,
        SHORT_DRIFT_NOT_POSITIVE,
        PINNED_NEAR_RECENT_LOW,
        CONFIRMED_REVERSAL_BEHAVIOR,
    }

    private const val MIN_CONFIRMING_SHORT_DRIFT_PERCENT = 0.0
    private const val MIN_DISTANCE_FROM_RECENT_LOW_PERCENT = 0.20
    private const val PERCENT = 100.0
    private val CONFIRMATION_ELIGIBLE_VERDICTS =
        setOf(
            EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
            EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
        )
}
