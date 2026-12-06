package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias

internal object XrpEntryArchetypePolicy : EntryArchetypeAssetPolicy {
    override fun evaluate(input: Input): Outcome? =
        when {
            input.matchesRangeBearishDriftCleanBuy70To75() ->
                rangeBearishDriftCleanBuy70To75Block(input)
            input.matchesRangeBearishDriftSellPullbackProbation() ->
                rangeBearishDriftSellPullbackProbation(input)
            else -> null
        }

    private fun rangeBearishDriftCleanBuy70To75Block(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.XRP_RBD_CLEAN_BUY_70_TO_75_BLOCK,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.BLOCK else Decision.OBSERVE,
            reasons = listOf(Reason.XRP_RANGE_BEARISH_DRIFT_CLEAN_BUY_70_TO_75_BLOCK),
        )

    private fun rangeBearishDriftSellPullbackProbation(input: Input): Outcome =
        Outcome(
            policyId = PolicyId.XRP_RBD_SELL_PULLBACK_PROBATION,
            mode = if (input.liveEnforcementEnabled) Mode.LIVE_STRICT else Mode.SHADOW_ONLY,
            decision = if (input.liveEnforcementEnabled) Decision.ALLOW else Decision.OBSERVE,
            reasons = listOf(Reason.XRP_RANGE_BEARISH_DRIFT_SELL_PULLBACK_PROBATION),
            allowsV3BlockedEntry = input.liveEnforcementEnabled,
        )

    private fun Input.matchesRangeBearishDriftCleanBuy70To75(): Boolean =
        symbol.equals(XRP_SYMBOL, ignoreCase = true) &&
            signal == TradeSignal.WOULD_BUY &&
            marketRegime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BEARISH_DRIFT &&
            v3Outcome?.verdict == EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN &&
            trendStabilityScore != null &&
            trendStabilityScore >= CLEAN_BUY_BLOCK_MIN_TREND_SCORE &&
            trendStabilityScore < CLEAN_BUY_BLOCK_MAX_TREND_SCORE

    private fun Input.matchesRangeBearishDriftSellPullbackProbation(): Boolean =
        symbol.equals(XRP_SYMBOL, ignoreCase = true) &&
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

    private const val XRP_SYMBOL = "XRPEUR"
    private const val CLEAN_BUY_BLOCK_MIN_TREND_SCORE = 70.0
    private const val CLEAN_BUY_BLOCK_MAX_TREND_SCORE = 75.0
    private const val SELL_PULLBACK_PROBATION_MIN_V3_SCORE = 80.0
    private const val SELL_PULLBACK_PROBATION_MAX_V3_SCORE = 85.0
    private const val SELL_PULLBACK_PROBATION_MIN_TREND_SCORE = 65.0
    private const val SELL_PULLBACK_PROBATION_MAX_TREND_SCORE = 70.0
    private const val SELL_PULLBACK_PROBATION_MIN_SHORT_DRIFT_PERCENT = 0.25
}
