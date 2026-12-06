package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias

object EntryConfidenceV3Evaluator {
    enum class Band {
        STRONG,
        NEUTRAL,
        WEAK,
        COLLAPSE,
    }

    enum class Verdict {
        TRADE_CLEAN,
        WATCH,
        NO_TRADE_CHOP,
        NO_TRADE_WEAK_FOLLOW_THROUGH,
        NO_TRADE_WEAK_SCORE,
    }

    enum class ReasonCode {
        V3_BASELINE_FROM_V2,
        RANGE_NEUTRAL_CHOP_PENALTY,
        BUY_RANGE_BEARISH_DRIFT_ACTIONABLE,
        SELL_RANGE_BEARISH_DRIFT_ACTIONABLE,
        SELL_TRUE_TREND_DOWN_ACTIONABLE,
        BUY_SHORT_DRIFT_CONFIRMATION,
        SELL_SHORT_DRIFT_CONFIRMATION,
        BUY_SHORT_DRIFT_AGAINST_SIGNAL,
        SELL_SHORT_DRIFT_AGAINST_SIGNAL,
        VOLATILITY_STRESS_PENALTY,
        SMA_STRETCH_PENALTY,

        /**
         * Recorded when weak follow-through would have vetoed this candidate but [Input.softFollowThrough]
         * let it through to the score instead.
         *
         * This is the experiment's label. Once the veto stops firing the verdict becomes `TRADE_CLEAN`,
         * which is indistinguishable from a candidate that never had weak follow-through at all — so
         * without this code there would be no way to tell a newly-admitted trade from an ordinary one.
         * `v3Reasons` is persisted, so every trade labels itself.
         */
        FOLLOW_THROUGH_VETO_SUPPRESSED,
    }

    enum class Profile {
        CURRENT,
        SELL_LOOSER_SHADOW,
    }

    data class Input(
        val signal: TradeSignal,
        val marketRegime: MarketRegime,
        val rangeBias: RangeBias?,
        val v2Outcome: EntryConfidenceV2Evaluator.Outcome,
        val priorDriftPercent: Double?,
        val shortDriftPercent: Double?,
        /**
         * Lets weak follow-through lower the score without also vetoing the candidate outright.
         *
         * Default `false` is today's behaviour: the same weakness costs 10 points *and* hard-blocks
         * before the score is read. The signal it keys on measured as near-random under real exit
         * geometry, so a veto is more authority than it has earned. See
         * `plans/follow-through-veto-removal-v1.md`; this parameter is temporary and deleted with it.
         */
        val softFollowThrough: Boolean = false,
    )

    data class Components(
        val v2Score: Double,
        val contextClarityScore: Double,
        val followThroughScore: Double,
        val volatilityScore: Double,
        val stretchRiskScore: Double,
    )

    data class Outcome(
        val score: Double,
        val band: Band,
        val verdict: Verdict,
        val suggestedLeverage: Double,
        val components: Components,
        val reasons: List<String>,
        val bandDisagreesWithV2: Boolean,
        val v2StrongDowngraded: Boolean,
        val summary: String,
    )

    fun evaluate(input: Input): Outcome = evaluate(input = input, profile = Profile.CURRENT)

    fun evaluate(
        input: Input,
        profile: Profile,
    ): Outcome {
        val adjustment = adjustment(input, profile)
        val score = (input.v2Outcome.score + adjustment.scoreDelta).coerceIn(SCORE_MIN, SCORE_MAX)
        val band = bandForScore(score)
        val verdict =
            verdictFor(
                score = score,
                adjustment = adjustment,
                softFollowThrough = input.softFollowThrough,
            )
        val suggestedLeverage = suggestedLeverageForBand.getValue(band)
        val vetoSuppressed = input.softFollowThrough && hasWeakFollowThrough(adjustment)
        val reasons =
            input.v2Outcome.reasons + ReasonCode.V3_BASELINE_FROM_V2.name +
                adjustment.reasons.map { it.name } +
                if (vetoSuppressed) listOf(ReasonCode.FOLLOW_THROUGH_VETO_SUPPRESSED.name) else emptyList()
        val bandDisagreesWithV2 = band.name != input.v2Outcome.band.name
        val v2StrongDowngraded =
            input.v2Outcome.band == EntryConfidenceV2Evaluator.Band.STRONG &&
                band != Band.STRONG
        val components =
            Components(
                v2Score = input.v2Outcome.score,
                contextClarityScore = adjustment.contextClarityScore,
                followThroughScore = adjustment.followThroughScore,
                volatilityScore = input.v2Outcome.components.volatilityScore,
                stretchRiskScore = input.v2Outcome.components.smaDistanceScore,
            )
        val summary =
            "profile=${profile.name}, score=${"%.1f".format(score)}, band=${band.name}, verdict=${verdict.name}, " +
                "suggestedLeverage=${"%.2f".format(suggestedLeverage)}, " +
                "rangeBias=${input.rangeBias?.name ?: "NONE"}, " +
                "priorDrift=${input.priorDriftPercent?.let { "%.2f".format(it) } ?: "n/a"}, " +
                "shortDrift=${input.shortDriftPercent?.let { "%.2f".format(it) } ?: "n/a"}, " +
                "delta=${"%.1f".format(adjustment.scoreDelta)}, reasons=${reasons.joinToString(",")}"
        return Outcome(
            score = score,
            band = band,
            verdict = verdict,
            suggestedLeverage = suggestedLeverage,
            components = components,
            reasons = reasons,
            bandDisagreesWithV2 = bandDisagreesWithV2,
            v2StrongDowngraded = v2StrongDowngraded,
            summary = summary,
        )
    }

    private fun adjustment(
        input: Input,
        profile: Profile,
    ): Adjustment {
        val context = contextAdjustment(input)
        val followThrough = followThroughAdjustment(input, profile)
        val quality = qualityPenalty(input)
        return Adjustment(
            scoreDelta = context.scoreDelta + followThrough.scoreDelta + quality.scoreDelta,
            contextClarityScore = context.contextClarityScore,
            followThroughScore = followThrough.followThroughScore,
            reasons = context.reasons + followThrough.reasons + quality.reasons,
        )
    }

    private fun contextAdjustment(input: Input): Adjustment {
        when {
            input.marketRegime == MarketRegime.RANGE && input.rangeBias == RangeBias.RANGE_NEUTRAL ->
                return Adjustment(
                    scoreDelta = RANGE_NEUTRAL_CHOP_PENALTY,
                    contextClarityScore = CHOP_CONTEXT_SCORE,
                    followThroughScore = DEFAULT_COMPONENT_SCORE,
                    reasons = listOf(ReasonCode.RANGE_NEUTRAL_CHOP_PENALTY),
                )
            input.signal == TradeSignal.WOULD_BUY && input.rangeBias == RangeBias.RANGE_BEARISH_DRIFT -> {
                return actionableContext(RANGE_DRIFT_ACTIONABLE_CREDIT, ReasonCode.BUY_RANGE_BEARISH_DRIFT_ACTIONABLE)
            }
            input.signal == TradeSignal.WOULD_SELL && input.rangeBias == RangeBias.RANGE_BEARISH_DRIFT -> {
                return actionableContext(RANGE_DRIFT_ACTIONABLE_CREDIT, ReasonCode.SELL_RANGE_BEARISH_DRIFT_ACTIONABLE)
            }
            input.signal == TradeSignal.WOULD_SELL && input.marketRegime == MarketRegime.TREND_DOWN -> {
                return actionableContext(TREND_DOWN_ACTIONABLE_CREDIT, ReasonCode.SELL_TRUE_TREND_DOWN_ACTIONABLE)
            }
        }
        return Adjustment(
            scoreDelta = 0.0,
            contextClarityScore = DEFAULT_COMPONENT_SCORE,
            followThroughScore = DEFAULT_COMPONENT_SCORE,
            reasons = emptyList(),
        )
    }

    private fun followThroughAdjustment(
        input: Input,
        profile: Profile,
    ): Adjustment {
        val sellAgainstThreshold =
            when (profile) {
                Profile.CURRENT -> FOLLOW_THROUGH_AGAINST_PERCENT
                Profile.SELL_LOOSER_SHADOW -> SELL_LOOSER_FOLLOW_THROUGH_AGAINST_PERCENT
            }
        when {
            input.signal == TradeSignal.WOULD_BUY && input.shortDriftPercent != null &&
                input.shortDriftPercent >= FOLLOW_THROUGH_CONFIRMATION_PERCENT ->
                return confirmedFollowThrough(ReasonCode.BUY_SHORT_DRIFT_CONFIRMATION)
            input.signal == TradeSignal.WOULD_SELL && input.shortDriftPercent != null &&
                input.shortDriftPercent <= -FOLLOW_THROUGH_CONFIRMATION_PERCENT ->
                return confirmedFollowThrough(ReasonCode.SELL_SHORT_DRIFT_CONFIRMATION)
            input.signal == TradeSignal.WOULD_BUY && input.shortDriftPercent != null &&
                input.shortDriftPercent <= -FOLLOW_THROUGH_AGAINST_PERCENT ->
                return weakFollowThrough(ReasonCode.BUY_SHORT_DRIFT_AGAINST_SIGNAL)
            input.signal == TradeSignal.WOULD_SELL && input.shortDriftPercent != null &&
                input.shortDriftPercent >= sellAgainstThreshold ->
                return weakFollowThrough(ReasonCode.SELL_SHORT_DRIFT_AGAINST_SIGNAL)
        }
        return Adjustment(
            scoreDelta = 0.0,
            contextClarityScore = DEFAULT_COMPONENT_SCORE,
            followThroughScore = DEFAULT_COMPONENT_SCORE,
            reasons = emptyList(),
        )
    }

    private fun qualityPenalty(input: Input): Adjustment {
        val reasons = mutableListOf<ReasonCode>()
        var scoreDelta = 0.0
        if (input.v2Outcome.components.volatilityScore < VOLATILITY_STRESS_SCORE_MAX) {
            scoreDelta += VOLATILITY_STRESS_PENALTY
            reasons += ReasonCode.VOLATILITY_STRESS_PENALTY
        }

        if (input.v2Outcome.components.smaDistanceScore < SMA_STRETCH_SCORE_MAX) {
            scoreDelta += SMA_STRETCH_PENALTY
            reasons += ReasonCode.SMA_STRETCH_PENALTY
        }
        return Adjustment(
            scoreDelta = scoreDelta,
            contextClarityScore = DEFAULT_COMPONENT_SCORE,
            followThroughScore = DEFAULT_COMPONENT_SCORE,
            reasons = reasons,
        )
    }

    private fun actionableContext(
        scoreDelta: Double,
        reason: ReasonCode,
    ): Adjustment =
        Adjustment(
            scoreDelta = scoreDelta,
            contextClarityScore = ACTIONABLE_CONTEXT_SCORE,
            followThroughScore = DEFAULT_COMPONENT_SCORE,
            reasons = listOf(reason),
        )

    private fun confirmedFollowThrough(reason: ReasonCode): Adjustment =
        Adjustment(
            scoreDelta = FOLLOW_THROUGH_CREDIT,
            contextClarityScore = DEFAULT_COMPONENT_SCORE,
            followThroughScore = CONFIRMED_FOLLOW_THROUGH_SCORE,
            reasons = listOf(reason),
        )

    private fun weakFollowThrough(reason: ReasonCode): Adjustment =
        Adjustment(
            scoreDelta = WEAK_FOLLOW_THROUGH_PENALTY,
            contextClarityScore = DEFAULT_COMPONENT_SCORE,
            followThroughScore = WEAK_FOLLOW_THROUGH_SCORE,
            reasons = listOf(reason),
        )

    /** Weak follow-through: the short drift runs against the signal. Carries a −10 score penalty. */
    private fun hasWeakFollowThrough(adjustment: Adjustment): Boolean =
        adjustment.reasons.any {
            it == ReasonCode.BUY_SHORT_DRIFT_AGAINST_SIGNAL ||
                it == ReasonCode.SELL_SHORT_DRIFT_AGAINST_SIGNAL
        }

    private fun verdictFor(
        score: Double,
        adjustment: Adjustment,
        softFollowThrough: Boolean,
    ): Verdict =
        when {
            adjustment.reasons.contains(ReasonCode.RANGE_NEUTRAL_CHOP_PENALTY) &&
                score < STRONG_SCORE -> Verdict.NO_TRADE_CHOP
            hasWeakFollowThrough(adjustment) && !softFollowThrough -> Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH
            score >= STRONG_SCORE -> Verdict.TRADE_CLEAN
            score >= NEUTRAL_SCORE -> Verdict.WATCH
            else -> Verdict.NO_TRADE_WEAK_SCORE
        }

    private fun bandForScore(score: Double): Band =
        when {
            score >= STRONG_SCORE -> Band.STRONG
            score <= COLLAPSE_SCORE -> Band.COLLAPSE
            score < WEAK_UPPER_BOUND -> Band.WEAK
            else -> Band.NEUTRAL
        }

    private data class Adjustment(
        val scoreDelta: Double,
        val contextClarityScore: Double,
        val followThroughScore: Double,
        val reasons: List<ReasonCode>,
    )

    private const val SCORE_MAX = 100.0
    private const val SCORE_MIN = 0.0
    private const val STRONG_SCORE = 85.0
    private const val NEUTRAL_SCORE = 75.0
    private const val WEAK_UPPER_BOUND = 65.0
    private const val COLLAPSE_SCORE = 35.0
    private const val DEFAULT_COMPONENT_SCORE = 70.0
    private const val ACTIONABLE_CONTEXT_SCORE = 90.0
    private const val CHOP_CONTEXT_SCORE = 35.0
    private const val CONFIRMED_FOLLOW_THROUGH_SCORE = 85.0
    private const val WEAK_FOLLOW_THROUGH_SCORE = 35.0
    private const val RANGE_NEUTRAL_CHOP_PENALTY = -18.0
    private const val RANGE_DRIFT_ACTIONABLE_CREDIT = 5.0
    private const val TREND_DOWN_ACTIONABLE_CREDIT = 4.0
    private const val FOLLOW_THROUGH_CREDIT = 5.0
    private const val WEAK_FOLLOW_THROUGH_PENALTY = -10.0
    private const val FOLLOW_THROUGH_CONFIRMATION_PERCENT = 0.20
    private const val FOLLOW_THROUGH_AGAINST_PERCENT = 0.10
    private const val SELL_LOOSER_FOLLOW_THROUGH_AGAINST_PERCENT = 0.40
    private const val VOLATILITY_STRESS_SCORE_MAX = 50.0
    private const val VOLATILITY_STRESS_PENALTY = -6.0
    private const val SMA_STRETCH_SCORE_MAX = 50.0
    private const val SMA_STRETCH_PENALTY = -6.0
    private const val STRONG_SUGGESTED_LEVERAGE = 1.20
    private const val NEUTRAL_SUGGESTED_LEVERAGE = 1.05
    private const val WEAK_SUGGESTED_LEVERAGE = 1.00
    private const val COLLAPSE_SUGGESTED_LEVERAGE = 1.00

    private val suggestedLeverageForBand =
        mapOf(
            Band.STRONG to STRONG_SUGGESTED_LEVERAGE,
            Band.NEUTRAL to NEUTRAL_SUGGESTED_LEVERAGE,
            Band.WEAK to WEAK_SUGGESTED_LEVERAGE,
            Band.COLLAPSE to COLLAPSE_SUGGESTED_LEVERAGE,
        )
}
