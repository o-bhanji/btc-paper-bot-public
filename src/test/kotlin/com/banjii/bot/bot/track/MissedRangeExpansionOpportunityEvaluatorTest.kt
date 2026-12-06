package com.banjii.bot.bot.track

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class MissedRangeExpansionOpportunityEvaluatorTest {
    @Test
    fun `confirms hold range upper edge when breakout has follow through`() {
        val outcome =
            MissedRangeExpansionOpportunityEvaluator.evaluate(
                input(
                    latestPrice = 100.0,
                    recentHigh = 100.0,
                    rangePositionPercent = 92.0,
                    shortDriftPercent = 0.18,
                    closes = listOf(99.5, 99.7, 99.9, 100.1, 100.3),
                    volumes = listOf(10.0, 11.0, 10.0, 12.0, 20.0),
                ),
            )

        assertThat(outcome.eligible).isTrue()
        assertThat(outcome.confirmed).isTrue()
        assertThat(outcome.persistentConfirmed).isTrue()
        assertThat(outcome.reasons).contains("CONFIRMED_RANGE_EXPANSION_BEHAVIOR")
        assertThat(outcome.reasons).contains("PERSISTENT_RANGE_EXPANSION_BEHAVIOR")
        assertThat(outcome.breakoutDistancePercent).isCloseTo(0.0, offset(0.000001))
        assertThat(outcome.rangeDriftPercent).isCloseTo(0.804020, offset(0.000001))
    }

    @Test
    fun `confirms but does not persist when recent participation is not repeated`() {
        val outcome =
            MissedRangeExpansionOpportunityEvaluator.evaluate(
                input(
                    latestPrice = 100.0,
                    recentHigh = 100.0,
                    rangePositionPercent = 92.0,
                    shortDriftPercent = 0.18,
                    closes = listOf(99.5, 99.7, 99.9, 100.1, 100.3),
                    volumes = listOf(10.0, 11.0, 10.0, 12.0, 20.0),
                    greenCandles = listOf(true, true, true, false, true),
                ),
            )

        assertThat(outcome.eligible).isTrue()
        assertThat(outcome.confirmed).isTrue()
        assertThat(outcome.persistentConfirmed).isFalse()
        assertThat(outcome.reasons).contains("CONFIRMED_RANGE_EXPANSION_BEHAVIOR")
        assertThat(outcome.reasons).doesNotContain("PERSISTENT_RANGE_EXPANSION_BEHAVIOR")
    }

    @Test
    fun `does not confirm when upper edge hold lacks follow through`() {
        val outcome =
            MissedRangeExpansionOpportunityEvaluator.evaluate(
                input(
                    latestPrice = 99.7,
                    recentHigh = 100.0,
                    rangePositionPercent = 80.0,
                    shortDriftPercent = -0.03,
                    closes = listOf(99.5, 99.4, 99.6, 99.5, 99.7),
                    volumes = listOf(10.0, 11.0, 10.0, 12.0, 9.0),
                    greenCandles = listOf(false, false, false, false, false),
                ),
            )

        assertThat(outcome.eligible).isTrue()
        assertThat(outcome.confirmed).isFalse()
        assertThat(outcome.persistentConfirmed).isFalse()
        assertThat(outcome.reasons).contains(
            "NOT_NEAR_RECENT_HIGH",
            "SHORT_DRIFT_NOT_CONFIRMING",
            "RANGE_DRIFT_NOT_CONFIRMING",
            "NO_PARTICIPATION_CONFIRMATION",
        )
    }

    @Test
    fun `ignores non hold range upper edge cases`() {
        val outcome =
            MissedRangeExpansionOpportunityEvaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_BUY,
                    latestPrice = 100.0,
                    recentHigh = 100.0,
                    rangePositionPercent = 92.0,
                    shortDriftPercent = 0.18,
                    closes = listOf(99.5, 99.7, 99.9, 100.1, 100.3),
                    volumes = listOf(10.0, 11.0, 10.0, 12.0, 20.0),
                ),
            )

        assertThat(outcome.eligible).isFalse()
        assertThat(outcome.confirmed).isFalse()
        assertThat(outcome.persistentConfirmed).isFalse()
        assertThat(outcome.reasons).containsExactly("NOT_HOLD_RANGE_UPPER_EDGE")
    }

    private fun input(
        signal: TradeSignal = TradeSignal.HOLD,
        latestPrice: Double,
        recentHigh: Double,
        rangePositionPercent: Double,
        shortDriftPercent: Double,
        closes: List<Double>,
        volumes: List<Double>,
        greenCandles: List<Boolean> = closes.map { true },
    ): MissedRangeExpansionOpportunityEvaluator.Input =
        MissedRangeExpansionOpportunityEvaluator.Input(
            signal = signal,
            marketRegime = MarketRegime.RANGE,
            latestPrice = latestPrice,
            indicators =
                MarketIndicators(
                    sma20 = 99.0,
                    volatilityPercent = 0.4,
                    recentHigh = recentHigh,
                    recentLow = 95.0,
                ),
            candles =
                closes.mapIndexed { index, close ->
                    candle(
                        close = close,
                        volume = volumes[index],
                        closeTime = 1_000L + index * 300_000L,
                        green = greenCandles[index],
                    )
                },
            rangePositionPercent = rangePositionPercent,
            shortDriftPercent = shortDriftPercent,
        )

    private fun candle(
        close: Double,
        volume: Double,
        closeTime: Long,
        green: Boolean,
    ): Candle =
        Candle(
            openTime = closeTime - 300_000L,
            open = BigDecimal.valueOf(if (green) close - 0.2 else close + 0.2),
            high = BigDecimal.valueOf(close + 0.3),
            low = BigDecimal.valueOf(close - 0.4),
            close = BigDecimal.valueOf(close),
            volume = BigDecimal.valueOf(volume),
            closeTime = closeTime,
        )
}
