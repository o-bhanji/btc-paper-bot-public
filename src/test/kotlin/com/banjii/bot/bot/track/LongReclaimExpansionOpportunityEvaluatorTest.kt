package com.banjii.bot.bot.track

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class LongReclaimExpansionOpportunityEvaluatorTest {
    @Test
    fun `confirms blocked range buy when reclaim has drift and participation`() {
        val outcome =
            LongReclaimExpansionOpportunityEvaluator.evaluate(
                input(
                    scenario =
                        Scenario(
                            latestPrice = 100.4,
                            recentLow = 99.8,
                            shortDriftPercent = 0.08,
                            closes = listOf(99.9, 100.0, 100.1, 100.3, 100.5),
                            volumes = listOf(10.0, 10.0, 11.0, 12.0, 16.0),
                        ),
                ),
            )

        assertThat(outcome.eligible).isTrue()
        assertThat(outcome.confirmed).isTrue()
        assertThat(outcome.persistentConfirmed).isTrue()
        assertThat(outcome.reasons).contains("CONFIRMED_LONG_RECLAIM_EXPANSION_BEHAVIOR")
        assertThat(outcome.reasons).contains("PERSISTENT_LONG_RECLAIM_EXPANSION_BEHAVIOR")
        assertThat(outcome.distanceFromRecentLowPercent).isCloseTo(0.601202, offset(0.000001))
        assertThat(outcome.rangeDriftPercent).isCloseTo(0.600601, offset(0.000001))
    }

    @Test
    fun `keeps blocked range buy unconfirmed when reclaim lacks short drift`() {
        val outcome =
            LongReclaimExpansionOpportunityEvaluator.evaluate(
                input(
                    scenario =
                        Scenario(
                            latestPrice = 100.4,
                            recentLow = 99.8,
                            shortDriftPercent = -0.12,
                            closes = listOf(99.9, 100.0, 100.1, 100.3, 100.5),
                            volumes = listOf(10.0, 10.0, 11.0, 12.0, 16.0),
                        ),
                ),
            )

        assertThat(outcome.eligible).isTrue()
        assertThat(outcome.confirmed).isFalse()
        assertThat(outcome.persistentConfirmed).isFalse()
        assertThat(outcome.reasons).contains("SHORT_DRIFT_NOT_CONFIRMING")
    }

    @Test
    fun `ignores buy rows that were not blocked by weak follow through`() {
        val outcome =
            LongReclaimExpansionOpportunityEvaluator.evaluate(
                input(
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    scenario =
                        Scenario(
                            latestPrice = 100.4,
                            recentLow = 99.8,
                            shortDriftPercent = 0.08,
                            closes = listOf(99.9, 100.0, 100.1, 100.3, 100.5),
                            volumes = listOf(10.0, 10.0, 11.0, 12.0, 16.0),
                        ),
                ),
            )

        assertThat(outcome.eligible).isFalse()
        assertThat(outcome.confirmed).isFalse()
        assertThat(outcome.reasons).containsExactly("NOT_BLOCKED_RANGE_LONG_RECLAIM_CANDIDATE")
    }

    @Test
    fun `ignores sell rows`() {
        val outcome =
            LongReclaimExpansionOpportunityEvaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_SELL,
                    scenario =
                        Scenario(
                            latestPrice = 100.4,
                            recentLow = 99.8,
                            shortDriftPercent = 0.08,
                            closes = listOf(99.9, 100.0, 100.1, 100.3, 100.5),
                            volumes = listOf(10.0, 10.0, 11.0, 12.0, 16.0),
                        ),
                ),
            )

        assertThat(outcome.eligible).isFalse()
        assertThat(outcome.confirmed).isFalse()
        assertThat(outcome.reasons).containsExactly("NOT_BLOCKED_RANGE_LONG_RECLAIM_CANDIDATE")
    }

    private fun input(
        signal: TradeSignal = TradeSignal.WOULD_BUY,
        rangeBias: RangeBias = RangeBias.RANGE_BEARISH_DRIFT,
        v3Verdict: EntryConfidenceV3Evaluator.Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
        scenario: Scenario,
    ): LongReclaimExpansionOpportunityEvaluator.Input =
        LongReclaimExpansionOpportunityEvaluator.Input(
            signal = signal,
            marketRegime = MarketRegime.RANGE,
            rangeBias = rangeBias,
            latestPrice = scenario.latestPrice,
            indicators =
                MarketIndicators(
                    sma20 = 100.0,
                    volatilityPercent = 0.4,
                    recentHigh = 101.0,
                    recentLow = scenario.recentLow,
                ),
            candles =
                scenario.closes.mapIndexed { index, close ->
                    candle(
                        close = close,
                        volume = scenario.volumes[index],
                        closeTime = 1_000L + index * 300_000L,
                        green = scenario.greenCandles[index],
                    )
                },
            rangePositionPercent = 48.0,
            v3Verdict = v3Verdict,
            v3Reasons = listOf(EntryConfidenceV3Evaluator.ReasonCode.BUY_SHORT_DRIFT_AGAINST_SIGNAL.name),
            shortDriftPercent = scenario.shortDriftPercent,
        )

    private data class Scenario(
        val latestPrice: Double,
        val recentLow: Double,
        val shortDriftPercent: Double,
        val closes: List<Double>,
        val volumes: List<Double>,
        val greenCandles: List<Boolean> = closes.map { true },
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
