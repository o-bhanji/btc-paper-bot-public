package com.banjii.bot.risk

import com.banjii.bot.model.Candle
import java.time.Duration
import java.time.Instant

enum class RangeBias {
    RANGE_BEARISH_DRIFT,
    RANGE_NEUTRAL,
    RANGE_BULLISH_DRIFT,
}

object RangeBiasClassifier {
    fun classify(candles: List<Candle>): RangeBias? =
        candles.maxByOrNull { it.closeTime }?.let { latestCandle ->
            latestCandle.toRangeBias(candles)
        }

    private fun Candle.toRangeBias(candles: List<Candle>): RangeBias? {
        val lookbackAt = Instant.ofEpochMilli(closeTime).minus(LOOKBACK)
        val priorCandle =
            candles
                .filter { Instant.ofEpochMilli(it.closeTime) <= lookbackAt }
                .maxByOrNull { it.closeTime }
        val priorClose = priorCandle?.close?.toDouble()
        val driftPercent =
            if (priorClose != null && priorClose > 0.0) {
                ((close.toDouble() - priorClose) / priorClose) * PERCENT
            } else {
                null
            }
        return driftPercent?.toRangeBias()
    }

    private fun Double.toRangeBias(): RangeBias =
        when {
            this <= BEARISH_DRIFT_MAX_PERCENT -> RangeBias.RANGE_BEARISH_DRIFT
            this >= BULLISH_DRIFT_MIN_PERCENT -> RangeBias.RANGE_BULLISH_DRIFT
            else -> RangeBias.RANGE_NEUTRAL
        }

    private const val LOOKBACK_HOURS = 12L
    private val LOOKBACK: Duration = Duration.ofHours(LOOKBACK_HOURS)
    private const val BEARISH_DRIFT_MAX_PERCENT = -0.5
    private const val BULLISH_DRIFT_MIN_PERCENT = 0.5
    private const val PERCENT = 100.0
}
