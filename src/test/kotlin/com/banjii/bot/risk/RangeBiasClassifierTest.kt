package com.banjii.bot.risk

import com.banjii.bot.model.Candle
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

class RangeBiasClassifierTest {
    @Test
    fun `classifies bearish neutral and bullish prior drift`() {
        val now = Instant.parse("2026-06-13T12:00:00Z")

        assertThat(
            RangeBiasClassifier.classify(
                candles(priorClose = 101.0, latestClose = 100.0, latestAt = now),
            ),
        ).isEqualTo(RangeBias.RANGE_BEARISH_DRIFT)
        assertThat(
            RangeBiasClassifier.classify(
                candles(priorClose = 100.0, latestClose = 100.3, latestAt = now),
            ),
        ).isEqualTo(RangeBias.RANGE_NEUTRAL)
        assertThat(
            RangeBiasClassifier.classify(
                candles(priorClose = 100.0, latestClose = 101.0, latestAt = now),
            ),
        ).isEqualTo(RangeBias.RANGE_BULLISH_DRIFT)
    }

    @Test
    fun `returns null when lookback candle is unavailable`() {
        val now = Instant.parse("2026-06-13T12:00:00Z")

        assertThat(
            RangeBiasClassifier.classify(
                listOf(candle(closeAt = now, close = 100.0)),
            ),
        ).isNull()
    }

    private fun candles(
        priorClose: Double,
        latestClose: Double,
        latestAt: Instant,
    ): List<Candle> =
        listOf(
            candle(closeAt = latestAt.minus(Duration.ofHours(12)), close = priorClose),
            candle(closeAt = latestAt, close = latestClose),
        )

    private fun candle(
        closeAt: Instant,
        close: Double,
    ): Candle =
        Candle(
            openTime = closeAt.minus(Duration.ofMinutes(CANDLE_MINUTES)).toEpochMilli(),
            open = BigDecimal.valueOf(close),
            high = BigDecimal.valueOf(close),
            low = BigDecimal.valueOf(close),
            close = BigDecimal.valueOf(close),
            volume = BigDecimal.ONE,
            closeTime = closeAt.toEpochMilli(),
        )

    private companion object {
        const val CANDLE_MINUTES = 15L
    }
}
