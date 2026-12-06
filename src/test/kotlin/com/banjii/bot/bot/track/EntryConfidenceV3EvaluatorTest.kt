package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class EntryConfidenceV3EvaluatorTest {
    @Test
    fun `keeps clean bearish range buy reversal as trade clean`() {
        val outcome =
            EntryConfidenceV3Evaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                    v2Score = 86.0,
                    v2Band = EntryConfidenceV2Evaluator.Band.STRONG,
                    shortDriftPercent = 0.28,
                ),
            )

        assertThat(outcome.band).isEqualTo(EntryConfidenceV3Evaluator.Band.STRONG)
        assertThat(outcome.verdict).isEqualTo(EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN)
        assertThat(outcome.reasons).contains(
            "BUY_RANGE_BEARISH_DRIFT_ACTIONABLE",
            "BUY_SHORT_DRIFT_CONFIRMATION",
        )
    }

    @Test
    fun `marks range neutral candidate as chop when V2 score is not strong enough`() {
        val outcome =
            EntryConfidenceV3Evaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_NEUTRAL,
                    v2Score = 80.0,
                    v2Band = EntryConfidenceV2Evaluator.Band.NEUTRAL,
                    shortDriftPercent = 0.05,
                ),
            )

        assertThat(outcome.band).isEqualTo(EntryConfidenceV3Evaluator.Band.WEAK)
        assertThat(outcome.verdict).isEqualTo(EntryConfidenceV3Evaluator.Verdict.NO_TRADE_CHOP)
        assertThat(outcome.reasons).contains("RANGE_NEUTRAL_CHOP_PENALTY")
        assertThat(outcome.components.contextClarityScore).isEqualTo(35.0)
    }

    @Test
    fun `marks candidate as weak follow through when short drift is against direction`() {
        val outcome =
            EntryConfidenceV3Evaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_SELL,
                    marketRegime = MarketRegime.TREND_DOWN,
                    rangeBias = null,
                    v2Score = 82.0,
                    v2Band = EntryConfidenceV2Evaluator.Band.NEUTRAL,
                    shortDriftPercent = 0.32,
                ),
            )

        assertThat(outcome.verdict).isEqualTo(EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH)
        assertThat(outcome.reasons).contains("SELL_SHORT_DRIFT_AGAINST_SIGNAL")
        assertThat(outcome.components.followThroughScore).isEqualTo(35.0)
    }

    @Test
    fun `does not call high scoring sell clean when short drift is already against the short`() {
        val outcome =
            EntryConfidenceV3Evaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_SELL,
                    rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                    v2Score = 96.0,
                    v2Band = EntryConfidenceV2Evaluator.Band.STRONG,
                    shortDriftPercent = 0.12,
                ),
            )

        assertThat(outcome.band).isEqualTo(EntryConfidenceV3Evaluator.Band.STRONG)
        assertThat(outcome.verdict).isEqualTo(EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH)
        assertThat(outcome.reasons).contains("SELL_SHORT_DRIFT_AGAINST_SIGNAL")
    }

    @Test
    fun `does not call high scoring buy clean when short drift is already against the long`() {
        val outcome =
            EntryConfidenceV3Evaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                    v2Score = 96.0,
                    v2Band = EntryConfidenceV2Evaluator.Band.STRONG,
                    shortDriftPercent = -0.12,
                ),
            )

        assertThat(outcome.band).isEqualTo(EntryConfidenceV3Evaluator.Band.STRONG)
        assertThat(outcome.verdict).isEqualTo(EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH)
        assertThat(outcome.reasons).contains("BUY_SHORT_DRIFT_AGAINST_SIGNAL")
    }

    @Test
    fun `sell looser shadow does not block mild positive sell drift`() {
        val current =
            EntryConfidenceV3Evaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_SELL,
                    rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                    v2Score = 96.0,
                    v2Band = EntryConfidenceV2Evaluator.Band.STRONG,
                    shortDriftPercent = 0.12,
                ),
            )
        val sellLooser =
            EntryConfidenceV3Evaluator.evaluate(
                input =
                    input(
                        signal = TradeSignal.WOULD_SELL,
                        rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                        v2Score = 96.0,
                        v2Band = EntryConfidenceV2Evaluator.Band.STRONG,
                        shortDriftPercent = 0.12,
                    ),
                profile = EntryConfidenceV3Evaluator.Profile.SELL_LOOSER_SHADOW,
            )

        assertThat(current.verdict).isEqualTo(EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH)
        assertThat(sellLooser.verdict).isEqualTo(EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN)
        assertThat(sellLooser.reasons).doesNotContain("SELL_SHORT_DRIFT_AGAINST_SIGNAL")
    }

    @Test
    fun `sell looser shadow keeps buy weak follow through strict`() {
        val sellLooser =
            EntryConfidenceV3Evaluator.evaluate(
                input =
                    input(
                        signal = TradeSignal.WOULD_BUY,
                        rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                        v2Score = 96.0,
                        v2Band = EntryConfidenceV2Evaluator.Band.STRONG,
                        shortDriftPercent = -0.12,
                    ),
                profile = EntryConfidenceV3Evaluator.Profile.SELL_LOOSER_SHADOW,
            )

        assertThat(sellLooser.verdict).isEqualTo(EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH)
        assertThat(sellLooser.reasons).contains("BUY_SHORT_DRIFT_AGAINST_SIGNAL")
    }

    /**
     * The experiment in `plans/follow-through-veto-removal-v1.md`. Weak follow-through keeps its -10
     * penalty and loses only its power to veto, so a candidate strong enough to survive the penalty
     * is judged on its score like any other.
     */
    @Test
    fun `soft follow through lets a strong candidate through instead of vetoing it`() {
        val outcome =
            EntryConfidenceV3Evaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_SELL,
                    marketRegime = MarketRegime.TREND_DOWN,
                    rangeBias = null,
                    v2Score = 99.0,
                    v2Band = EntryConfidenceV2Evaluator.Band.STRONG,
                    shortDriftPercent = 0.32,
                    softFollowThrough = true,
                ),
            )

        assertThat(outcome.verdict).isEqualTo(EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN)
        assertThat(outcome.reasons).contains("SELL_SHORT_DRIFT_AGAINST_SIGNAL")
        assertThat(outcome.reasons).contains("FOLLOW_THROUGH_VETO_SUPPRESSED")
    }

    /** The penalty must survive. Removing the veto is not the same as declaring the signal irrelevant. */
    @Test
    fun `soft follow through still applies the ten point penalty`() {
        val strict =
            EntryConfidenceV3Evaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_SELL,
                    marketRegime = MarketRegime.TREND_DOWN,
                    rangeBias = null,
                    v2Score = 99.0,
                    v2Band = EntryConfidenceV2Evaluator.Band.STRONG,
                    shortDriftPercent = 0.32,
                ),
            )
        val soft =
            EntryConfidenceV3Evaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_SELL,
                    marketRegime = MarketRegime.TREND_DOWN,
                    rangeBias = null,
                    v2Score = 99.0,
                    v2Band = EntryConfidenceV2Evaluator.Band.STRONG,
                    shortDriftPercent = 0.32,
                    softFollowThrough = true,
                ),
            )

        assertThat(soft.score).isEqualTo(strict.score)
        assertThat(soft.components.followThroughScore).isEqualTo(strict.components.followThroughScore)
    }

    /** A weak candidate must not sneak through just because the veto stopped firing. */
    @Test
    fun `soft follow through does not rescue a candidate that fails on score`() {
        val outcome =
            EntryConfidenceV3Evaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_SELL,
                    marketRegime = MarketRegime.TREND_DOWN,
                    rangeBias = null,
                    v2Score = 60.0,
                    v2Band = EntryConfidenceV2Evaluator.Band.WEAK,
                    shortDriftPercent = 0.32,
                    softFollowThrough = true,
                ),
            )

        assertThat(outcome.verdict).isNotEqualTo(EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN)
        assertThat(outcome.reasons).contains("FOLLOW_THROUGH_VETO_SUPPRESSED")
    }

    /** Absent means today's behaviour: a missing config variable can never loosen the gate. */
    @Test
    fun `the veto is unchanged by default`() {
        val outcome =
            EntryConfidenceV3Evaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_SELL,
                    marketRegime = MarketRegime.TREND_DOWN,
                    rangeBias = null,
                    v2Score = 99.0,
                    v2Band = EntryConfidenceV2Evaluator.Band.STRONG,
                    shortDriftPercent = 0.32,
                ),
            )

        assertThat(outcome.verdict).isEqualTo(EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH)
        assertThat(outcome.reasons).doesNotContain("FOLLOW_THROUGH_VETO_SUPPRESSED")
    }

    private fun input(
        signal: TradeSignal,
        marketRegime: MarketRegime = MarketRegime.RANGE,
        rangeBias: RangeBias?,
        v2Score: Double,
        v2Band: EntryConfidenceV2Evaluator.Band,
        shortDriftPercent: Double?,
        softFollowThrough: Boolean = false,
    ): EntryConfidenceV3Evaluator.Input =
        EntryConfidenceV3Evaluator.Input(
            signal = signal,
            marketRegime = marketRegime,
            rangeBias = rangeBias,
            v2Outcome =
                EntryConfidenceV2Evaluator.Outcome(
                    score = v2Score,
                    band = v2Band,
                    suggestedLeverage = 1.10,
                    components =
                        EntryConfidenceEvaluator.Components(
                            regimeScore = 90.0,
                            volatilityScore = 75.0,
                            rangeLocationScore = 75.0,
                            smaDistanceScore = 75.0,
                        ),
                    reasons = listOf("V2_TEST"),
                    bandDisagreesWithV1 = false,
                    v1StrongDowngraded = false,
                    summary = "v2 test",
                ),
            priorDriftPercent = -0.8,
            shortDriftPercent = shortDriftPercent,
            softFollowThrough = softFollowThrough,
        )
}
