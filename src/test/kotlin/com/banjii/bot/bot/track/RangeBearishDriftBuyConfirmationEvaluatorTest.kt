package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.jupiter.api.Test

class RangeBearishDriftBuyConfirmationEvaluatorTest {
    @Test
    fun `confirms v3 clean bearish drift buy when local drift turns positive and price leaves low`() {
        val outcome =
            RangeBearishDriftBuyConfirmationEvaluator.evaluate(
                input(
                    latestPrice = 100.30,
                    recentLow = 100.0,
                    shortDriftPercent = 0.12,
                ),
            )

        assertThat(outcome.eligible).isTrue()
        assertThat(outcome.confirmed).isTrue()
        assertThat(outcome.reasons).contains("CONFIRMED_REVERSAL_BEHAVIOR")
        assertThat(outcome.distanceToRecentLowPercent).isCloseTo(0.3, offset(0.000001))
    }

    @Test
    fun `does not confirm when candidate remains pinned near low with negative local drift`() {
        val outcome =
            RangeBearishDriftBuyConfirmationEvaluator.evaluate(
                input(
                    latestPrice = 100.10,
                    recentLow = 100.0,
                    shortDriftPercent = -0.08,
                ),
            )

        assertThat(outcome.eligible).isTrue()
        assertThat(outcome.confirmed).isFalse()
        assertThat(outcome.reasons).contains("SHORT_DRIFT_NOT_POSITIVE", "PINNED_NEAR_RECENT_LOW")
    }

    @Test
    fun `confirms weak follow through bearish drift buy when reversal behavior appears`() {
        val outcome =
            RangeBearishDriftBuyConfirmationEvaluator.evaluate(
                input(
                    latestPrice = 100.30,
                    recentLow = 100.0,
                    shortDriftPercent = 0.12,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                ),
            )

        assertThat(outcome.eligible).isTrue()
        assertThat(outcome.confirmed).isTrue()
        assertThat(outcome.reasons).contains("CONFIRMED_REVERSAL_BEHAVIOR")
    }

    @Test
    fun `ignores non bearish drift buy candidates`() {
        val outcome =
            RangeBearishDriftBuyConfirmationEvaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_SELL,
                    latestPrice = 100.30,
                    recentLow = 100.0,
                    shortDriftPercent = 0.12,
                ),
            )

        assertThat(outcome.eligible).isFalse()
        assertThat(outcome.confirmed).isFalse()
        assertThat(outcome.reasons).containsExactly("NOT_RANGE_BEARISH_DRIFT_BUY")
    }

    private fun input(
        signal: TradeSignal = TradeSignal.WOULD_BUY,
        latestPrice: Double,
        recentLow: Double,
        shortDriftPercent: Double,
        v3Verdict: EntryConfidenceV3Evaluator.Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
    ): RangeBearishDriftBuyConfirmationEvaluator.Input =
        RangeBearishDriftBuyConfirmationEvaluator.Input(
            signal = signal,
            marketRegime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
            latestPrice = latestPrice,
            indicators =
                MarketIndicators(
                    sma20 = latestPrice,
                    volatilityPercent = 1.0,
                    recentHigh = 105.0,
                    recentLow = recentLow,
                ),
            v3Verdict = v3Verdict,
            shortDriftPercent = shortDriftPercent,
        )
}
