package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias

object EntryArchetypePolicyEvaluator {
    enum class PolicyId {
        BASELINE,
        BTC_PERSISTENT_RANGE_EXPANSION_BUY_PROBATION,
        BTC_RBD_BUY_EXTRA_CONFIRMATION,
        BTC_RBD_BUY_STABILIZATION_REPAIR,
        BTC_RBD_SELL_CLEAN_70_TO_75_BLOCK,
        BTC_RBD_SELL_EARLY_CONTINUATION_REPAIR,
        BTC_RBD_SELL_PULLBACK_SHADOW,
        BTC_RBD_SELL_CLEAN_ENABLED,
        BTC_PROBATION_ONLY_BLOCK,
        ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION,
        ETH_RBD_BUY_EARLY_STABILIZATION_REVERSAL,
        ETH_RBD_CLEAN_BUY_65_TO_70_BLOCK,
        ETH_RBD_CLEAN_BUY_70_TO_75_BLOCK,
        ETH_RBD_SELL_PULLBACK_PROBATION,
        ETH_RBD_SELL_PULLBACK_CONTINUATION,
        SOL_RANGE_EXPANSION_BUY_PROBATION,
        SOL_RBD_CLEAN_BUY_65_TO_70_BLOCK,
        SOL_RBD_CLEAN_BUY_70_TO_75_QUALITY_BLOCK,
        SOL_RBD_BUY_EARLY_STABILIZATION_PROBATION,
        SOL_RBD_SELL_65_TO_70_CLEAN_BLOCK,
        SOL_RBD_SELL_PULLBACK_PROBATION,
        SOL_RBD_SELL_PULLBACK_CONTINUATION,
        XRP_RBD_CLEAN_BUY_70_TO_75_BLOCK,
        XRP_RBD_SELL_PULLBACK_PROBATION,
    }

    enum class Mode {
        BASELINE,
        LIVE_STRICT,
        SHADOW_ONLY,
    }

    enum class Decision {
        ALLOW,
        BLOCK,
        OBSERVE,
    }

    enum class Reason {
        NO_POLICY_MATCH,
        BTC_PERSISTENT_RANGE_EXPANSION_BUY_PROBATION,
        BTC_RANGE_BEARISH_DRIFT_BUY_REQUIRES_CONFIRMATION,
        BTC_RANGE_BEARISH_DRIFT_BUY_CONFIRMED,
        BTC_RANGE_BEARISH_DRIFT_BUY_STABILIZATION_REPAIR,
        BTC_RANGE_BEARISH_DRIFT_SELL_CLEAN_70_TO_75_BLOCK,
        BTC_RANGE_BEARISH_DRIFT_SELL_EARLY_CONTINUATION_REPAIR,
        BTC_RANGE_BEARISH_DRIFT_SELL_PULLBACK_SHADOW,
        BTC_RANGE_BEARISH_DRIFT_SELL_CLEAN_ENABLED,
        BTC_PROBATION_ONLY_BLOCK,
        ETH_RANGE_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION,
        ETH_RANGE_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PAUSED,
        ETH_RANGE_BEARISH_DRIFT_BUY_EARLY_STABILIZATION_REVERSAL,
        ETH_RANGE_BEARISH_DRIFT_CLEAN_BUY_65_TO_70_BLOCK,
        ETH_RANGE_BEARISH_DRIFT_CLEAN_BUY_70_TO_75_BLOCK,
        ETH_RANGE_BEARISH_DRIFT_SELL_PULLBACK_PROBATION,
        ETH_RANGE_BEARISH_DRIFT_SELL_PULLBACK_PAUSED,
        SOL_RANGE_EXPANSION_BUY_PROBATION,
        SOL_RANGE_BEARISH_DRIFT_CLEAN_BUY_65_TO_70_BLOCK,
        SOL_RANGE_BEARISH_DRIFT_CLEAN_BUY_70_TO_75_QUALITY_BLOCK,
        SOL_RANGE_BEARISH_DRIFT_BUY_EARLY_STABILIZATION_PROBATION,
        SOL_RANGE_BEARISH_DRIFT_SELL_65_TO_70_CLEAN_BLOCK,
        SOL_RANGE_BEARISH_DRIFT_SELL_PULLBACK_PROBATION,
        ASSET_RANGE_BEARISH_DRIFT_SELL_PULLBACK_CONTINUATION,
        XRP_RANGE_BEARISH_DRIFT_CLEAN_BUY_70_TO_75_BLOCK,
        XRP_RANGE_BEARISH_DRIFT_SELL_PULLBACK_PROBATION,
    }

    data class Input(
        val enabled: Boolean,
        val liveEnforcementEnabled: Boolean,
        val symbol: String,
        val signal: TradeSignal,
        val marketRegime: MarketRegime,
        val rangeBias: RangeBias?,
        val v2Outcome: EntryConfidenceV2Evaluator.Outcome?,
        val v3Outcome: EntryConfidenceV3Evaluator.Outcome?,
        val v3SellLooserOutcome: EntryConfidenceV3Evaluator.Outcome?,
        val rangeBearishDriftBuyConfirmation: RangeBearishDriftBuyConfirmationEvaluator.Outcome?,
        val priorDriftPercent: Double? = null,
        val shortDriftPercent: Double? = null,
        val trendStabilityScore: Double? = null,
        val distanceToRecentLowPercent: Double? = null,
        val rangeLocationScore: Double? = null,
        val missedRangeExpansionOpportunity: MissedRangeExpansionOpportunityEvaluator.Outcome? = null,
    )

    data class Outcome(
        val policyId: PolicyId,
        val mode: Mode,
        val decision: Decision,
        val reasons: List<Reason>,
        val allowsV3BlockedEntry: Boolean = false,
        val requestedSignal: TradeSignal? = null,
    ) {
        val blocksEntry: Boolean
            get() = decision == Decision.BLOCK

        val summary: String
            get() =
                "policy=${policyId.name}, mode=${mode.name}, decision=${decision.name}, " +
                    "reasons=${reasons.joinToString(",") { it.name }}"
    }

    fun evaluate(input: Input): Outcome {
        if (!input.enabled) return baseline()
        return assetPolicies.firstNotNullOfOrNull { policy -> policy.evaluate(input) } ?: baseline()
    }

    private fun baseline(): Outcome =
        Outcome(
            policyId = PolicyId.BASELINE,
            mode = Mode.BASELINE,
            decision = Decision.ALLOW,
            reasons = listOf(Reason.NO_POLICY_MATCH),
        )

    private val assetPolicies: List<EntryArchetypeAssetPolicy> =
        listOf(
            BtcEntryArchetypePolicy,
            EthEntryArchetypePolicy,
            SolEntryArchetypePolicy,
            XrpEntryArchetypePolicy,
        )
}

internal interface EntryArchetypeAssetPolicy {
    fun evaluate(input: EntryArchetypePolicyEvaluator.Input): EntryArchetypePolicyEvaluator.Outcome?
}
