package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias

internal object EthEntryArchetypePolicy : EntryArchetypeAssetPolicy {
    override fun evaluate(input: Input): Outcome? =
        when {
            input.matchesRangeBearishDriftCleanBuy65To70() ->
                rangeBearishDriftCleanBuy65To70Block(input)
            input.matchesBullishDriftBuyWeakFollowThroughProbation() ->
                bullishDriftBuyWeakFollowThroughProbation(input)
            input.matchesRangeBearishDriftCleanBuy70To75() ->
                rangeBearishDriftCleanBuy70To75Block(input)
            input.matchesRangeBearishDriftBuyEarlyStabilization() ->
                rangeBearishDriftBuyEarlyStabilization(input)
            input.matchesRangeBearishDriftSellPullbackProbation() ->
                rangeBearishDriftSellPullbackProbation(input)
            input.matchesRangeBearishDriftSellPullbackContinuation() ->
                rangeBearishDriftSellPullbackContinuation()
            else -> null
        }

    private fun rangeBearishDriftCleanBuy65To70Block(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.ETH_RBD_CLEAN_BUY_65_TO_70_BLOCK,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons = listOf(Reason.ETH_RANGE_BEARISH_DRIFT_CLEAN_BUY_65_TO_70_BLOCK),
        )

    private fun rangeBearishDriftCleanBuy70To75Block(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.ETH_RBD_CLEAN_BUY_70_TO_75_BLOCK,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons = listOf(Reason.ETH_RANGE_BEARISH_DRIFT_CLEAN_BUY_70_TO_75_BLOCK),
        )

    private fun bullishDriftBuyWeakFollowThroughProbation(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons = listOf(Reason.ETH_RANGE_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PAUSED),
        )

    private fun rangeBearishDriftBuyEarlyStabilization(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.ETH_RBD_BUY_EARLY_STABILIZATION_REVERSAL,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.ALLOW else Decision.OBSERVE,
            reasons = listOf(Reason.ETH_RANGE_BEARISH_DRIFT_BUY_EARLY_STABILIZATION_REVERSAL),
            allowsV3BlockedEntry = input.liveEnforcementEnabled,
        )

    private fun rangeBearishDriftSellPullbackProbation(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.ETH_RBD_SELL_PULLBACK_PROBATION,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons =
                listOf(
                    if (input.liveEnforcementEnabled) {
                        Reason.ETH_RANGE_BEARISH_DRIFT_SELL_PULLBACK_PAUSED
                    } else {
                        Reason.ETH_RANGE_BEARISH_DRIFT_SELL_PULLBACK_PROBATION
                    },
                ),
        )

    private fun rangeBearishDriftSellPullbackContinuation(): Outcome =
        Outcome(
            policyId = PolicyId.ETH_RBD_SELL_PULLBACK_CONTINUATION,
            mode = Mode.SHADOW_ONLY,
            decision = Decision.OBSERVE,
            reasons = listOf(Reason.ASSET_RANGE_BEARISH_DRIFT_SELL_PULLBACK_CONTINUATION),
        )

    private fun Input.matchesRangeBearishDriftCleanBuy65To70(): Boolean =
        symbol.equals(ETH_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN &&
            trendStabilityScore != null &&
            trendStabilityScore >= CLEAN_BUY_65_TO_70_BLOCK_MIN_TREND_SCORE &&
            trendStabilityScore < CLEAN_BUY_65_TO_70_BLOCK_MAX_TREND_SCORE

    private fun Input.matchesRangeBearishDriftCleanBuy70To75(): Boolean =
        symbol.equals(ETH_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN &&
            trendStabilityScore != null &&
            trendStabilityScore >= CLEAN_BUY_CONFIRMATION_MIN_TREND_SCORE &&
            trendStabilityScore < CLEAN_BUY_CONFIRMATION_MAX_TREND_SCORE

    private fun Input.matchesBullishDriftBuyWeakFollowThroughProbation(): Boolean =
        symbol.equals(ETH_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BULLISH_DRIFT &&
            v2Outcome?.band == EntryConfidenceV2Evaluator.Band.NEUTRAL &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH &&
            v3Outcome.score >= BULLISH_DRIFT_BUY_PROBATION_MIN_V3_SCORE &&
            v3Outcome.score < BULLISH_DRIFT_BUY_PROBATION_MAX_V3_SCORE &&
            trendStabilityScore != null &&
            trendStabilityScore >= BULLISH_DRIFT_BUY_PROBATION_MIN_TREND_SCORE &&
            trendStabilityScore < BULLISH_DRIFT_BUY_PROBATION_MAX_TREND_SCORE &&
            shortDriftPercent != null &&
            shortDriftPercent >= BULLISH_DRIFT_BUY_PROBATION_MIN_SHORT_DRIFT_PERCENT &&
            shortDriftPercent < BULLISH_DRIFT_BUY_PROBATION_MAX_SHORT_DRIFT_PERCENT

    private fun Input.matchesRangeBearishDriftBuyEarlyStabilization(): Boolean =
        symbol.equals(ETH_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v2Outcome?.band == EntryConfidenceV2Evaluator.Band.STRONG &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH &&
            v3Outcome.score >= BUY_EARLY_STABILIZATION_MIN_V3_SCORE &&
            v3Outcome.score < BUY_EARLY_STABILIZATION_MAX_V3_SCORE &&
            priorDriftPercent != null &&
            priorDriftPercent <= BUY_EARLY_STABILIZATION_MAX_PRIOR_DRIFT_PERCENT &&
            trendStabilityScore != null &&
            trendStabilityScore >= BUY_EARLY_STABILIZATION_MIN_TREND_SCORE &&
            trendStabilityScore < BUY_EARLY_STABILIZATION_MAX_TREND_SCORE &&
            rangeBearishDriftBuyConfirmation?.confirmed == true

    private fun Input.matchesRangeBearishDriftSellPullbackProbation(): Boolean =
        symbol.equals(ETH_SYMBOL, ignoreCase = true) &&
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

    private fun Input.matchesRangeBearishDriftSellPullbackContinuation(): Boolean =
        symbol.equals(ETH_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_SELL &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v2Outcome?.band == EntryConfidenceV2Evaluator.Band.STRONG &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH

    private const val ETH_SYMBOL = "ETHEUR"
    private const val BULLISH_DRIFT_BUY_PROBATION_MIN_V3_SCORE = 65.0
    private const val BULLISH_DRIFT_BUY_PROBATION_MAX_V3_SCORE = 80.0
    private const val BULLISH_DRIFT_BUY_PROBATION_MIN_TREND_SCORE = 70.0
    private const val BULLISH_DRIFT_BUY_PROBATION_MAX_TREND_SCORE = 75.0
    private const val BULLISH_DRIFT_BUY_PROBATION_MIN_SHORT_DRIFT_PERCENT = -0.50
    private const val BULLISH_DRIFT_BUY_PROBATION_MAX_SHORT_DRIFT_PERCENT = 0.0
    private const val CLEAN_BUY_65_TO_70_BLOCK_MIN_TREND_SCORE = 65.0
    private const val CLEAN_BUY_65_TO_70_BLOCK_MAX_TREND_SCORE = 70.0
    private const val CLEAN_BUY_CONFIRMATION_MIN_TREND_SCORE = 70.0
    private const val CLEAN_BUY_CONFIRMATION_MAX_TREND_SCORE = 75.0
    private const val BUY_EARLY_STABILIZATION_MIN_V3_SCORE = 85.0
    private const val BUY_EARLY_STABILIZATION_MAX_V3_SCORE = 90.0
    private const val BUY_EARLY_STABILIZATION_MAX_PRIOR_DRIFT_PERCENT = -2.0
    private const val BUY_EARLY_STABILIZATION_MIN_TREND_SCORE = 65.0
    private const val BUY_EARLY_STABILIZATION_MAX_TREND_SCORE = 70.0
    private const val SELL_PULLBACK_PROBATION_MIN_V3_SCORE = 80.0
    private const val SELL_PULLBACK_PROBATION_MAX_V3_SCORE = 85.0
    private const val SELL_PULLBACK_PROBATION_MIN_TREND_SCORE = 60.0
    private const val SELL_PULLBACK_PROBATION_MAX_TREND_SCORE = 65.0
    private const val SELL_PULLBACK_PROBATION_MIN_SHORT_DRIFT_PERCENT = 0.25
}
