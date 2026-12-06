package com.banjii.bot.strategy.core

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class StrategyEngineTest {
    private val strategyEngine = StrategyEngine()

    @Test
    fun `range price near lower zone returns would buy`() {
        val decision =
            strategyEngine.generateSignal(
                latestClose = 94.0,
                indicators = rangeIndicators(),
                regime = MarketRegime.RANGE,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(decision.reason).isEqualTo("Price near lower range zone")
        assertThat(decision.lowerZone).isEqualTo(95.0)
        assertThat(decision.upperZone).isEqualTo(105.0)
        assertThat(decision.rangePositionPercent).isEqualTo(20.0)
    }

    @Test
    fun `range lower zone buy holds during active downside momentum`() {
        val decision =
            strategyEngine.generateSignal(
                latestClose = 93.0,
                indicators = rangeIndicators(),
                regime = MarketRegime.RANGE,
                candles =
                    candles(
                        100.0 to 99.4,
                        99.4 to 97.8,
                        97.8 to 95.2,
                        95.2 to 93.0,
                    ),
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo("Lower range buy blocked by active downside momentum")
    }

    @Test
    fun `range lower zone buy remains allowed after downside stabilizes`() {
        val decision =
            strategyEngine.generateSignal(
                latestClose = 94.0,
                indicators = rangeIndicators(),
                regime = MarketRegime.RANGE,
                candles =
                    candles(
                        100.0 to 97.5,
                        97.5 to 94.0,
                        94.0 to 93.8,
                        93.8 to 94.0,
                    ),
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(decision.reason).isEqualTo("Price near lower range zone")
    }

    @Test
    fun `range price near upper zone returns would sell`() {
        val decision =
            strategyEngine.generateSignal(
                latestClose = 106.0,
                indicators = rangeIndicators(),
                regime = MarketRegime.RANGE,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.WOULD_SELL)
        assertThat(decision.reason).isEqualTo("Price near upper range zone")
    }

    @Test
    fun `range price near upper zone holds in bullish range drift`() {
        val decision =
            strategyEngine.generateSignal(
                latestClose = 106.0,
                indicators = rangeIndicators(),
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo("Upper range sell suppressed by bullish range drift")
        assertThat(decision.upperZone).isEqualTo(105.0)
        assertThat(decision.rangePositionPercent).isEqualTo(80.0)
    }

    @Test
    fun `range price near upper zone still sells in neutral range drift`() {
        val decision =
            strategyEngine.generateSignal(
                latestClose = 106.0,
                indicators = rangeIndicators(),
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_NEUTRAL,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.WOULD_SELL)
        assertThat(decision.reason).isEqualTo("Price near upper range zone")
    }

    @Test
    fun `range middle price returns hold`() {
        val decision =
            strategyEngine.generateSignal(
                latestClose = 100.0,
                indicators = rangeIndicators(),
                regime = MarketRegime.RANGE,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo("Price is in middle of range")
        assertThat(decision.rangePositionPercent).isEqualTo(50.0)
    }

    @Test
    fun `high volatility returns pause grid`() {
        val decision =
            strategyEngine.generateSignal(
                latestClose = 100.0,
                indicators = rangeIndicators(),
                regime = MarketRegime.HIGH_VOLATILITY,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.PAUSE_GRID)
        assertThat(decision.reason).isEqualTo("Grid paused due to high volatility")
    }

    @Test
    fun `trend up returns pause grid`() {
        val decision =
            strategyEngine.generateSignal(
                latestClose = 100.0,
                indicators = rangeIndicators(),
                regime = MarketRegime.TREND_UP,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.PAUSE_GRID)
        assertThat(decision.reason).isEqualTo("Grid paused due to trend up")
    }

    @Test
    fun `trend down returns hold`() {
        val decision =
            strategyEngine.generateSignal(
                latestClose = 100.0,
                indicators = rangeIndicators(),
                regime = MarketRegime.TREND_DOWN,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo("Holding due to trend down")
    }

    private fun rangeIndicators(): MarketIndicators =
        MarketIndicators(
            sma20 = 100.0,
            volatilityPercent = 1.0,
            recentHigh = 110.0,
            recentLow = 90.0,
        )

    private fun candles(vararg prices: Pair<Double, Double>): List<Candle> =
        prices.mapIndexed { index, (open, close) ->
            Candle(
                openTime = index.toLong(),
                open = open.toBigDecimal(),
                high = maxOf(open, close).toBigDecimal(),
                low = minOf(open, close).toBigDecimal(),
                close = close.toBigDecimal(),
                volume = BigDecimal.ONE,
                closeTime = index.toLong(),
            )
        }
}
