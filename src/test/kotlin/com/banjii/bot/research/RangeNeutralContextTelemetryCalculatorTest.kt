package com.banjii.bot.research

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class RangeNeutralContextTelemetryCalculatorTest {
    @Test
    fun `classifies lower edge breakdown`() {
        val telemetry =
            calculate(
                signal = TradeSignal.WOULD_BUY,
                rangePositionPercent = 18.0,
                candles =
                    listOf(
                        candle(open = 100.5, high = 101.0, low = 99.8, close = 100.0),
                        candle(open = 100.0, high = 100.2, low = 99.4, close = 99.5),
                        candle(open = 99.5, high = 99.6, low = 98.9, close = 99.0),
                        candle(open = 99.0, high = 99.1, low = 98.5, close = 98.6),
                        candle(open = 98.6, high = 98.7, low = 98.0, close = 98.2),
                    ),
            )

        assertThat(telemetry?.context).isEqualTo(RangeNeutralContext.LOWER_EDGE_BREAKDOWN)
        assertThat(telemetry?.redCandleCount).isEqualTo(5)
    }

    @Test
    fun `classifies lower edge stabilizing when latest candle rejects lower wick`() {
        val telemetry =
            calculate(
                signal = TradeSignal.WOULD_BUY,
                rangePositionPercent = 20.0,
                candles =
                    listOf(
                        candle(open = 100.0, high = 100.2, low = 99.4, close = 99.8),
                        candle(open = 99.8, high = 100.0, low = 99.2, close = 99.6),
                        candle(open = 99.6, high = 99.8, low = 99.1, close = 99.5),
                        candle(open = 99.5, high = 99.7, low = 99.0, close = 99.4),
                        candle(open = 99.4, high = 100.2, low = 96.8, close = 100.0),
                    ),
            )

        assertThat(telemetry?.context).isEqualTo(RangeNeutralContext.LOWER_EDGE_STABILIZING)
        assertThat(telemetry?.lowerWickPercent).isGreaterThan(35.0)
    }

    @Test
    fun `classifies upper edge breakout`() {
        val telemetry =
            calculate(
                signal = TradeSignal.WOULD_SELL,
                rangePositionPercent = 84.0,
                candles =
                    listOf(
                        candle(open = 100.0, high = 100.6, low = 99.8, close = 100.5),
                        candle(open = 100.5, high = 101.1, low = 100.3, close = 101.0),
                        candle(open = 101.0, high = 101.6, low = 100.8, close = 101.5),
                        candle(open = 101.5, high = 102.1, low = 101.3, close = 102.0),
                        candle(open = 102.0, high = 102.6, low = 101.8, close = 102.5),
                    ),
            )

        assertThat(telemetry?.context).isEqualTo(RangeNeutralContext.UPPER_EDGE_BREAKOUT)
        assertThat(telemetry?.greenCandleCount).isEqualTo(5)
    }

    @Test
    fun `classifies upper edge rejection when latest candle rejects upper wick`() {
        val telemetry =
            calculate(
                signal = TradeSignal.WOULD_SELL,
                rangePositionPercent = 82.0,
                candles =
                    listOf(
                        candle(open = 100.0, high = 100.5, low = 99.8, close = 100.3),
                        candle(open = 100.3, high = 100.8, low = 100.1, close = 100.6),
                        candle(open = 100.6, high = 101.0, low = 100.4, close = 100.7),
                        candle(open = 100.7, high = 101.0, low = 100.5, close = 100.8),
                        candle(open = 100.8, high = 104.0, low = 100.5, close = 100.9),
                    ),
            )

        assertThat(telemetry?.context).isEqualTo(RangeNeutralContext.UPPER_EDGE_REJECTION)
        assertThat(telemetry?.upperWickPercent).isGreaterThan(35.0)
    }

    private fun calculate(
        signal: TradeSignal,
        rangePositionPercent: Double,
        candles: List<Candle>,
    ): RangeNeutralContextTelemetry? =
        RangeNeutralContextTelemetryCalculator.calculate(
            RangeNeutralContextTelemetryCalculator.Input(
                signal = signal,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_NEUTRAL,
                candles = candles.mapIndexed { index, candle -> candle.copy(closeTime = index.toLong()) },
                indicators =
                    MarketIndicators(
                        sma20 = 100.0,
                        volatilityPercent = 1.0,
                        recentHigh = 105.0,
                        recentLow = 95.0,
                    ),
                latestPrice = candles.last().close.toDouble(),
                rangePositionPercent = rangePositionPercent,
            ),
        )

    private fun candle(
        open: Double,
        high: Double,
        low: Double,
        close: Double,
    ): Candle =
        Candle(
            openTime = 0L,
            open = BigDecimal.valueOf(open),
            high = BigDecimal.valueOf(high),
            low = BigDecimal.valueOf(low),
            close = BigDecimal.valueOf(close),
            volume = BigDecimal.TEN,
            closeTime = 0L,
        )
}
