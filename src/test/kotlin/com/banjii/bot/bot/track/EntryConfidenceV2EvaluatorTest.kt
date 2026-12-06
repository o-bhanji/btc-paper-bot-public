package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class EntryConfidenceV2EvaluatorTest {
    @Test
    fun `range bullish drift sell is downgraded from v1 baseline`() {
        val v1 = v1Outcome(signal = TradeSignal.WOULD_SELL, latestPrice = 61_800.0)

        val outcome =
            EntryConfidenceV2Evaluator.evaluate(
                EntryConfidenceV2Evaluator.Input(
                    signal = TradeSignal.WOULD_SELL,
                    marketRegime = MarketRegime.RANGE,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                    v1Outcome = v1,
                    trendStabilityScore = 58.0,
                    priorDriftPercent = 1.2,
                    shortDriftPercent = 0.3,
                ),
            )

        assertThat(v1.band).isEqualTo(EntryConfidenceV1Evaluator.Band.STRONG)
        assertThat(outcome.score).isLessThan(v1.score)
        assertThat(outcome.band).isEqualTo(EntryConfidenceV2Evaluator.Band.WEAK)
        assertThat(outcome.reasons).contains("SELL_RANGE_BULLISH_DRIFT_COUNTER_DRIFT_PENALTY")
        assertThat(outcome.v1StrongDowngraded).isTrue()
    }

    @Test
    fun `range bearish drift buy gets reversal and emerging structure credit`() {
        val v1 = v1Outcome(signal = TradeSignal.WOULD_BUY, latestPrice = 58_800.0, trendStabilityScore = 67.0)

        val outcome =
            EntryConfidenceV2Evaluator.evaluate(
                EntryConfidenceV2Evaluator.Input(
                    signal = TradeSignal.WOULD_BUY,
                    marketRegime = MarketRegime.RANGE,
                    rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                    v1Outcome = v1,
                    trendStabilityScore = 67.0,
                    priorDriftPercent = -1.0,
                    shortDriftPercent = -0.2,
                ),
            )

        assertThat(outcome.score).isGreaterThan(v1.score)
        assertThat(outcome.band).isGreaterThanOrEqualTo(EntryConfidenceV2Evaluator.Band.NEUTRAL)
        assertThat(outcome.reasons).contains(
            "BUY_RANGE_BEARISH_DRIFT_REVERSAL_CREDIT",
            "BUY_EMERGING_STRUCTURE_CREDIT",
        )
    }

    @Test
    fun `true trend down sell receives alignment credit`() {
        val v1 =
            v1Outcome(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.TREND_DOWN,
                latestPrice = 61_800.0,
            )

        val outcome =
            EntryConfidenceV2Evaluator.evaluate(
                EntryConfidenceV2Evaluator.Input(
                    signal = TradeSignal.WOULD_SELL,
                    marketRegime = MarketRegime.TREND_DOWN,
                    rangeBias = null,
                    v1Outcome = v1,
                    trendStabilityScore = 74.0,
                    priorDriftPercent = -1.4,
                    shortDriftPercent = -0.4,
                ),
            )

        assertThat(outcome.score).isGreaterThanOrEqualTo(v1.score)
        assertThat(outcome.band).isEqualTo(EntryConfidenceV2Evaluator.Band.STRONG)
        assertThat(outcome.reasons).contains("SELL_TRUE_TREND_DOWN_ALIGNMENT_CREDIT")
    }

    private fun v1Outcome(
        signal: TradeSignal,
        regime: MarketRegime = MarketRegime.RANGE,
        latestPrice: Double,
        trendStabilityScore: Double = 72.0,
    ): EntryConfidenceV1Evaluator.Outcome {
        val v0 =
            EntryConfidenceEvaluator.evaluate(
                EntryConfidenceEvaluator.Input(
                    signal = signal,
                    marketRegime = regime,
                    indicators =
                        MarketIndicators(
                            sma20 = 60_000.0,
                            volatilityPercent = 1.0,
                            recentHigh = 62_000.0,
                            recentLow = 58_000.0,
                        ),
                    latestPrice = latestPrice,
                    volatilityThresholdPercent = 2.0,
                ),
            )
        return EntryConfidenceV1Evaluator.evaluate(
            EntryConfidenceV1Evaluator.Input(
                signal = signal,
                v0Outcome = v0,
                trendStabilityScore = trendStabilityScore,
                trendStabilityMinScore = 70.0,
            ),
        )
    }
}
