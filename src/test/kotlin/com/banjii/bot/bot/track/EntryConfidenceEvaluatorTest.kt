package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test

class EntryConfidenceEvaluatorTest {
    @Test
    fun `strong buy setup receives strong band without lifecycle state`() {
        val outcome =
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

        assertThat(outcome.band).isEqualTo(EntryConfidenceEvaluator.Band.STRONG)
        assertThat(outcome.suggestedLeverage).isEqualTo(1.2)
        assertThat(outcome.reasons).contains(EntryConfidenceEvaluator.ReasonCode.REGIME_ALIGNED)
    }

    @Test
    fun `opposite high volatility setup collapses`() {
        val outcome =
            EntryConfidenceEvaluator.evaluate(
                EntryConfidenceEvaluator.Input(
                    signal = TradeSignal.WOULD_BUY,
                    marketRegime = MarketRegime.TREND_DOWN,
                    indicators =
                        MarketIndicators(
                            sma20 = 70_000.0,
                            volatilityPercent = 5.0,
                            recentHigh = 72_000.0,
                            recentLow = 68_000.0,
                        ),
                    latestPrice = 72_000.0,
                    volatilityThresholdPercent = 2.0,
                ),
            )

        assertThat(outcome.band).isEqualTo(EntryConfidenceEvaluator.Band.COLLAPSE)
        assertThat(outcome.suggestedLeverage).isEqualTo(1.0)
        assertThat(outcome.reasons).contains(EntryConfidenceEvaluator.ReasonCode.REGIME_OPPOSITE)
    }

    // --- shadow-only side-aware SMA distance term (plans/sma-distance-side-aware-v1.md) ---

    private fun evaluateAt(
        signal: TradeSignal,
        latestPrice: Double,
        sma20: Double = 100.0,
    ) = EntryConfidenceEvaluator.evaluate(
        EntryConfidenceEvaluator.Input(
            signal = signal,
            marketRegime = MarketRegime.RANGE,
            indicators =
                MarketIndicators(
                    sma20 = sma20,
                    volatilityPercent = 1.0,
                    recentHigh = 102.0,
                    recentLow = 98.0,
                ),
            latestPrice = latestPrice,
            volatilityThresholdPercent = 3.0,
        ),
    )

    @Test
    fun `side-aware term does not contribute to the composite score`() {
        val outcome = evaluateAt(TradeSignal.WOULD_SELL, latestPrice = 100.6)
        val components = outcome.components
        val expected =
            components.regimeScore * 0.35 +
                components.volatilityScore * 0.30 +
                components.rangeLocationScore * 0.20 +
                components.smaDistanceScore * 0.15

        assertThat(outcome.score).isCloseTo(expected, within(1e-9))
    }

    @Test
    fun `sell stretched above the sma scores higher than sell below it`() {
        val above = evaluateAt(TradeSignal.WOULD_SELL, latestPrice = 100.6).components
        val below = evaluateAt(TradeSignal.WOULD_SELL, latestPrice = 99.4).components

        assertThat(above.smaDistanceSignedPercent).isCloseTo(0.6, within(1e-9))
        assertThat(below.smaDistanceSignedPercent).isCloseTo(-0.6, within(1e-9))
        assertThat(above.smaDistanceSideAwareScore).isGreaterThan(below.smaDistanceSideAwareScore)
        // The live term cannot tell these apart, which is the defect being shadowed.
        assertThat(above.smaDistanceScore).isCloseTo(below.smaDistanceScore, within(1e-9))
    }

    @Test
    fun `buy stretched below the sma scores higher than buy above it`() {
        val below = evaluateAt(TradeSignal.WOULD_BUY, latestPrice = 99.4).components
        val above = evaluateAt(TradeSignal.WOULD_BUY, latestPrice = 100.6).components

        assertThat(below.smaDistanceSignedPercent).isCloseTo(0.6, within(1e-9))
        assertThat(below.smaDistanceSideAwareScore).isGreaterThan(above.smaDistanceSideAwareScore)
    }

    @Test
    fun `favourable reward is capped at one percent of stretch`() {
        val atCap = evaluateAt(TradeSignal.WOULD_SELL, latestPrice = 101.0).components
        val beyondCap = evaluateAt(TradeSignal.WOULD_SELL, latestPrice = 105.0).components

        assertThat(beyondCap.smaDistanceSignedPercent).isCloseTo(5.0, within(1e-9))
        assertThat(beyondCap.smaDistanceSideAwareScore).isEqualTo(atCap.smaDistanceSideAwareScore)
    }

    @Test
    fun `non-positive sma yields a neutral signed distance`() {
        val outcome = evaluateAt(TradeSignal.WOULD_SELL, latestPrice = 100.0, sma20 = 0.0)

        assertThat(outcome.components.smaDistanceSignedPercent).isEqualTo(0.0)
        assertThat(outcome.components.smaDistanceSideAwareScore)
            .isEqualTo(EntryConfidenceEvaluator.SIDE_AWARE_BASE_SCORE)
    }

    // --- volatility rescale seam (plans/entry-confidence-volatility-rescale-v1.md) ---

    private fun input(
        volatilityPercent: Double,
        regimeThreshold: Double,
        scorerThreshold: Double? = null,
    ) = EntryConfidenceEvaluator.Input(
        signal = TradeSignal.WOULD_BUY,
        marketRegime = MarketRegime.RANGE,
        indicators =
            MarketIndicators(
                sma20 = 70_000.0,
                volatilityPercent = volatilityPercent,
                recentHigh = 72_000.0,
                recentLow = 68_000.0,
            ),
        latestPrice = 68_500.0,
        volatilityThresholdPercent = regimeThreshold,
        volatilityScoreThresholdPercent = scorerThreshold,
    )

    @Test
    fun `omitting the scorer threshold reproduces the previous behaviour exactly`() {
        // The seam must ship behaviour-neutral: null falls back to the regime threshold.
        listOf(0.5, 1.0, 2.9, 3.0, 3.1, 6.0, 12.0).forEach { volatility ->
            val fallback = EntryConfidenceEvaluator.evaluate(input(volatility, regimeThreshold = 3.0))
            val explicit =
                EntryConfidenceEvaluator.evaluate(
                    input(volatility, regimeThreshold = 3.0, scorerThreshold = 3.0),
                )

            assertThat(fallback.components.volatilityScore)
                .`as`("volatility %s", volatility)
                .isEqualTo(explicit.components.volatilityScore)
            assertThat(fallback.score).isEqualTo(explicit.score)
            assertThat(fallback.band).isEqualTo(explicit.band)
        }
    }

    @Test
    fun `the scorer threshold does not disturb the regime threshold`() {
        // The whole point of the seam: retuning the scorer must not move regime classification,
        // which drives sizing and stop protection. Same regime threshold in, same reasons out.
        val deployed = EntryConfidenceEvaluator.evaluate(input(1.2, regimeThreshold = 3.0))
        val rescaled =
            EntryConfidenceEvaluator.evaluate(
                input(1.2, regimeThreshold = 3.0, scorerThreshold = 1.0),
            )

        assertThat(rescaled.components.regimeScore).isEqualTo(deployed.components.regimeScore)
        assertThat(rescaled.components.rangeLocationScore).isEqualTo(deployed.components.rangeLocationScore)
        assertThat(rescaled.components.smaDistanceScore).isEqualTo(deployed.components.smaDistanceScore)
    }

    @Test
    fun `at the deployed threshold the score is pinned at max across the observed range`() {
        // Documents the defect the plan exists to fix: measured p10-p90 across four assets is
        // 0.49-2.19, and every one of those scores 100 against a threshold of 3.0.
        listOf(0.49, 0.70, 1.04, 1.53, 2.19).forEach { volatility ->
            val outcome = EntryConfidenceEvaluator.evaluate(input(volatility, regimeThreshold = 3.0))

            assertThat(outcome.components.volatilityScore)
                .`as`("volatility %s should be indistinguishable at the deployed threshold", volatility)
                .isEqualTo(100.0)
        }
    }

    @Test
    fun `a threshold near the median makes the component discriminate`() {
        val scores =
            listOf(0.49, 0.70, 1.04, 1.53, 2.19).map { volatility ->
                EntryConfidenceEvaluator.evaluate(
                    input(volatility, regimeThreshold = 3.0, scorerThreshold = 1.0),
                ).components.volatilityScore
            }

        assertThat(scores.distinct()).hasSizeGreaterThan(1)
        assertThat(scores).isSortedAccordingTo(Comparator.reverseOrder())
    }
}
