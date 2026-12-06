package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import kotlin.math.abs

object EntryConfidenceEvaluator {
    enum class Band {
        STRONG,
        NEUTRAL,
        WEAK,
        COLLAPSE,
    }

    enum class ReasonCode {
        REGIME_ALIGNED,
        REGIME_RANGE,
        REGIME_HIGH_VOL,
        REGIME_OPPOSITE,
        VOLATILITY_CLEAN,
        VOLATILITY_ELEVATED,
        VOLATILITY_STRESSED,
        RANGE_LOCATION_FAVORABLE,
        RANGE_LOCATION_NEUTRAL,
        RANGE_LOCATION_UNFAVORABLE,
        SMA_DISTANCE_CLEAN,
        SMA_DISTANCE_EXTENDED,
    }

    data class Input(
        val signal: TradeSignal,
        val marketRegime: MarketRegime,
        val indicators: MarketIndicators,
        val latestPrice: Double,
        val volatilityThresholdPercent: Double,
        /**
         * Threshold used *only* by [volatilityScore] (see
         * `plans/entry-confidence-volatility-rescale-v1.md`). Null falls back to
         * [volatilityThresholdPercent], which is exactly current behaviour.
         *
         * It exists as a separate value because [volatilityThresholdPercent] is also what
         * `RegimeDetector` uses to classify `HIGH_VOLATILITY`, and regime drives position sizing,
         * runner protection and trailing enablement. Retuning the scorer must not move any of that.
         */
        val volatilityScoreThresholdPercent: Double? = null,
    )

    data class Components(
        val regimeScore: Double,
        val volatilityScore: Double,
        val rangeLocationScore: Double,
        val smaDistanceScore: Double,
        /**
         * Shadow-only (see `plans/sma-distance-side-aware-v1.md`). Signed distance from `sma20`
         * expressed in the signal's favour: positive when price is stretched the way the signal
         * wants (above the SMA for a sell, below it for a buy). Recorded, never scored.
         */
        val smaDistanceSignedPercent: Double = 0.0,
        /**
         * Shadow-only. Side-aware alternative to [smaDistanceScore]. Deliberately excluded from
         * the composite score in phase 1 so this change is behaviour-neutral.
         */
        val smaDistanceSideAwareScore: Double = SIDE_AWARE_BASE_SCORE,
    )

    data class Outcome(
        val score: Double,
        val band: Band,
        val suggestedLeverage: Double,
        val components: Components,
        val reasons: List<ReasonCode>,
        val summary: String,
    )

    fun evaluate(input: Input): Outcome {
        val smaDistance = smaDistance(input.signal, input.indicators, input.latestPrice)
        val components =
            Components(
                regimeScore = regimeScore(input.signal, input.marketRegime),
                volatilityScore =
                    volatilityScore(
                        volatilityPercent = input.indicators.volatilityPercent,
                        thresholdPercent =
                            input.volatilityScoreThresholdPercent ?: input.volatilityThresholdPercent,
                    ),
                rangeLocationScore = rangeLocationScore(input.signal, input.indicators, input.latestPrice),
                smaDistanceScore = smaDistance.score,
                smaDistanceSignedPercent = smaDistance.signedPercent,
                smaDistanceSideAwareScore = smaDistance.sideAwareScore,
            )
        val score =
            (
                components.regimeScore * REGIME_WEIGHT +
                    components.volatilityScore * VOLATILITY_WEIGHT +
                    components.rangeLocationScore * RANGE_LOCATION_WEIGHT +
                    components.smaDistanceScore * SMA_DISTANCE_WEIGHT
            ).coerceIn(SCORE_MIN, SCORE_MAX)
        val band =
            when {
                score >= STRONG_SCORE -> Band.STRONG
                score <= COLLAPSE_SCORE -> Band.COLLAPSE
                score < WEAK_UPPER_BOUND -> Band.WEAK
                else -> Band.NEUTRAL
            }
        val reasons = reasons(input, components)
        val suggestedLeverage =
            when (band) {
                Band.STRONG -> STRONG_SUGGESTED_LEVERAGE
                Band.NEUTRAL -> NEUTRAL_SUGGESTED_LEVERAGE
                Band.WEAK -> WEAK_SUGGESTED_LEVERAGE
                Band.COLLAPSE -> COLLAPSE_SUGGESTED_LEVERAGE
            }
        val summary =
            "score=${"%.1f".format(score)}, band=${band.name}, " +
                "suggestedLeverage=${"%.2f".format(suggestedLeverage)}, " +
                "regime=${"%.1f".format(components.regimeScore)}, " +
                "vol=${"%.1f".format(components.volatilityScore)}, " +
                "range=${"%.1f".format(components.rangeLocationScore)}, " +
                "sma=${"%.1f".format(components.smaDistanceScore)}, " +
                "reasons=${reasons.joinToString(",")}"
        return Outcome(
            score = score,
            band = band,
            suggestedLeverage = suggestedLeverage,
            components = components,
            reasons = reasons,
            summary = summary,
        )
    }

    private fun regimeScore(
        signal: TradeSignal,
        regime: MarketRegime,
    ): Double =
        when (signal) {
            TradeSignal.WOULD_BUY ->
                when (regime) {
                    MarketRegime.TREND_UP -> SCORE_MAX
                    MarketRegime.RANGE -> RANGE_REGIME_SCORE
                    MarketRegime.HIGH_VOLATILITY -> HIGH_VOL_REGIME_SCORE
                    MarketRegime.TREND_DOWN -> OPPOSITE_REGIME_SCORE
                }
            TradeSignal.WOULD_SELL ->
                when (regime) {
                    MarketRegime.TREND_DOWN -> SCORE_MAX
                    MarketRegime.RANGE -> RANGE_REGIME_SCORE
                    MarketRegime.HIGH_VOLATILITY -> HIGH_VOL_REGIME_SCORE
                    MarketRegime.TREND_UP -> OPPOSITE_REGIME_SCORE
                }
            else -> SCORE_MIN
        }

    private fun volatilityScore(
        volatilityPercent: Double,
        thresholdPercent: Double,
    ): Double {
        if (thresholdPercent <= 0.0) return NEUTRAL_COMPONENT_SCORE
        val pressureRatio = (volatilityPercent / thresholdPercent).coerceAtLeast(0.0)
        return when {
            pressureRatio <= 1.0 -> SCORE_MAX
            pressureRatio >= 2.0 -> STRESSED_VOLATILITY_SCORE
            else -> SCORE_MAX - ((pressureRatio - 1.0) * VOLATILITY_DECAY_RANGE)
        }
    }

    private fun rangeLocationScore(
        signal: TradeSignal,
        indicators: MarketIndicators,
        latestPrice: Double,
    ): Double {
        val range = indicators.recentHigh - indicators.recentLow
        if (range <= 0.0) return NEUTRAL_COMPONENT_SCORE
        val rangePosition = ((latestPrice - indicators.recentLow) / range).coerceIn(0.0, 1.0)
        val favorablePosition =
            when (signal) {
                TradeSignal.WOULD_BUY -> 1.0 - rangePosition
                TradeSignal.WOULD_SELL -> rangePosition
                else -> 0.0
            }
        return (favorablePosition * SCORE_MAX).coerceIn(SCORE_MIN, SCORE_MAX)
    }

    /**
     * Everything derived from the distance between price and `sma20`.
     *
     * [SmaDistance.score] is the live term and is unchanged: a symmetric penalty on absolute
     * distance. The other two are **shadow-only** and feed nothing — see
     * `plans/sma-distance-side-aware-v1.md`. [SmaDistance.signedPercent] expresses the distance in
     * the signal's favour (positive when price is stretched the way the signal wants: above the
     * SMA for a sell, below it for a buy), and [SmaDistance.sideAwareScore] rewards favourable
     * stretch rather than penalising all distance regardless of direction.
     */
    private fun smaDistance(
        signal: TradeSignal,
        indicators: MarketIndicators,
        latestPrice: Double,
    ): SmaDistance {
        if (indicators.sma20 <= 0.0) {
            return SmaDistance(NEUTRAL_COMPONENT_SCORE, 0.0, SIDE_AWARE_BASE_SCORE)
        }
        val premiumPercent = (latestPrice - indicators.sma20) / indicators.sma20 * 100.0
        val score =
            (SCORE_MAX - (abs(premiumPercent) * SMA_DISTANCE_PENALTY_MULTIPLIER))
                .coerceIn(SCORE_MIN, SCORE_MAX)
        val signedPercent =
            when (signal) {
                TradeSignal.WOULD_SELL -> premiumPercent
                TradeSignal.WOULD_BUY -> -premiumPercent
                else -> 0.0
            }
        val favourable = signedPercent.coerceIn(0.0, SIDE_AWARE_FAVOURABLE_CAP_PERCENT)
        val adverse = (-signedPercent).coerceAtLeast(0.0)
        val sideAwareScore =
            SIDE_AWARE_BASE_SCORE +
                (favourable * SIDE_AWARE_FAVOURABLE_MULTIPLIER) -
                (adverse * SIDE_AWARE_ADVERSE_MULTIPLIER)
        return SmaDistance(score, signedPercent, sideAwareScore.coerceIn(SCORE_MIN, SCORE_MAX))
    }

    private data class SmaDistance(
        val score: Double,
        val signedPercent: Double,
        val sideAwareScore: Double,
    )

    private fun reasons(
        input: Input,
        components: Components,
    ): List<ReasonCode> =
        listOf(
            regimeReason(input),
            volatilityReason(components.volatilityScore),
            rangeLocationReason(components.rangeLocationScore),
            smaDistanceReason(components.smaDistanceScore),
        )

    private fun regimeReason(input: Input): ReasonCode =
        when (input.marketRegime) {
            MarketRegime.RANGE -> ReasonCode.REGIME_RANGE
            MarketRegime.HIGH_VOLATILITY -> ReasonCode.REGIME_HIGH_VOL
            MarketRegime.TREND_UP ->
                if (input.signal == TradeSignal.WOULD_BUY) ReasonCode.REGIME_ALIGNED else ReasonCode.REGIME_OPPOSITE
            MarketRegime.TREND_DOWN ->
                if (input.signal == TradeSignal.WOULD_SELL) ReasonCode.REGIME_ALIGNED else ReasonCode.REGIME_OPPOSITE
        }

    private fun volatilityReason(score: Double): ReasonCode =
        when {
            score >= CLEAN_COMPONENT_SCORE -> ReasonCode.VOLATILITY_CLEAN
            score >= ELEVATED_COMPONENT_SCORE -> ReasonCode.VOLATILITY_ELEVATED
            else -> ReasonCode.VOLATILITY_STRESSED
        }

    private fun rangeLocationReason(score: Double): ReasonCode =
        when {
            score >= CLEAN_COMPONENT_SCORE -> ReasonCode.RANGE_LOCATION_FAVORABLE
            score >= ELEVATED_COMPONENT_SCORE -> ReasonCode.RANGE_LOCATION_NEUTRAL
            else -> ReasonCode.RANGE_LOCATION_UNFAVORABLE
        }

    private fun smaDistanceReason(score: Double): ReasonCode =
        if (score >= ELEVATED_COMPONENT_SCORE) ReasonCode.SMA_DISTANCE_CLEAN else ReasonCode.SMA_DISTANCE_EXTENDED

    private const val SCORE_MAX = 100.0
    private const val SCORE_MIN = 0.0
    private const val STRONG_SCORE = 75.0
    private const val WEAK_UPPER_BOUND = 65.0
    private const val COLLAPSE_SCORE = 35.0
    private const val RANGE_REGIME_SCORE = 60.0
    private const val HIGH_VOL_REGIME_SCORE = 30.0
    private const val OPPOSITE_REGIME_SCORE = 20.0
    private const val NEUTRAL_COMPONENT_SCORE = 50.0
    private const val CLEAN_COMPONENT_SCORE = 75.0
    private const val ELEVATED_COMPONENT_SCORE = 50.0
    private const val STRESSED_VOLATILITY_SCORE = 20.0
    private const val VOLATILITY_DECAY_RANGE = 80.0
    private const val SMA_DISTANCE_PENALTY_MULTIPLIER = 20.0

    // Shadow-only side-aware SMA distance term (plans/sma-distance-side-aware-v1.md).
    // Base sits below SCORE_MAX so favourable stretch has headroom to be rewarded rather than
    // merely penalised less. Multipliers match SMA_DISTANCE_PENALTY_MULTIPLIER so sensitivity is
    // unchanged from the live term. The favourable cap is 1.0 because beyond that RegimeDetector
    // reclassifies to TREND_UP/TREND_DOWN, so no observed data exists above it.
    internal const val SIDE_AWARE_BASE_SCORE = 80.0
    private const val SIDE_AWARE_FAVOURABLE_CAP_PERCENT = 1.0
    private const val SIDE_AWARE_FAVOURABLE_MULTIPLIER = 20.0
    private const val SIDE_AWARE_ADVERSE_MULTIPLIER = 20.0
    private const val REGIME_WEIGHT = 0.35
    private const val VOLATILITY_WEIGHT = 0.30
    private const val RANGE_LOCATION_WEIGHT = 0.20
    private const val SMA_DISTANCE_WEIGHT = 0.15
    private const val STRONG_SUGGESTED_LEVERAGE = 1.20
    private const val NEUTRAL_SUGGESTED_LEVERAGE = 1.10
    private const val WEAK_SUGGESTED_LEVERAGE = 1.05
    private const val COLLAPSE_SUGGESTED_LEVERAGE = 1.00
}
