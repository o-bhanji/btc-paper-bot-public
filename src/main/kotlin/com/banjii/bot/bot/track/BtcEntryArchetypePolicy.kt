package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias

internal object BtcEntryArchetypePolicy : EntryArchetypeAssetPolicy {
    override fun evaluate(input: Input): Outcome? =
        when {
            input.matchesPersistentRangeExpansionBuyProbation() ->
                persistentRangeExpansionBuyProbation(input)
            input.matchesRangeBearishDriftBuyStabilizationRepair() ->
                rangeBearishDriftBuyStabilizationRepair(input)
            input.matchesRangeBearishDriftBuy() -> rangeBearishDriftBuy(input)
            input.matchesRangeBearishDriftSellClean70To75Block() ->
                rangeBearishDriftSellClean70To75Block(input)
            input.matchesRangeBearishDriftSellEarlyContinuationRepair() ->
                rangeBearishDriftSellEarlyContinuationRepair(input)
            input.matchesRangeBearishDriftSellClean() -> rangeBearishDriftSellClean(input)
            input.matchesRangeBearishDriftSellPullbackShadow() ->
                Outcome(
                    policyId = PolicyId.BTC_RBD_SELL_PULLBACK_SHADOW,
                    mode = Mode.SHADOW_ONLY,
                    decision = Decision.OBSERVE,
                    reasons = listOf(Reason.BTC_RANGE_BEARISH_DRIFT_SELL_PULLBACK_SHADOW),
                )
            input.matchesAnyBtcEntry() -> btcProbationOnlyBlock(input)
            else -> null
        }

    /** Account-specific historical notes omitted from the public source. */
    private fun persistentRangeExpansionBuyProbation(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.BTC_PERSISTENT_RANGE_EXPANSION_BUY_PROBATION,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons = listOf(Reason.BTC_PERSISTENT_RANGE_EXPANSION_BUY_PROBATION),
        )

    /** Account-specific historical notes omitted from the public source. */
    private fun rangeBearishDriftSellClean(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.BTC_RBD_SELL_CLEAN_ENABLED,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.ALLOW else Decision.OBSERVE,
            reasons = listOf(Reason.BTC_RANGE_BEARISH_DRIFT_SELL_CLEAN_ENABLED),
        )

    private fun rangeBearishDriftBuyStabilizationRepair(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.BTC_RBD_BUY_STABILIZATION_REPAIR,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons = listOf(Reason.BTC_RANGE_BEARISH_DRIFT_BUY_STABILIZATION_REPAIR),
        )

    private fun rangeBearishDriftSellEarlyContinuationRepair(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.BTC_RBD_SELL_EARLY_CONTINUATION_REPAIR,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons = listOf(Reason.BTC_RANGE_BEARISH_DRIFT_SELL_EARLY_CONTINUATION_REPAIR),
        )

    private fun rangeBearishDriftSellClean70To75Block(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.BTC_RBD_SELL_CLEAN_70_TO_75_BLOCK,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons = listOf(Reason.BTC_RANGE_BEARISH_DRIFT_SELL_CLEAN_70_TO_75_BLOCK),
        )

    private fun rangeBearishDriftBuy(input: Input): Outcome {
        val confirmed = input.rangeBearishDriftBuyConfirmation?.confirmed == true
        if (confirmed) {
            return Outcome(
                policyId = PolicyId.BTC_RBD_BUY_EXTRA_CONFIRMATION,
                mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
                decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
                reasons = listOf(Reason.BTC_RANGE_BEARISH_DRIFT_BUY_CONFIRMED),
            )
        }
        return Outcome(
            policyId = PolicyId.BTC_RBD_BUY_EXTRA_CONFIRMATION,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons = listOf(Reason.BTC_RANGE_BEARISH_DRIFT_BUY_REQUIRES_CONFIRMATION),
        )
    }

    private fun btcProbationOnlyBlock(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.BTC_PROBATION_ONLY_BLOCK,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons = listOf(Reason.BTC_PROBATION_ONLY_BLOCK),
        )

    private fun Input.matchesPersistentRangeExpansionBuyProbation(): Boolean {
        val expansion = missedRangeExpansionOpportunity ?: return false
        return symbol.equals(BTC_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            expansion.eligible &&
            expansion.confirmed &&
            expansion.persistentConfirmed
    }

    private fun Input.matchesAnyBtcEntry(): Boolean =
        symbol.equals(BTC_SYMBOL, ignoreCase = true) &&
            (signal == TradeSignal.WOULD_BUY || signal == TradeSignal.WOULD_SELL)

    private fun Input.matchesRangeBearishDriftBuy(): Boolean =
        symbol.equals(BTC_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN

    private fun Input.matchesRangeBearishDriftBuyStabilizationRepair(): Boolean =
        symbol.equals(BTC_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v2Outcome?.band == EntryConfidenceV2Evaluator.Band.STRONG &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH &&
            v3Outcome.score >= BUY_STABILIZATION_MIN_V3_SCORE &&
            v3Outcome.score < BUY_STABILIZATION_MAX_V3_SCORE &&
            trendStabilityScore != null &&
            trendStabilityScore >= BUY_STABILIZATION_MIN_TREND_SCORE &&
            trendStabilityScore < BUY_STABILIZATION_MAX_TREND_SCORE &&
            priorDriftPercent != null &&
            priorDriftPercent >= BUY_STABILIZATION_MIN_PRIOR_DRIFT_PERCENT &&
            priorDriftPercent < BUY_STABILIZATION_MAX_PRIOR_DRIFT_PERCENT &&
            shortDriftPercent != null &&
            shortDriftPercent >= BUY_STABILIZATION_MIN_SHORT_DRIFT_PERCENT &&
            shortDriftPercent < BUY_STABILIZATION_MAX_SHORT_DRIFT_PERCENT

    private fun Input.matchesRangeBearishDriftSellClean70To75Block(): Boolean =
        symbol.equals(BTC_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_SELL &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v2Outcome?.band == EntryConfidenceV2Evaluator.Band.STRONG &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN &&
            trendStabilityScore != null &&
            trendStabilityScore >= SELL_CLEAN_BLOCK_MIN_TREND_SCORE &&
            trendStabilityScore < SELL_CLEAN_BLOCK_MAX_TREND_SCORE

    private fun Input.matchesRangeBearishDriftSellEarlyContinuationRepair(): Boolean =
        symbol.equals(BTC_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_SELL &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v2Outcome?.band == EntryConfidenceV2Evaluator.Band.STRONG &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH &&
            v3Outcome.score >= SELL_PULLBACK_PROOF_MIN_V3_SCORE &&
            v3Outcome.score < SELL_PULLBACK_PROOF_MAX_V3_SCORE &&
            trendStabilityScore != null &&
            trendStabilityScore >= SELL_PULLBACK_PROOF_MIN_TREND_SCORE &&
            trendStabilityScore < SELL_PULLBACK_PROOF_MAX_TREND_SCORE &&
            shortDriftPercent != null &&
            shortDriftPercent >= SELL_PULLBACK_PROOF_MIN_SHORT_DRIFT_PERCENT &&
            priorDriftPercent != null &&
            priorDriftPercent >= SELL_PULLBACK_PROOF_MIN_PRIOR_DRIFT_PERCENT &&
            priorDriftPercent < SELL_PULLBACK_PROOF_MAX_PRIOR_DRIFT_PERCENT &&
            distanceToRecentLowPercent != null &&
            distanceToRecentLowPercent >= SELL_PULLBACK_PROOF_MIN_DISTANCE_TO_LOW_PERCENT &&
            rangeLocationScore != null &&
            rangeLocationScore >= SELL_PULLBACK_PROOF_MIN_RANGE_LOCATION_SCORE

    private fun Input.matchesRangeBearishDriftSellClean(): Boolean =
        symbol.equals(BTC_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_SELL &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN

    private fun Input.matchesRangeBearishDriftSellPullbackShadow(): Boolean =
        symbol.equals(BTC_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_SELL &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH

    private const val BTC_SYMBOL = "BTCEUR"
    private const val BUY_STABILIZATION_MIN_V3_SCORE = 80.0
    private const val BUY_STABILIZATION_MAX_V3_SCORE = 85.0
    private const val BUY_STABILIZATION_MIN_TREND_SCORE = 70.0
    private const val BUY_STABILIZATION_MAX_TREND_SCORE = 75.0
    private const val BUY_STABILIZATION_MIN_PRIOR_DRIFT_PERCENT = -1.50
    private const val BUY_STABILIZATION_MAX_PRIOR_DRIFT_PERCENT = -0.50
    private const val BUY_STABILIZATION_MIN_SHORT_DRIFT_PERCENT = -0.50
    private const val BUY_STABILIZATION_MAX_SHORT_DRIFT_PERCENT = 0.0
    private const val SELL_CLEAN_BLOCK_MIN_TREND_SCORE = 70.0
    private const val SELL_CLEAN_BLOCK_MAX_TREND_SCORE = 75.0
    private const val SELL_PULLBACK_PROOF_MIN_V3_SCORE = 80.0
    private const val SELL_PULLBACK_PROOF_MAX_V3_SCORE = 85.0
    private const val SELL_PULLBACK_PROOF_MIN_TREND_SCORE = 60.0
    private const val SELL_PULLBACK_PROOF_MAX_TREND_SCORE = 65.0
    private const val SELL_PULLBACK_PROOF_MIN_SHORT_DRIFT_PERCENT = 0.25
    private const val SELL_PULLBACK_PROOF_MIN_PRIOR_DRIFT_PERCENT = -1.50
    private const val SELL_PULLBACK_PROOF_MAX_PRIOR_DRIFT_PERCENT = -0.50
    private const val SELL_PULLBACK_PROOF_MIN_DISTANCE_TO_LOW_PERCENT = 1.00
    private const val SELL_PULLBACK_PROOF_MIN_RANGE_LOCATION_SCORE = 75.0
}
