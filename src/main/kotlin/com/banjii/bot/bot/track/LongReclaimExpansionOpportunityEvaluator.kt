package com.banjii.bot.bot.track

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias

object LongReclaimExpansionOpportunityEvaluator {
    data class Input(
        val signal: TradeSignal,
        val marketRegime: MarketRegime,
        val rangeBias: RangeBias?,
        val latestPrice: Double,
        val indicators: MarketIndicators,
        val candles: List<Candle>,
        val rangePositionPercent: Double,
        val v3Verdict: EntryConfidenceV3Evaluator.Verdict?,
        val v3Reasons: List<String>,
        val shortDriftPercent: Double?,
    )

    data class Outcome(
        val eligible: Boolean,
        val confirmed: Boolean,
        val persistentConfirmed: Boolean,
        val distanceFromRecentLowPercent: Double?,
        val shortDriftPercent: Double?,
        val rangeDriftPercent: Double?,
        val volumeExpansionRatio: Double?,
        val rangePositionPercent: Double,
        val greenCandleCount: Int?,
        val reasons: List<String>,
    ) {
        val summary: String
            get() =
                "eligible=$eligible, confirmed=$confirmed, " +
                    "persistentConfirmed=$persistentConfirmed, " +
                    "distanceFromLow=${"%.2f".format(distanceFromRecentLowPercent ?: 0.0)}%, " +
                    "shortDrift=${"%.2f".format(shortDriftPercent ?: 0.0)}%, " +
                    "rangeDrift=${"%.2f".format(rangeDriftPercent ?: 0.0)}%, " +
                    "volumeExpansion=${"%.2f".format(volumeExpansionRatio ?: 0.0)}, " +
                    "rangePosition=${"%.1f".format(rangePositionPercent)}%, " +
                    "greenCandles=${greenCandleCount ?: 0}, " +
                    "reasons=${reasons.joinToString("|")}"
    }

    fun evaluate(input: Input): Outcome {
        val measurements = measureLongReclaimExpansionOpportunity(input)

        if (!input.isEligibleForLongReclaimExpansionOpportunity()) {
            return Outcome(
                eligible = false,
                confirmed = false,
                persistentConfirmed = false,
                distanceFromRecentLowPercent = measurements.distanceFromLowPercent,
                shortDriftPercent = measurements.shortDriftPercent,
                rangeDriftPercent = measurements.rangeDriftPercent,
                volumeExpansionRatio = measurements.volumeExpansionRatio,
                rangePositionPercent = input.rangePositionPercent,
                greenCandleCount = measurements.greenCandleCount,
                reasons = listOf(Reason.NOT_BLOCKED_RANGE_LONG_RECLAIM_CANDIDATE.name),
            )
        }

        val confirmation = confirmLongReclaimExpansionOpportunity(measurements)

        return Outcome(
            eligible = true,
            confirmed = confirmation.confirmed,
            persistentConfirmed = confirmation.persistentConfirmed,
            distanceFromRecentLowPercent = measurements.distanceFromLowPercent,
            shortDriftPercent = measurements.shortDriftPercent,
            rangeDriftPercent = measurements.rangeDriftPercent,
            volumeExpansionRatio = measurements.volumeExpansionRatio,
            rangePositionPercent = input.rangePositionPercent,
            greenCandleCount = measurements.greenCandleCount,
            reasons = confirmation.reasons,
        )
    }

    enum class Reason {
        NOT_BLOCKED_RANGE_LONG_RECLAIM_CANDIDATE,
        MISSING_SHORT_DRIFT,
        MISSING_RANGE_DRIFT,
        MISSING_RECENT_LOW_DISTANCE,
        NOT_RECLAIMED_FROM_RECENT_LOW,
        SHORT_DRIFT_NOT_CONFIRMING,
        RANGE_DRIFT_NOT_CONFIRMING,
        NO_PARTICIPATION_CONFIRMATION,
        CONFIRMED_LONG_RECLAIM_EXPANSION_BEHAVIOR,
        PERSISTENT_LONG_RECLAIM_EXPANSION_BEHAVIOR,
    }
}

private fun LongReclaimExpansionOpportunityEvaluator.Input.isEligibleForLongReclaimExpansionOpportunity(): Boolean =
    signal == TradeSignal.WOULD_BUY &&
        marketRegime == MarketRegime.RANGE &&
        rangeBias in ELIGIBLE_RANGE_BIASES &&
        v3Verdict == EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH &&
        v3Reasons.any { it == EntryConfidenceV3Evaluator.ReasonCode.BUY_SHORT_DRIFT_AGAINST_SIGNAL.name }

private fun measureLongReclaimExpansionOpportunity(
    input: LongReclaimExpansionOpportunityEvaluator.Input,
): LongReclaimExpansionOpportunityMeasurements {
    val recentCandles = input.candles.sortedBy { it.closeTime }.takeLast(LOOKBACK_CANDLES)
    return LongReclaimExpansionOpportunityMeasurements(
        recentCandles = recentCandles,
        distanceFromLowPercent = distanceFromRecentLowPercent(input),
        shortDriftPercent = input.shortDriftPercent,
        rangeDriftPercent = driftPercent(recentCandles),
        volumeExpansionRatio = volumeExpansionRatio(recentCandles),
        greenCandleCount = recentCandles.count { it.close > it.open },
    )
}

private fun confirmLongReclaimExpansionOpportunity(
    measurements: LongReclaimExpansionOpportunityMeasurements,
): LongReclaimExpansionOpportunityConfirmation {
    val reasons = mutableListOf<String>()
    val confirmed =
        thresholdConfirmed(
            value = measurements.distanceFromLowPercent,
            threshold = MIN_DISTANCE_FROM_RECENT_LOW_PERCENT,
            missingReason = LongReclaimExpansionOpportunityEvaluator.Reason.MISSING_RECENT_LOW_DISTANCE,
            failedReason = LongReclaimExpansionOpportunityEvaluator.Reason.NOT_RECLAIMED_FROM_RECENT_LOW,
            reasons = reasons,
        ) &&
            thresholdConfirmed(
                value = measurements.shortDriftPercent,
                threshold = MIN_SHORT_DRIFT_PERCENT,
                missingReason = LongReclaimExpansionOpportunityEvaluator.Reason.MISSING_SHORT_DRIFT,
                failedReason = LongReclaimExpansionOpportunityEvaluator.Reason.SHORT_DRIFT_NOT_CONFIRMING,
                reasons = reasons,
            ) &&
            thresholdConfirmed(
                value = measurements.rangeDriftPercent,
                threshold = MIN_RANGE_DRIFT_PERCENT,
                missingReason = LongReclaimExpansionOpportunityEvaluator.Reason.MISSING_RANGE_DRIFT,
                failedReason = LongReclaimExpansionOpportunityEvaluator.Reason.RANGE_DRIFT_NOT_CONFIRMING,
                reasons = reasons,
            ) &&
            measurements.participationConfirmed(reasons)
    if (confirmed) {
        reasons += LongReclaimExpansionOpportunityEvaluator.Reason.CONFIRMED_LONG_RECLAIM_EXPANSION_BEHAVIOR.name
    }
    val persistentConfirmed = confirmed && measurements.recentCandles.hasPersistentParticipation()
    if (persistentConfirmed) {
        reasons += LongReclaimExpansionOpportunityEvaluator.Reason.PERSISTENT_LONG_RECLAIM_EXPANSION_BEHAVIOR.name
    }
    return LongReclaimExpansionOpportunityConfirmation(
        confirmed = confirmed,
        persistentConfirmed = persistentConfirmed,
        reasons = reasons,
    )
}

private fun LongReclaimExpansionOpportunityMeasurements.participationConfirmed(reasons: MutableList<String>): Boolean {
    val confirmed =
        greenCandleCount >= MIN_GREEN_CANDLE_COUNT ||
            (volumeExpansionRatio ?: 0.0) >= MIN_VOLUME_EXPANSION_RATIO
    if (!confirmed) {
        reasons += LongReclaimExpansionOpportunityEvaluator.Reason.NO_PARTICIPATION_CONFIRMATION.name
    }
    return confirmed
}

private fun thresholdConfirmed(
    value: Double?,
    threshold: Double,
    missingReason: LongReclaimExpansionOpportunityEvaluator.Reason,
    failedReason: LongReclaimExpansionOpportunityEvaluator.Reason,
    reasons: MutableList<String>,
): Boolean {
    val confirmed = value?.let { it >= threshold } ?: false
    if (value == null) reasons += missingReason.name
    if (value != null && !confirmed) reasons += failedReason.name
    return confirmed
}

private fun distanceFromRecentLowPercent(input: LongReclaimExpansionOpportunityEvaluator.Input): Double? {
    val recentLow = input.indicators.recentLow
    if (recentLow <= 0.0 || input.latestPrice <= 0.0) return null
    return ((input.latestPrice - recentLow) / recentLow) * PERCENT
}

private fun driftPercent(candles: List<Candle>): Double? {
    val firstClose = candles.firstOrNull()?.close?.toDouble()
    val lastClose = candles.lastOrNull()?.close?.toDouble()
    val validWindow = candles.size >= MIN_CANDLES
    val validFirstClose = firstClose != null && firstClose > 0.0
    return if (validWindow && validFirstClose && lastClose != null) {
        ((lastClose - firstClose) / firstClose) * PERCENT
    } else {
        null
    }
}

private fun volumeExpansionRatio(candles: List<Candle>): Double? {
    val previous = candles.dropLast(1)
    val averagePreviousVolume = previous.map { it.volume.toDouble() }.average()
    return averagePreviousVolume
        .takeIf { candles.size >= MIN_CANDLES && it > 0.0 }
        ?.let { candles.last().volume.toDouble() / it }
}

private fun List<Candle>.hasPersistentParticipation(): Boolean {
    val recent = takeLast(PERSISTENT_CONFIRMATION_CANDLES)
    if (recent.size < PERSISTENT_CONFIRMATION_CANDLES) return false

    val allGreen = recent.all { it.close > it.open }
    val closesRising =
        recent
            .zipWithNext()
            .all { (previous, current) -> current.close >= previous.close }
    return allGreen && closesRising
}

private data class LongReclaimExpansionOpportunityMeasurements(
    val recentCandles: List<Candle>,
    val distanceFromLowPercent: Double?,
    val shortDriftPercent: Double?,
    val rangeDriftPercent: Double?,
    val volumeExpansionRatio: Double?,
    val greenCandleCount: Int,
)

private data class LongReclaimExpansionOpportunityConfirmation(
    val confirmed: Boolean,
    val persistentConfirmed: Boolean,
    val reasons: List<String>,
)

private const val LOOKBACK_CANDLES = 5
private const val MIN_CANDLES = 3
private const val PERCENT = 100.0
private const val MIN_DISTANCE_FROM_RECENT_LOW_PERCENT = 0.25
private const val MIN_SHORT_DRIFT_PERCENT = 0.05
private const val MIN_RANGE_DRIFT_PERCENT = 0.20
private const val MIN_GREEN_CANDLE_COUNT = 3
private const val MIN_VOLUME_EXPANSION_RATIO = 1.20
private const val PERSISTENT_CONFIRMATION_CANDLES = 3
private val ELIGIBLE_RANGE_BIASES =
    setOf(
        RangeBias.RANGE_BEARISH_DRIFT,
        RangeBias.RANGE_BULLISH_DRIFT,
        RangeBias.RANGE_NEUTRAL,
    )
