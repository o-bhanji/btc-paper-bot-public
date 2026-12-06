package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.research.RangeNeutralContext
import com.banjii.bot.research.RangeNeutralContextTelemetry
import com.banjii.bot.risk.RangeBias
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.jupiter.api.Test

class RangeNeutralLowerEdgeBuyConfirmationEvaluatorTest {
    @Test
    fun `confirms neutral lower edge buy when price leaves low and short drift improves`() {
        val outcome =
            RangeNeutralLowerEdgeBuyConfirmationEvaluator.evaluate(
                input(
                    distanceToRecentLowPercent = 0.30,
                    shortDriftPercent = -0.04,
                ),
            )

        assertThat(outcome.eligible).isTrue()
        assertThat(outcome.confirmed).isTrue()
        assertThat(outcome.reasons).contains("CONFIRMED_RECOVERY_BEHAVIOR")
        assertThat(outcome.distanceToRecentLowPercent).isCloseTo(0.30, offset(0.000001))
        assertThat(outcome.shortDriftPercent).isCloseTo(-0.04, offset(0.000001))
    }

    @Test
    fun `does not confirm when candidate is still pinned near the low with weak drift`() {
        val outcome =
            RangeNeutralLowerEdgeBuyConfirmationEvaluator.evaluate(
                input(
                    distanceToRecentLowPercent = 0.08,
                    shortDriftPercent = -0.24,
                ),
            )

        assertThat(outcome.eligible).isTrue()
        assertThat(outcome.confirmed).isFalse()
        assertThat(outcome.reasons).contains("PINNED_NEAR_RECENT_LOW", "SHORT_DRIFT_NOT_IMPROVING")
    }

    @Test
    fun `ignores non neutral lower edge buys`() {
        val outcome =
            RangeNeutralLowerEdgeBuyConfirmationEvaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_SELL,
                    distanceToRecentLowPercent = 0.30,
                    shortDriftPercent = -0.04,
                ),
            )

        assertThat(outcome.eligible).isFalse()
        assertThat(outcome.confirmed).isFalse()
        assertThat(outcome.reasons).containsExactly("NOT_RANGE_NEUTRAL_LOWER_EDGE_BUY")
    }

    private fun input(
        signal: TradeSignal = TradeSignal.WOULD_BUY,
        distanceToRecentLowPercent: Double,
        shortDriftPercent: Double,
    ): RangeNeutralLowerEdgeBuyConfirmationEvaluator.Input =
        RangeNeutralLowerEdgeBuyConfirmationEvaluator.Input(
            signal = signal,
            marketRegime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_NEUTRAL,
            rangeNeutralContext =
                RangeNeutralContextTelemetry(
                    context = RangeNeutralContext.LOWER_EDGE_STABILIZING,
                    driftPercent = -0.08,
                    redCandleCount = 1,
                    greenCandleCount = 2,
                    upperWickPercent = 12.0,
                    lowerWickPercent = 41.0,
                    volumeExpansionRatio = 1.1,
                    distanceToRecentLowPercent = distanceToRecentLowPercent,
                    distanceToRecentHighPercent = 2.1,
                    rangePositionPercent = 18.0,
                ),
            shortDriftPercent = shortDriftPercent,
        )
}
