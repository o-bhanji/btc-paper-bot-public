package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias

internal object SolEntryArchetypePolicy : EntryArchetypeAssetPolicy {
    override fun evaluate(input: Input): Outcome? =
        when {
            input.matchesRangeExpansionBuyProbation() ->
                rangeExpansionBuyProbation(input)
            input.matchesRangeBearishDriftCleanBuy65To70() ->
                rangeBearishDriftCleanBuy65To70Block(input)
            input.matchesRangeBearishDriftCleanBuy70To75QualityBlock() ->
                rangeBearishDriftCleanBuy70To75QualityBlock(input)
            input.matchesRangeBearishDriftBuyEarlyStabilizationProbation() ->
                rangeBearishDriftBuyEarlyStabilizationProbation()
            input.matchesRangeBearishDriftSellCleanBlock() ->
                rangeBearishDriftSellCleanBlock(input)
            input.matchesRangeBearishDriftSellPullbackProbation() ->
                rangeBearishDriftSellPullbackProbation(input)
            input.matchesRangeBearishDriftSellPullbackContinuation() ->
                rangeBearishDriftSellPullbackContinuation()
            else -> null
        }

    private fun rangeExpansionBuyProbation(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.SOL_RANGE_EXPANSION_BUY_PROBATION,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.ALLOW else Decision.OBSERVE,
            reasons = listOf(Reason.SOL_RANGE_EXPANSION_BUY_PROBATION),
            allowsV3BlockedEntry = input.liveEnforcementEnabled,
            requestedSignal = TradeSignal.WOULD_BUY.takeIf { input.liveEnforcementEnabled },
        )

    private fun rangeBearishDriftCleanBuy65To70Block(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.SOL_RBD_CLEAN_BUY_65_TO_70_BLOCK,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons = listOf(Reason.SOL_RANGE_BEARISH_DRIFT_CLEAN_BUY_65_TO_70_BLOCK),
        )

    private fun rangeBearishDriftCleanBuy70To75QualityBlock(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.SOL_RBD_CLEAN_BUY_70_TO_75_QUALITY_BLOCK,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons = listOf(Reason.SOL_RANGE_BEARISH_DRIFT_CLEAN_BUY_70_TO_75_QUALITY_BLOCK),
        )

    private fun rangeBearishDriftSellPullbackProbation(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.SOL_RBD_SELL_PULLBACK_PROBATION,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.ALLOW else Decision.OBSERVE,
            reasons = listOf(Reason.SOL_RANGE_BEARISH_DRIFT_SELL_PULLBACK_PROBATION),
            allowsV3BlockedEntry = input.liveEnforcementEnabled,
        )

    private fun rangeBearishDriftBuyEarlyStabilizationProbation(): Outcome =
        Outcome(
            policyId = PolicyId.SOL_RBD_BUY_EARLY_STABILIZATION_PROBATION,
            mode = Mode.SHADOW_ONLY,
            decision = Decision.OBSERVE,
            reasons = listOf(Reason.SOL_RANGE_BEARISH_DRIFT_BUY_EARLY_STABILIZATION_PROBATION),
            allowsV3BlockedEntry = false,
        )

    private fun rangeBearishDriftSellCleanBlock(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.SOL_RBD_SELL_65_TO_70_CLEAN_BLOCK,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons = listOf(Reason.SOL_RANGE_BEARISH_DRIFT_SELL_65_TO_70_CLEAN_BLOCK),
        )

    private fun rangeBearishDriftSellPullbackContinuation(): Outcome =
        Outcome(
            policyId = PolicyId.SOL_RBD_SELL_PULLBACK_CONTINUATION,
            mode = Mode.SHADOW_ONLY,
            decision = Decision.OBSERVE,
            reasons = listOf(Reason.ASSET_RANGE_BEARISH_DRIFT_SELL_PULLBACK_CONTINUATION),
        )

    private fun Input.matchesRangeExpansionBuyProbation(): Boolean {
        val expansion = missedRangeExpansionOpportunity ?: return false
        return symbol.equals(SOL_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BULLISH_DRIFT &&
            expansion.eligible &&
            expansion.persistentConfirmed &&
            expansion.rangePositionPercent >= RANGE_EXPANSION_MIN_RANGE_POSITION_PERCENT &&
            expansion.breakoutDistancePercent != null &&
            expansion.breakoutDistancePercent >= RANGE_EXPANSION_MIN_BREAKOUT_DISTANCE_PERCENT &&
            expansion.shortDriftPercent != null &&
            expansion.shortDriftPercent >= RANGE_EXPANSION_MIN_SHORT_DRIFT_PERCENT &&
            expansion.shortDriftPercent <= RANGE_EXPANSION_MAX_SHORT_DRIFT_PERCENT &&
            expansion.rangeDriftPercent != null &&
            expansion.rangeDriftPercent >= RANGE_EXPANSION_MIN_RANGE_DRIFT_PERCENT &&
            expansion.rangeDriftPercent <= RANGE_EXPANSION_MAX_RANGE_DRIFT_PERCENT &&
            expansion.volumeExpansionRatio != null &&
            expansion.volumeExpansionRatio >= RANGE_EXPANSION_MIN_VOLUME_EXPANSION_RATIO
    }

    private fun Input.matchesRangeBearishDriftCleanBuy65To70(): Boolean =
        symbol.equals(SOL_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN &&
            trendStabilityScore != null &&
            trendStabilityScore >= CLEAN_BUY_BLOCK_MIN_TREND_SCORE &&
            trendStabilityScore < CLEAN_BUY_BLOCK_MAX_TREND_SCORE

    private fun Input.matchesRangeBearishDriftCleanBuy70To75QualityBlock(): Boolean =
        symbol.equals(SOL_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN &&
            trendStabilityScore != null &&
            trendStabilityScore >= CLEAN_BUY_70_TO_75_MIN_TREND_SCORE &&
            trendStabilityScore < CLEAN_BUY_70_TO_75_MAX_TREND_SCORE

    private fun Input.matchesRangeBearishDriftSellPullbackProbation(): Boolean =
        symbol.equals(SOL_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_SELL &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v2Outcome?.band == EntryConfidenceV2Evaluator.Band.STRONG &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH &&
            v3Outcome.score >= SELL_PULLBACK_PROBATION_MIN_V3_SCORE &&
            v3Outcome.score < SELL_PULLBACK_PROBATION_MAX_V3_SCORE &&
            trendStabilityScore != null &&
            trendStabilityScore >= SELL_PULLBACK_PROBATION_MIN_TREND_SCORE &&
            trendStabilityScore < SELL_PULLBACK_PROBATION_MAX_TREND_SCORE &&
            shortDriftPercent != null &&
            shortDriftPercent >= SELL_PULLBACK_PROBATION_MIN_SHORT_DRIFT_PERCENT

    private fun Input.matchesRangeBearishDriftBuyEarlyStabilizationProbation(): Boolean =
        symbol.equals(SOL_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v2Outcome?.band == EntryConfidenceV2Evaluator.Band.STRONG &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH &&
            v3Outcome.score >= BUY_EARLY_STABILIZATION_MIN_V3_SCORE &&
            v3Outcome.score < BUY_EARLY_STABILIZATION_MAX_V3_SCORE &&
            trendStabilityScore != null &&
            trendStabilityScore >= BUY_EARLY_STABILIZATION_MIN_TREND_SCORE &&
            trendStabilityScore < BUY_EARLY_STABILIZATION_MAX_TREND_SCORE &&
            shortDriftPercent != null &&
            shortDriftPercent >= BUY_EARLY_STABILIZATION_MIN_SHORT_DRIFT_PERCENT &&
            shortDriftPercent < BUY_EARLY_STABILIZATION_MAX_SHORT_DRIFT_PERCENT

    private fun Input.matchesRangeBearishDriftSellCleanBlock(): Boolean =
        symbol.equals(SOL_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_SELL &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v2Outcome?.band == EntryConfidenceV2Evaluator.Band.STRONG &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN &&
            trendStabilityScore != null &&
            trendStabilityScore >= SELL_CLEAN_BLOCK_MIN_TREND_SCORE &&
            trendStabilityScore < SELL_CLEAN_BLOCK_MAX_TREND_SCORE

    private fun Input.matchesRangeBearishDriftSellPullbackContinuation(): Boolean =
        symbol.equals(SOL_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_SELL &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v2Outcome?.band == EntryConfidenceV2Evaluator.Band.STRONG &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH

    private const val SOL_SYMBOL = "SOLEUR"
    private const val RANGE_EXPANSION_MIN_RANGE_POSITION_PERCENT = 90.0
    private const val RANGE_EXPANSION_MIN_BREAKOUT_DISTANCE_PERCENT = -0.15
    private const val RANGE_EXPANSION_MIN_SHORT_DRIFT_PERCENT = 0.30
    private const val RANGE_EXPANSION_MAX_SHORT_DRIFT_PERCENT = 0.90
    private const val RANGE_EXPANSION_MIN_RANGE_DRIFT_PERCENT = 0.25
    private const val RANGE_EXPANSION_MAX_RANGE_DRIFT_PERCENT = 0.85
    private const val RANGE_EXPANSION_MIN_VOLUME_EXPANSION_RATIO = 0.75
    private const val SELL_PULLBACK_PROBATION_MIN_V3_SCORE = 80.0
    private const val SELL_PULLBACK_PROBATION_MAX_V3_SCORE = 85.0
    private const val SELL_PULLBACK_PROBATION_MIN_TREND_SCORE = 60.0
    private const val SELL_PULLBACK_PROBATION_MAX_TREND_SCORE = 65.0
    private const val SELL_PULLBACK_PROBATION_MIN_SHORT_DRIFT_PERCENT = 0.25
    private const val BUY_EARLY_STABILIZATION_MIN_V3_SCORE = 85.0
    private const val BUY_EARLY_STABILIZATION_MAX_V3_SCORE = 90.0
    private const val BUY_EARLY_STABILIZATION_MIN_TREND_SCORE = 65.0
    private const val BUY_EARLY_STABILIZATION_MAX_TREND_SCORE = 70.0
    private const val BUY_EARLY_STABILIZATION_MIN_SHORT_DRIFT_PERCENT = -0.50
    private const val BUY_EARLY_STABILIZATION_MAX_SHORT_DRIFT_PERCENT = 0.0
    private const val CLEAN_BUY_BLOCK_MIN_TREND_SCORE = 65.0
    private const val CLEAN_BUY_BLOCK_MAX_TREND_SCORE = 70.0
    private const val CLEAN_BUY_70_TO_75_MIN_TREND_SCORE = 70.0
    private const val CLEAN_BUY_70_TO_75_MAX_TREND_SCORE = 75.0
    private const val SELL_CLEAN_BLOCK_MIN_TREND_SCORE = 65.0
    private const val SELL_CLEAN_BLOCK_MAX_TREND_SCORE = 70.0
}
