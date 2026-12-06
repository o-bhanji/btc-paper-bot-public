package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias

object EntryConfidenceV2Evaluator {
    enum class Band {
        STRONG,
        NEUTRAL,
        WEAK,
        COLLAPSE,
    }

    enum class ReasonCode {
        V2_BASELINE_FROM_V1,
        BUY_RANGE_BEARISH_DRIFT_REVERSAL_CREDIT,
        BUY_RANGE_BULLISH_DRIFT_EXTENSION_PENALTY,
        BUY_EMERGING_STRUCTURE_CREDIT,
        BUY_WEAK_STRUCTURE_PENALTY,
        SELL_RANGE_BULLISH_DRIFT_COUNTER_DRIFT_PENALTY,
        SELL_RANGE_NEUTRAL_TACTICAL_OK,
        SELL_RANGE_BEARISH_DRIFT_ALIGNMENT_CREDIT,
        SELL_TRUE_TREND_DOWN_ALIGNMENT_CREDIT,
        SELL_TREND_UP_COUNTER_TREND_PENALTY,
    }

    data class Input(
        val signal: TradeSignal,
        val marketRegime: MarketRegime,
        val rangeBias: RangeBias?,
        val v1Outcome: EntryConfidenceV1Evaluator.Outcome,
        val trendStabilityScore: Double,
        val priorDriftPercent: Double?,
        val shortDriftPercent: Double?,
    )

    data class Outcome(
        val score: Double,
        val band: Band,
        val suggestedLeverage: Double,
        val components: EntryConfidenceEvaluator.Components,
        val reasons: List<String>,
        val bandDisagreesWithV1: Boolean,
        val v1StrongDowngraded: Boolean,
        val summary: String,
    )

    fun evaluate(input: Input): Outcome {
        val adjustment = adjustment(input)
        val score = (input.v1Outcome.score + adjustment.scoreDelta).coerceIn(SCORE_MIN, SCORE_MAX)
        val band = bandForScore(score)
        val reasons = input.v1Outcome.reasons + ReasonCode.V2_BASELINE_FROM_V1.name + adjustment.reasons.map { it.name }
        val bandDisagreesWithV1 = band.name != input.v1Outcome.band.name
        val v1StrongDowngraded =
            input.v1Outcome.band == EntryConfidenceV1Evaluator.Band.STRONG &&
                band != Band.STRONG
        val summary =
            "score=${"%.1f".format(score)}, band=${band.name}, " +
                "suggestedLeverage=${"%.2f".format(suggestedLeverage(band))}, " +
                "rangeBias=${input.rangeBias?.name ?: "NONE"}, " +
                "trendStability=${"%.1f".format(input.trendStabilityScore)}, " +
                "priorDrift=${input.priorDriftPercent?.let { "%.2f".format(it) } ?: "n/a"}, " +
                "shortDrift=${input.shortDriftPercent?.let { "%.2f".format(it) } ?: "n/a"}, " +
                "delta=${"%.1f".format(adjustment.scoreDelta)}, reasons=${reasons.joinToString(",")}"
        return Outcome(
            score = score,
            band = band,
            suggestedLeverage = suggestedLeverage(band),
            components = input.v1Outcome.components,
            reasons = reasons,
            bandDisagreesWithV1 = bandDisagreesWithV1,
            v1StrongDowngraded = v1StrongDowngraded,
            summary = summary,
        )
    }

    fun meetsMinimumBand(
        band: Band,
        minimumBand: String,
    ): Boolean =
        band.rank >=
            runCatching {
                Band.valueOf(minimumBand.uppercase()).rank
            }.getOrDefault(Band.NEUTRAL.rank)

    private fun adjustment(input: Input): Adjustment =
        when (input.signal) {
            TradeSignal.WOULD_BUY -> buyAdjustment(input)
            TradeSignal.WOULD_SELL -> sellAdjustment(input)
            else -> Adjustment(scoreDelta = NON_EXECUTABLE_PENALTY, reasons = emptyList())
        }

    private fun buyAdjustment(input: Input): Adjustment {
        val reasons = mutableListOf<ReasonCode>()
        var delta = 0.0
        when (input.rangeBias) {
            RangeBias.RANGE_BEARISH_DRIFT -> {
                delta += BUY_BEARISH_RANGE_REVERSAL_CREDIT
                reasons += ReasonCode.BUY_RANGE_BEARISH_DRIFT_REVERSAL_CREDIT
            }
            RangeBias.RANGE_BULLISH_DRIFT -> {
                delta += BUY_BULLISH_RANGE_EXTENSION_PENALTY
                reasons += ReasonCode.BUY_RANGE_BULLISH_DRIFT_EXTENSION_PENALTY
            }
            RangeBias.RANGE_NEUTRAL, null -> Unit
        }
        when {
            input.trendStabilityScore >= EMERGING_STRUCTURE_MIN &&
                input.trendStabilityScore < EMERGING_STRUCTURE_MAX -> {
                delta += BUY_EMERGING_STRUCTURE_CREDIT
                reasons += ReasonCode.BUY_EMERGING_STRUCTURE_CREDIT
            }
            input.trendStabilityScore < WEAK_STRUCTURE_MAX -> {
                delta += BUY_WEAK_STRUCTURE_PENALTY
                reasons += ReasonCode.BUY_WEAK_STRUCTURE_PENALTY
            }
        }
        return Adjustment(scoreDelta = delta, reasons = reasons)
    }

    private fun sellAdjustment(input: Input): Adjustment {
        val reasons = mutableListOf<ReasonCode>()
        var delta = 0.0
        when {
            input.marketRegime == MarketRegime.TREND_DOWN -> {
                delta += SELL_TREND_DOWN_ALIGNMENT_CREDIT
                reasons += ReasonCode.SELL_TRUE_TREND_DOWN_ALIGNMENT_CREDIT
            }
            input.marketRegime == MarketRegime.TREND_UP -> {
                delta += SELL_TREND_UP_COUNTER_TREND_PENALTY
                reasons += ReasonCode.SELL_TREND_UP_COUNTER_TREND_PENALTY
            }
            input.rangeBias == RangeBias.RANGE_BULLISH_DRIFT -> {
                delta += SELL_BULLISH_RANGE_COUNTER_DRIFT_PENALTY
                reasons += ReasonCode.SELL_RANGE_BULLISH_DRIFT_COUNTER_DRIFT_PENALTY
            }
            input.rangeBias == RangeBias.RANGE_BEARISH_DRIFT -> {
                delta += SELL_BEARISH_RANGE_ALIGNMENT_CREDIT
                reasons += ReasonCode.SELL_RANGE_BEARISH_DRIFT_ALIGNMENT_CREDIT
            }
            input.rangeBias == RangeBias.RANGE_NEUTRAL -> {
                reasons += ReasonCode.SELL_RANGE_NEUTRAL_TACTICAL_OK
            }
        }
        return Adjustment(scoreDelta = delta, reasons = reasons)
    }

    private fun bandForScore(score: Double): Band =
        when {
            score >= STRONG_SCORE -> Band.STRONG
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

    private val Band.rank: Int
        get() =
            when (this) {
                Band.COLLAPSE -> 0
                Band.WEAK -> 1
                Band.NEUTRAL -> 2
                Band.STRONG -> 3
            }

    private data class Adjustment(
        val scoreDelta: Double,
        val reasons: List<ReasonCode>,
    )

    private const val SCORE_MAX = 100.0
    private const val SCORE_MIN = 0.0
    private const val STRONG_SCORE = 85.0
    private const val WEAK_UPPER_BOUND = 65.0
    private const val COLLAPSE_SCORE = 35.0
    private const val NON_EXECUTABLE_PENALTY = -100.0
    private const val BUY_BEARISH_RANGE_REVERSAL_CREDIT = 6.0
    private const val BUY_BULLISH_RANGE_EXTENSION_PENALTY = -4.0
    private const val BUY_EMERGING_STRUCTURE_CREDIT = 4.0
    private const val BUY_WEAK_STRUCTURE_PENALTY = -8.0
    private const val WEAK_STRUCTURE_MAX = 60.0
    private const val EMERGING_STRUCTURE_MIN = 65.0
    private const val EMERGING_STRUCTURE_MAX = 70.0
    private const val SELL_BULLISH_RANGE_COUNTER_DRIFT_PENALTY = -25.0
    private const val SELL_BEARISH_RANGE_ALIGNMENT_CREDIT = 6.0
    private const val SELL_TREND_DOWN_ALIGNMENT_CREDIT = 8.0
    private const val SELL_TREND_UP_COUNTER_TREND_PENALTY = -25.0
    private const val STRONG_SUGGESTED_LEVERAGE = 1.20
    private const val NEUTRAL_SUGGESTED_LEVERAGE = 1.10
    private const val WEAK_SUGGESTED_LEVERAGE = 1.00
    private const val COLLAPSE_SUGGESTED_LEVERAGE = 1.00
}
