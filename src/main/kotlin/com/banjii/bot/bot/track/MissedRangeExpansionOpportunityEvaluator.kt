package com.banjii.bot.bot.track

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal

object MissedRangeExpansionOpportunityEvaluator {
    data class Input(
        val signal: TradeSignal,
        val marketRegime: MarketRegime,
        val latestPrice: Double,
        val indicators: MarketIndicators,
        val candles: List<Candle>,
        val rangePositionPercent: Double,
        val shortDriftPercent: Double?,
    )

    data class Outcome(
        val eligible: Boolean,
        val confirmed: Boolean,
        val persistentConfirmed: Boolean,
        val breakoutDistancePercent: Double?,
        val shortDriftPercent: Double?,
        val rangeDriftPercent: Double?,
        val volumeExpansionRatio: Double?,
        val rangePositionPercent: Double,
        val reasons: List<String>,
    ) {
        val summary: String
            get() =
                "eligible=$eligible, confirmed=$confirmed, " +
                    "persistentConfirmed=$persistentConfirmed, " +
                    "breakoutDistance=${"%.2f".format(breakoutDistancePercent ?: 0.0)}%, " +
                    "shortDrift=${"%.2f".format(shortDriftPercent ?: 0.0)}%, " +
                    "rangeDrift=${"%.2f".format(rangeDriftPercent ?: 0.0)}%, " +
                    "volumeExpansion=${"%.2f".format(volumeExpansionRatio ?: 0.0)}, " +
                    "rangePosition=${"%.1f".format(rangePositionPercent)}%, " +
                    "reasons=${reasons.joinToString("|")}"
    }

    fun evaluate(input: Input): Outcome {
        val recentCandles = input.candles.sortedBy { it.closeTime }.takeLast(LOOKBACK_CANDLES)
        val rangeDrift = driftPercent(recentCandles)
        val volumeExpansion = volumeExpansionRatio(recentCandles)
        val breakoutDistance = breakoutDistancePercent(input)

        if (!input.isEligible()) {
            return Outcome(
                eligible = false,
                confirmed = false,
                persistentConfirmed = false,
                breakoutDistancePercent = breakoutDistance,
                shortDriftPercent = input.shortDriftPercent,
                rangeDriftPercent = rangeDrift,
                volumeExpansionRatio = volumeExpansion,
                rangePositionPercent = input.rangePositionPercent,
                reasons = listOf(Reason.NOT_HOLD_RANGE_UPPER_EDGE.name),
            )
        }

        val reasons = mutableListOf<String>()
        val nearOrAboveHigh =
            breakoutDistance
                ?.also {
                    if (it < MIN_BREAKOUT_DISTANCE_PERCENT) {
                        reasons += Reason.NOT_NEAR_RECENT_HIGH.name
                    }
                }?.let { it >= MIN_BREAKOUT_DISTANCE_PERCENT }
                ?: false.also { reasons += Reason.MISSING_RECENT_HIGH_DISTANCE.name }
        val shortDriftConfirmed =
            input.shortDriftPercent
                ?.also {
                    if (it < MIN_SHORT_DRIFT_PERCENT) {
                        reasons += Reason.SHORT_DRIFT_NOT_CONFIRMING.name
                    }
                }?.let { it >= MIN_SHORT_DRIFT_PERCENT }
                ?: false.also { reasons += Reason.MISSING_SHORT_DRIFT.name }
        val rangeDriftConfirmed =
            rangeDrift
                ?.also {
                    if (it < MIN_RANGE_DRIFT_PERCENT) {
                        reasons += Reason.RANGE_DRIFT_NOT_CONFIRMING.name
                    }
                }?.let { it >= MIN_RANGE_DRIFT_PERCENT }
                ?: false.also { reasons += Reason.MISSING_RANGE_DRIFT.name }
        val participationConfirmed =
            recentCandles.count { it.close > it.open } >= MIN_GREEN_CANDLE_COUNT ||
                (volumeExpansion ?: 0.0) >= MIN_VOLUME_EXPANSION_RATIO
        if (!participationConfirmed) reasons += Reason.NO_PARTICIPATION_CONFIRMATION.name

        val confirmed = nearOrAboveHigh && shortDriftConfirmed && rangeDriftConfirmed && participationConfirmed
        if (confirmed) reasons += Reason.CONFIRMED_RANGE_EXPANSION_BEHAVIOR.name
        val persistentConfirmed = confirmed && recentCandles.hasPersistentParticipation()
        if (persistentConfirmed) reasons += Reason.PERSISTENT_RANGE_EXPANSION_BEHAVIOR.name

        return Outcome(
            eligible = true,
            confirmed = confirmed,
            persistentConfirmed = persistentConfirmed,
            breakoutDistancePercent = breakoutDistance,
            shortDriftPercent = input.shortDriftPercent,
            rangeDriftPercent = rangeDrift,
            volumeExpansionRatio = volumeExpansion,
            rangePositionPercent = input.rangePositionPercent,
            reasons = reasons,
        )
    }

    private fun Input.isEligible(): Boolean =
        signal == TradeSignal.HOLD &&
            marketRegime == MarketRegime.RANGE &&
            rangePositionPercent >= MIN_ELIGIBLE_RANGE_POSITION_PERCENT

    private fun breakoutDistancePercent(input: Input): Double? {
        val recentHigh = input.indicators.recentHigh
        if (recentHigh <= 0.0 || input.latestPrice <= 0.0) return null
        return ((input.latestPrice - recentHigh) / recentHigh) * PERCENT
    }

    private fun driftPercent(candles: List<Candle>): Double? {
        if (candles.size < MIN_CANDLES) return null
        val firstClose = candles.first().close.toDouble()
        val lastClose = candles.last().close.toDouble()
        if (firstClose <= 0.0) return null
        return ((lastClose - firstClose) / firstClose) * PERCENT
    }

    private fun volumeExpansionRatio(candles: List<Candle>): Double? {
        if (candles.size < MIN_CANDLES) return null
        val previous = candles.dropLast(1)
        val averagePreviousVolume = previous.map { it.volume.toDouble() }.average()
        if (averagePreviousVolume <= 0.0) return null
        return candles.last().volume.toDouble() / averagePreviousVolume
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

    enum class Reason {
        NOT_HOLD_RANGE_UPPER_EDGE,
        MISSING_SHORT_DRIFT,
        MISSING_RANGE_DRIFT,
        MISSING_RECENT_HIGH_DISTANCE,
        NOT_NEAR_RECENT_HIGH,
        SHORT_DRIFT_NOT_CONFIRMING,
        RANGE_DRIFT_NOT_CONFIRMING,
        NO_PARTICIPATION_CONFIRMATION,
        CONFIRMED_RANGE_EXPANSION_BEHAVIOR,
        PERSISTENT_RANGE_EXPANSION_BEHAVIOR,
    }

    private const val LOOKBACK_CANDLES = 5
    private const val MIN_CANDLES = 3
    private const val PERCENT = 100.0
    private const val MIN_ELIGIBLE_RANGE_POSITION_PERCENT = 75.0
    private const val MIN_BREAKOUT_DISTANCE_PERCENT = -0.05
    private const val MIN_SHORT_DRIFT_PERCENT = 0.10
    private const val MIN_RANGE_DRIFT_PERCENT = 0.25
    private const val MIN_GREEN_CANDLE_COUNT = 3
    private const val MIN_VOLUME_EXPANSION_RATIO = 1.25
    private const val PERSISTENT_CONFIRMATION_CANDLES = 3
}
