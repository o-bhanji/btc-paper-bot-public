package com.banjii.bot.research

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant

class TrendContextTelemetryCalculatorTest {
    @Test
    fun `calculates raw trend context from interval-derived windows`() {
        val start = Instant.parse("2026-06-13T00:00:00Z")
        val candles =
            (0..48).map { index ->
                candle(
                    closeTime = start.plusSeconds(index * FIFTEEN_MINUTES_SECONDS).toEpochMilli(),
                    close = 100.0 + index,
                    high = 101.0 + index,
                    low = 99.0 + index,
                )
            }

        val telemetry =
            TrendContextTelemetryCalculator.calculate(
                candles = candles,
                indicators =
                    MarketIndicators(
                        sma20 = 120.0,
                        volatilityPercent = 1.5,
                        recentHigh = 150.0,
                        recentLow = 90.0,
                    ),
                regime = MarketRegime.TREND_UP,
                latestPrice = 148.0,
                interval = "15m",
            )

        assertThat(telemetry.priorDriftPercent).isCloseTo(48.0, within(0.0001))
        assertThat(telemetry.shortDriftPercent).isCloseTo(12.1212, within(0.0001))
        assertThat(telemetry.smaDistancePercent).isCloseTo(23.3333, within(0.0001))
        assertThat(telemetry.pullbackDepthPercent).isCloseTo(0.6711, within(0.0001))
        assertThat(telemetry.trendAgeCandles).isEqualTo(48)
    }

    @Test
    fun `returns null trend-only fields outside trend regimes`() {
        val start = Instant.parse("2026-06-13T00:00:00Z")
        val candles =
            listOf(
                candle(closeTime = start.toEpochMilli(), close = 100.0),
                candle(closeTime = start.plusSeconds(FIFTEEN_MINUTES_SECONDS).toEpochMilli(), close = 101.0),
            )

        val telemetry =
            TrendContextTelemetryCalculator.calculate(
                candles = candles,
                indicators =
                    MarketIndicators(
                        sma20 = 100.0,
                        volatilityPercent = 1.5,
                        recentHigh = 101.0,
                        recentLow = 99.0,
                    ),
                regime = MarketRegime.RANGE,
                latestPrice = 101.0,
                interval = "15m",
            )

        assertThat(telemetry.pullbackDepthPercent).isNull()
        assertThat(telemetry.trendAgeCandles).isNull()
    }

    @Test
    fun `computes 72h drift and range width when the candle window covers 72 hours`() {
        val telemetry = calculateOver(candleCount = 300)

        assertThat(telemetry.longDriftPercent).isCloseTo(259.4595, within(0.0001))
        assertThat(telemetry.rangeWidthPercent).isCloseTo(5.8047, within(0.0001))
        assertThat(telemetry.candleCount).isEqualTo(300)
    }

    @Test
    fun `leaves 72h drift null at exactly 288 candles because the span is 71 hours 45`() {
        // 288 candles at 15m span (288 - 1) * 15m = 71.75h, not 72h, so the lookback falls one
        // candle short and yields null. CANDLE_LIMIT was set to 300 for margin because of this;
        // 289 resolves but sits exactly on the boundary, where one missing candle breaks it.
        assertThat(calculateOver(candleCount = 288).longDriftPercent).isNull()
        assertThat(calculateOver(candleCount = 289).longDriftPercent).isNotNull()
    }

    @Test
    fun `leaves 72h drift null when the window is only the default 100 candles`() {
        // The regression that matters: assets still on CANDLE_LIMIT=100 have ~25h of history, so
        // the multi-day value must be absent rather than quietly computed over a shorter window.
        val telemetry = calculateOver(candleCount = 100)

        assertThat(telemetry.longDriftPercent).isNull()
        assertThat(telemetry.candleCount).isEqualTo(100)
        // Shorter-window fields still populate, so a null long drift is not a total failure.
        assertThat(telemetry.priorDriftPercent).isNotNull()
        assertThat(telemetry.rangeWidthPercent).isNotNull()
    }

    @Test
    fun `leaves range width null when there are fewer candles than the indicator window`() {
        val telemetry = calculateOver(candleCount = 19)

        assertThat(telemetry.rangeWidthPercent).isNull()
        assertThat(telemetry.candleCount).isEqualTo(19)
    }

    private fun calculateOver(candleCount: Int): TrendContextTelemetry {
        val start = Instant.parse("2026-06-13T00:00:00Z")
        val candles =
            (0 until candleCount).map { index ->
                candle(
                    closeTime = start.plusSeconds(index * FIFTEEN_MINUTES_SECONDS).toEpochMilli(),
                    close = 100.0 + index,
                    high = 102.0 + index,
                    low = 99.0 + index,
                )
            }
        return TrendContextTelemetryCalculator.calculate(
            candles = candles,
            indicators =
                MarketIndicators(
                    sma20 = 120.0,
                    volatilityPercent = 1.5,
                    recentHigh = 150.0,
                    recentLow = 90.0,
                ),
            regime = MarketRegime.RANGE,
            latestPrice = 100.0 + (candleCount - 1),
            interval = "15m",
        )
    }

    private fun candle(
        closeTime: Long,
        close: Double,
        high: Double = close,
        low: Double = close,
    ): Candle =
        Candle(
            openTime = closeTime - FIFTEEN_MINUTES_MILLIS,
            open = BigDecimal.valueOf(close),
            high = BigDecimal.valueOf(high),
            low = BigDecimal.valueOf(low),
            close = BigDecimal.valueOf(close),
            volume = BigDecimal.ONE,
            closeTime = closeTime,
        )

    private companion object {
        const val FIFTEEN_MINUTES_SECONDS = 15L * 60L
        const val FIFTEEN_MINUTES_MILLIS = FIFTEEN_MINUTES_SECONDS * 1000L
    }
}
