package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class EntryConfidenceV1EvaluatorTest {
    @Test
    fun `buy strong candidate downgrades to neutral when trend stability gate fails`() {
        val v0Outcome = strongBuyV0Outcome()

        val outcome =
            EntryConfidenceV1Evaluator.evaluate(
                EntryConfidenceV1Evaluator.Input(
                    signal = TradeSignal.WOULD_BUY,
                    v0Outcome = v0Outcome,
                    trendStabilityScore = 67.0,
                    trendStabilityMinScore = 70.0,
                ),
            )

        assertThat(v0Outcome.band).isEqualTo(EntryConfidenceEvaluator.Band.STRONG)
        assertThat(outcome.score).isGreaterThanOrEqualTo(85.0)
        assertThat(outcome.band).isEqualTo(EntryConfidenceV1Evaluator.Band.NEUTRAL)
        assertThat(outcome.reasons).contains("BUY_STRONG_GATE_FAILED_TREND_STABILITY")
        assertThat(outcome.bandDisagreesWithV0).isTrue()
        assertThat(outcome.v0StrongDowngraded).isTrue()
    }

    @Test
    fun `buy strong candidate remains strong when trend stability gate passes`() {
        val outcome =
            EntryConfidenceV1Evaluator.evaluate(
                EntryConfidenceV1Evaluator.Input(
                    signal = TradeSignal.WOULD_BUY,
                    v0Outcome = strongBuyV0Outcome(),
                    trendStabilityScore = 72.0,
                    trendStabilityMinScore = 70.0,
                ),
            )

        assertThat(outcome.band).isEqualTo(EntryConfidenceV1Evaluator.Band.STRONG)
        assertThat(outcome.reasons).contains("BUY_STRONG_GATE_PASSED_TREND_STABILITY")
        assertThat(outcome.bandDisagreesWithV0).isFalse()
        assertThat(outcome.v0StrongDowngraded).isFalse()
    }

    @Test
    fun `range buy no longer becomes strong only from favorable range location`() {
        val v0Outcome =
            EntryConfidenceEvaluator.evaluate(
                EntryConfidenceEvaluator.Input(
                    signal = TradeSignal.WOULD_BUY,
                    marketRegime = MarketRegime.RANGE,
                    indicators =
                        MarketIndicators(
                            sma20 = 60_000.0,
                            volatilityPercent = 1.0,
                            recentHigh = 62_000.0,
                            recentLow = 58_000.0,
                        ),
                    latestPrice = 58_200.0,
                    volatilityThresholdPercent = 2.0,
                ),
            )

        val outcome =
            EntryConfidenceV1Evaluator.evaluate(
                EntryConfidenceV1Evaluator.Input(
                    signal = TradeSignal.WOULD_BUY,
                    v0Outcome = v0Outcome,
                    trendStabilityScore = 80.0,
                    trendStabilityMinScore = 70.0,
                ),
            )

        assertThat(v0Outcome.band).isEqualTo(EntryConfidenceEvaluator.Band.STRONG)
        assertThat(outcome.band).isEqualTo(EntryConfidenceV1Evaluator.Band.NEUTRAL)
    }

    @Test
    fun `sell stays close to v0 baseline`() {
        val v0Outcome =
            EntryConfidenceEvaluator.evaluate(
                EntryConfidenceEvaluator.Input(
                    signal = TradeSignal.WOULD_SELL,
                    marketRegime = MarketRegime.RANGE,
                    indicators =
                        MarketIndicators(
                            sma20 = 60_000.0,
                            volatilityPercent = 1.0,
                            recentHigh = 62_000.0,
                            recentLow = 58_000.0,
                        ),
                    latestPrice = 61_800.0,
                    volatilityThresholdPercent = 2.0,
                ),
            )

        val outcome =
            EntryConfidenceV1Evaluator.evaluate(
                EntryConfidenceV1Evaluator.Input(
                    signal = TradeSignal.WOULD_SELL,
                    v0Outcome = v0Outcome,
                    trendStabilityScore = 40.0,
                    trendStabilityMinScore = 70.0,
                ),
            )

        assertThat(outcome.score).isEqualTo(v0Outcome.score)
        assertThat(outcome.band.name).isEqualTo(v0Outcome.band.name)
        assertThat(outcome.suggestedLeverage).isEqualTo(v0Outcome.suggestedLeverage)
        assertThat(outcome.reasons).contains("V0_BASELINE_SELL")
    }

    private fun strongBuyV0Outcome(): EntryConfidenceEvaluator.Outcome =
        EntryConfidenceEvaluator.evaluate(
            EntryConfidenceEvaluator.Input(
                signal = TradeSignal.WOULD_BUY,
                marketRegime = MarketRegime.TREND_UP,
                indicators =
                    MarketIndicators(
                        sma20 = 70_000.0,
                        volatilityPercent = 1.0,
                        recentHigh = 72_000.0,
                        recentLow = 68_000.0,
                    ),
                latestPrice = 68_500.0,
                volatilityThresholdPercent = 2.0,
            ),
        )
}
