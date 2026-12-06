package com.banjii.bot.bot.track

import com.banjii.bot.model.TradeSignal

object EntryConfidenceV1Evaluator {
    enum class Band {
        STRONG,
        NEUTRAL,
        WEAK,
        COLLAPSE,
    }

    enum class ReasonCode {
        BUY_STRONG_GATE_FAILED_TREND_STABILITY,
        BUY_STRONG_GATE_PASSED_TREND_STABILITY,
        V0_BASELINE_SELL,
    }

    data class Input(
        val signal: TradeSignal,
        val v0Outcome: EntryConfidenceEvaluator.Outcome,
        val trendStabilityScore: Double,
        val trendStabilityMinScore: Double,
    )

    data class Outcome(
        val score: Double,
        val band: Band,
        val suggestedLeverage: Double,
        val components: EntryConfidenceEvaluator.Components,
        val reasons: List<String>,
        val bandDisagreesWithV0: Boolean,
        val v0StrongDowngraded: Boolean,
        val summary: String,
    )

    fun evaluate(input: Input): Outcome {
        val outcome =
            when (input.signal) {
                TradeSignal.WOULD_BUY -> evaluateBuy(input)
                TradeSignal.WOULD_SELL -> evaluateSell(input)
                else -> evaluateNonExecutable(input)
            }
        val reasons = input.v0Outcome.reasons.map { it.name } + outcome.extraReasons.map { it.name }
        val bandDisagreesWithV0 = outcome.band.name != input.v0Outcome.band.name
        val v0StrongDowngraded =
            input.v0Outcome.band == EntryConfidenceEvaluator.Band.STRONG &&
                outcome.band != Band.STRONG
        val summary =
            "score=${"%.1f".format(outcome.score)}, band=${outcome.band.name}, " +
                "suggestedLeverage=${"%.2f".format(outcome.suggestedLeverage)}, " +
                "regime=${"%.1f".format(input.v0Outcome.components.regimeScore)}, " +
                "vol=${"%.1f".format(input.v0Outcome.components.volatilityScore)}, " +
                "range=${"%.1f".format(input.v0Outcome.components.rangeLocationScore)}, " +
                "sma=${"%.1f".format(input.v0Outcome.components.smaDistanceScore)}, " +
                "trendStability=${"%.1f".format(input.trendStabilityScore)}, " +
                "reasons=${reasons.joinToString(",")}"
        return Outcome(
            score = outcome.score,
            band = outcome.band,
            suggestedLeverage = outcome.suggestedLeverage,
            components = input.v0Outcome.components,
            reasons = reasons,
            bandDisagreesWithV0 = bandDisagreesWithV0,
            v0StrongDowngraded = v0StrongDowngraded,
            summary = summary,
        )
    }

    private fun evaluateBuy(input: Input): InternalOutcome {
        val score =
            (
                input.v0Outcome.components.regimeScore * BUY_REGIME_WEIGHT +
                    input.v0Outcome.components.volatilityScore * BUY_VOLATILITY_WEIGHT +
                    input.v0Outcome.components.rangeLocationScore * BUY_RANGE_LOCATION_WEIGHT +
                    input.v0Outcome.components.smaDistanceScore * BUY_SMA_DISTANCE_WEIGHT
            ).coerceIn(SCORE_MIN, SCORE_MAX)
        val rawBand = bandForScore(score = score, strongScore = BUY_STRONG_SCORE)
        val trendGatePassed = input.trendStabilityScore >= input.trendStabilityMinScore
        val band =
            if (rawBand == Band.STRONG && !trendGatePassed) {
                Band.NEUTRAL
            } else {
                rawBand
            }
        val extraReasons =
            when {
                rawBand == Band.STRONG && trendGatePassed ->
                    listOf(ReasonCode.BUY_STRONG_GATE_PASSED_TREND_STABILITY)
                rawBand == Band.STRONG ->
                    listOf(ReasonCode.BUY_STRONG_GATE_FAILED_TREND_STABILITY)
                else -> emptyList()
            }
        return InternalOutcome(
            score = score,
            band = band,
            suggestedLeverage = suggestedLeverage(band),
            extraReasons = extraReasons,
        )
    }

    private fun evaluateSell(input: Input): InternalOutcome =
        InternalOutcome(
            score = input.v0Outcome.score,
            band = Band.valueOf(input.v0Outcome.band.name),
            suggestedLeverage = input.v0Outcome.suggestedLeverage,
            extraReasons = listOf(ReasonCode.V0_BASELINE_SELL),
        )

    private fun evaluateNonExecutable(input: Input): InternalOutcome =
        InternalOutcome(
            score = input.v0Outcome.score,
            band = Band.valueOf(input.v0Outcome.band.name),
            suggestedLeverage = input.v0Outcome.suggestedLeverage,
            extraReasons = emptyList(),
        )

    private fun bandForScore(
        score: Double,
        strongScore: Double,
    ): Band =
        when {
            score >= strongScore -> Band.STRONG
            score <= COLLAPSE_SCORE -> Band.COLLAPSE
            score < WEAK_UPPER_BOUND -> Band.WEAK
            else -> Band.NEUTRAL
        }

    private fun suggestedLeverage(band: Band): Double =
        when (band) {
            Band.STRONG -> STRONG_SUGGESTED_LEVERAGE
            Band.NEUTRAL -> NEUTRAL_SUGGESTED_LEVERAGE
            Band.WEAK -> WEAK_SUGGESTED_LEVERAGE
            Band.COLLAPSE -> COLLAPSE_SUGGESTED_LEVERAGE
        }

    private data class InternalOutcome(
        val score: Double,
        val band: Band,
        val suggestedLeverage: Double,
        val extraReasons: List<ReasonCode>,
    )

    private const val SCORE_MAX = 100.0
    private const val SCORE_MIN = 0.0
    private const val BUY_STRONG_SCORE = 85.0
    private const val WEAK_UPPER_BOUND = 65.0
    private const val COLLAPSE_SCORE = 35.0
    private const val BUY_REGIME_WEIGHT = 0.35
    private const val BUY_VOLATILITY_WEIGHT = 0.30
    private const val BUY_RANGE_LOCATION_WEIGHT = 0.05
    private const val BUY_SMA_DISTANCE_WEIGHT = 0.30
    private const val STRONG_SUGGESTED_LEVERAGE = 1.20
    private const val NEUTRAL_SUGGESTED_LEVERAGE = 1.10
    private const val WEAK_SUGGESTED_LEVERAGE = 1.05
    private const val COLLAPSE_SUGGESTED_LEVERAGE = 1.00
}
