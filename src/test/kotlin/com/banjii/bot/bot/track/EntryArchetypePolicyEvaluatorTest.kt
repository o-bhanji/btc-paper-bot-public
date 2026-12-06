package com.banjii.bot.bot.track

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class EntryArchetypePolicyEvaluatorTest {
    @Test
    fun `blocks live BTC range bearish drift buy when confirmation is missing`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = confirmation(confirmed = false),
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_RBD_BUY_EXTRA_CONFIRMATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.blocksEntry).isTrue()
        assertThat(outcome.reasons)
            .contains(EntryArchetypePolicyEvaluator.Reason.BTC_RANGE_BEARISH_DRIFT_BUY_REQUIRES_CONFIRMATION)
    }

    @Test
    fun `blocks live BTC range bearish drift buy even when confirmation is present during probation only mode`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = confirmation(confirmed = true),
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_RBD_BUY_EXTRA_CONFIRMATION)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.blocksEntry).isTrue()
        assertThat(outcome.reasons)
            .contains(EntryArchetypePolicyEvaluator.Reason.BTC_RANGE_BEARISH_DRIFT_BUY_CONFIRMED)
    }

    @Test
    fun `blocks BTC range bearish drift sell clean seventy to seventy five when live enforcement is enabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    v3Score = 91.0,
                    confirmation = null,
                    trendStabilityScore = 72.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_RBD_SELL_CLEAN_70_TO_75_BLOCK)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.blocksEntry).isTrue()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(EntryArchetypePolicyEvaluator.Reason.BTC_RANGE_BEARISH_DRIFT_SELL_CLEAN_70_TO_75_BLOCK)
    }

    @Test
    fun `allows BTC range bearish drift sell clean outside seventy to seventy five`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    v3Score = 91.0,
                    confirmation = null,
                    trendStabilityScore = 68.0,
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_RBD_SELL_CLEAN_ENABLED)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.ALLOW)
        assertThat(outcome.blocksEntry).isFalse()
    }

    /**
     * The 70-75 band was blocked on prior evidence, and enabling clean sells must not quietly
     * reverse it. This is the ordering guarantee: that block is evaluated before the new allow.
     */
    @Test
    fun `still blocks BTC clean sells inside the seventy to seventy five band`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                    trendStabilityScore = 72.0,
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_RBD_SELL_CLEAN_70_TO_75_BLOCK)
        assertThat(outcome.blocksEntry).isTrue()
    }

    /** Account-specific historical notes omitted from the public source. */
    @Test
    fun `blocks the BTC persistent range expansion buy probation and no longer bypasses the V3 gate`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_CHOP,
                    confirmation = null,
                    missedRangeExpansionOpportunity = missedRangeExpansionOpportunity(),
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_PERSISTENT_RANGE_EXPANSION_BUY_PROBATION)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.requestedSignal).isNull()
    }

    /** This is a sell-side experiment; buys stay blocked even when the gate calls them clean. */
    @Test
    fun `still blocks BTC clean buys`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                ),
            )

        assertThat(outcome.blocksEntry).isTrue()
    }

    /** Nothing changes while live enforcement is off — the shadow path is untouched. */
    @Test
    fun `observes BTC clean sells when live enforcement is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = false,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                    trendStabilityScore = 68.0,
                ),
            )

        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.blocksEntry).isFalse()
    }

    @Test
    fun `observes BTC range bearish drift sell weak follow through as shadow only`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 86.0,
                    confirmation = null,
                    shortDriftPercent = 0.20,
                    trendStabilityScore = 66.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_RBD_SELL_PULLBACK_SHADOW)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.blocksEntry).isFalse()
    }

    @Test
    fun `blocks BTC sell early continuation repair during probation only mode`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 82.4,
                    confirmation = null,
                    priorDriftPercent = -1.1,
                    shortDriftPercent = 0.58,
                    trendStabilityScore = 63.7,
                    distanceToRecentLowPercent = 1.2,
                    rangeLocationScore = 80.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_RBD_SELL_EARLY_CONTINUATION_REPAIR)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.blocksEntry).isTrue()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(EntryArchetypePolicyEvaluator.Reason.BTC_RANGE_BEARISH_DRIFT_SELL_EARLY_CONTINUATION_REPAIR)
    }

    @Test
    fun `observes BTC range bearish drift sell early continuation repair when live enforcement is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = false,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 82.4,
                    confirmation = null,
                    priorDriftPercent = -1.1,
                    shortDriftPercent = 0.58,
                    trendStabilityScore = 63.7,
                    distanceToRecentLowPercent = 1.2,
                    rangeLocationScore = 80.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_RBD_SELL_EARLY_CONTINUATION_REPAIR)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `uses broad BTC range bearish drift sell shadow when proof slice is not met`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 82.4,
                    confirmation = null,
                    priorDriftPercent = -1.1,
                    shortDriftPercent = 0.58,
                    trendStabilityScore = 70.0,
                    distanceToRecentLowPercent = 1.2,
                    rangeLocationScore = 80.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_RBD_SELL_PULLBACK_SHADOW)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `blocks BTC range bearish drift buy stabilization repair during probation only mode`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 82.5,
                    confirmation = null,
                    priorDriftPercent = -1.0,
                    shortDriftPercent = -0.45,
                    trendStabilityScore = 72.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_RBD_BUY_STABILIZATION_REPAIR)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(EntryArchetypePolicyEvaluator.Reason.BTC_RANGE_BEARISH_DRIFT_BUY_STABILIZATION_REPAIR)
    }

    @Test
    fun `blocks BTC range bearish drift buy weak follow through outside stabilization repair`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 82.5,
                    confirmation = null,
                    priorDriftPercent = -1.0,
                    shortDriftPercent = 0.20,
                    trendStabilityScore = 72.0,
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_PROBATION_ONLY_BLOCK)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `blocks BTC range expansion probation buy when confirmation is not persistent`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.WATCH,
                    confirmation = null,
                    missedRangeExpansionOpportunity =
                        missedRangeExpansionOpportunity(
                            persistentConfirmed = false,
                        ),
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_PROBATION_ONLY_BLOCK)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.requestedSignal).isNull()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `blocks unmatched BTC live entries while BTC is in probation only mode`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    marketRegime = MarketRegime.TREND_DOWN,
                    rangeBias = null,
                    v2Band = EntryConfidenceV2Evaluator.Band.STRONG,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BTC_PROBATION_ONLY_BLOCK)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.blocksEntry).isTrue()
    }

    @Test
    fun `observes SOL range bearish drift sell weak follow through without overriding V3`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3SellLooserVerdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                    priorDriftPercent = -1.2,
                    shortDriftPercent = 0.45,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_SELL_PULLBACK_CONTINUATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(EntryArchetypePolicyEvaluator.Reason.ASSET_RANGE_BEARISH_DRIFT_SELL_PULLBACK_CONTINUATION)
    }

    @Test
    fun `allows SOL range bearish drift sell probation slice to override V3 when live enforcement is enabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 82.7,
                    confirmation = null,
                    priorDriftPercent = -0.92,
                    shortDriftPercent = 0.63,
                    trendStabilityScore = 63.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_SELL_PULLBACK_PROBATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.ALLOW)
        assertThat(outcome.allowsV3BlockedEntry).isTrue()
        assertThat(outcome.reasons)
            .contains(EntryArchetypePolicyEvaluator.Reason.SOL_RANGE_BEARISH_DRIFT_SELL_PULLBACK_PROBATION)
    }

    @Test
    fun `observes SOL range bearish drift sell probation slice when live enforcement is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = false,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 82.7,
                    confirmation = null,
                    priorDriftPercent = -0.92,
                    shortDriftPercent = 0.63,
                    trendStabilityScore = 63.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_SELL_PULLBACK_PROBATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `keeps broader SOL range bearish drift sell weak follow through shadow only outside probation trend slice`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 82.7,
                    confirmation = null,
                    priorDriftPercent = -0.92,
                    shortDriftPercent = 0.63,
                    trendStabilityScore = 66.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_SELL_PULLBACK_CONTINUATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `keeps SOL sell weak follow through shadow only without continuation proof`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 82.7,
                    confirmation = null,
                    priorDriftPercent = -0.92,
                    shortDriftPercent = 0.20,
                    trendStabilityScore = 63.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_SELL_PULLBACK_CONTINUATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `observes SOL range bearish drift buy early stabilization probation after live pause`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 86.8,
                    confirmation = null,
                    shortDriftPercent = -0.28,
                    trendStabilityScore = 68.3,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_BUY_EARLY_STABILIZATION_PROBATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(
                EntryArchetypePolicyEvaluator.Reason
                    .SOL_RANGE_BEARISH_DRIFT_BUY_EARLY_STABILIZATION_PROBATION,
            )
    }

    @Test
    fun `observes SOL range bearish drift buy early stabilization probation when live enforcement is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = false,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 86.8,
                    confirmation = null,
                    shortDriftPercent = -0.28,
                    trendStabilityScore = 68.3,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_BUY_EARLY_STABILIZATION_PROBATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `keeps SOL range bearish drift buy weak follow through outside early stabilization probation on baseline`() {
        val highTrend =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 86.8,
                    confirmation = null,
                    shortDriftPercent = -0.28,
                    trendStabilityScore = 70.0,
                ),
            )
        val positiveShortDrift =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 86.8,
                    confirmation = null,
                    shortDriftPercent = 0.08,
                    trendStabilityScore = 68.3,
                ),
            )

        assertThat(highTrend.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(highTrend.allowsV3BlockedEntry).isFalse()
        assertThat(positiveShortDrift.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(positiveShortDrift.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `observes ETH range bearish drift sell weak follow through without overriding V3`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3SellLooserVerdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                    priorDriftPercent = -1.0,
                    shortDriftPercent = 0.35,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.ETH_RBD_SELL_PULLBACK_CONTINUATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `blocks ETH range bearish drift sell probation slice when live enforcement is enabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 82.2,
                    confirmation = null,
                    shortDriftPercent = 0.76,
                    trendStabilityScore = 63.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.ETH_RBD_SELL_PULLBACK_PROBATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(EntryArchetypePolicyEvaluator.Reason.ETH_RANGE_BEARISH_DRIFT_SELL_PULLBACK_PAUSED)
    }

    @Test
    fun `observes ETH range bearish drift sell probation slice when live enforcement is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = false,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 82.2,
                    confirmation = null,
                    shortDriftPercent = 0.76,
                    trendStabilityScore = 63.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.ETH_RBD_SELL_PULLBACK_PROBATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `keeps broader ETH range bearish drift sell weak follow through shadow only outside probation slice`() {
        val highTrend =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 82.2,
                    confirmation = null,
                    shortDriftPercent = 0.76,
                    trendStabilityScore = 66.0,
                ),
            )
        val lowShortDrift =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 82.2,
                    confirmation = null,
                    shortDriftPercent = 0.20,
                    trendStabilityScore = 63.0,
                ),
            )

        assertThat(highTrend.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.ETH_RBD_SELL_PULLBACK_CONTINUATION)
        assertThat(highTrend.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(highTrend.allowsV3BlockedEntry).isFalse()
        assertThat(lowShortDrift.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.ETH_RBD_SELL_PULLBACK_CONTINUATION)
        assertThat(lowShortDrift.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(lowShortDrift.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `blocks weak SOL range bearish drift sell clean middle trend slice when live enforcement is enabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                    trendStabilityScore = 67.1,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_SELL_65_TO_70_CLEAN_BLOCK)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.blocksEntry).isTrue()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(EntryArchetypePolicyEvaluator.Reason.SOL_RANGE_BEARISH_DRIFT_SELL_65_TO_70_CLEAN_BLOCK)
    }

    @Test
    fun `blocks weak SOL range bearish drift clean buy middle trend slice when live enforcement is enabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                    trendStabilityScore = 68.32,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_CLEAN_BUY_65_TO_70_BLOCK)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.blocksEntry).isTrue()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(
                EntryArchetypePolicyEvaluator.Reason
                    .SOL_RANGE_BEARISH_DRIFT_CLEAN_BUY_65_TO_70_BLOCK,
            )
    }

    @Test
    fun `observes weak SOL range bearish drift sell clean middle trend slice when live enforcement is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = false,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                    trendStabilityScore = 67.1,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_SELL_65_TO_70_CLEAN_BLOCK)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.blocksEntry).isFalse()
    }

    @Test
    fun `observes weak SOL range bearish drift clean buy middle trend slice when live enforcement is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = false,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                    trendStabilityScore = 68.32,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_CLEAN_BUY_65_TO_70_BLOCK)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.blocksEntry).isFalse()
    }

    @Test
    fun `blocks SOL range bearish drift clean buy seventy to seventy five`() {
        val weakTrend =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = confirmation(confirmed = true),
                    trendStabilityScore = 70.01,
                    distanceToRecentLowPercent = 0.24,
                ),
            )
        val previouslyRepairedShape =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = confirmation(confirmed = true),
                    trendStabilityScore = 72.2,
                    distanceToRecentLowPercent = 0.31,
                ),
            )
        val nearLow =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = confirmation(confirmed = true),
                    trendStabilityScore = 72.1,
                    distanceToRecentLowPercent = 0.26,
                ),
            )

        assertThat(weakTrend.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_CLEAN_BUY_70_TO_75_QUALITY_BLOCK)
        assertThat(weakTrend.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(weakTrend.blocksEntry).isTrue()
        assertThat(weakTrend.reasons)
            .contains(
                EntryArchetypePolicyEvaluator.Reason
                    .SOL_RANGE_BEARISH_DRIFT_CLEAN_BUY_70_TO_75_QUALITY_BLOCK,
            )
        assertThat(previouslyRepairedShape.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_CLEAN_BUY_70_TO_75_QUALITY_BLOCK)
        assertThat(previouslyRepairedShape.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(previouslyRepairedShape.blocksEntry).isTrue()
        assertThat(nearLow.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_CLEAN_BUY_70_TO_75_QUALITY_BLOCK)
        assertThat(nearLow.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(nearLow.blocksEntry).isTrue()
    }

    @Test
    fun `observes SOL clean buy seventy to seventy five quality block when enforcement is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = false,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = confirmation(confirmed = true),
                    trendStabilityScore = 70.01,
                    distanceToRecentLowPercent = 0.31,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_CLEAN_BUY_70_TO_75_QUALITY_BLOCK)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.blocksEntry).isFalse()
    }

    @Test
    fun `keeps neighboring SOL range bearish drift sell clean trend slices on baseline`() {
        val lowerTrend =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                    trendStabilityScore = 64.9,
                ),
            )
        val higherTrend =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                    trendStabilityScore = 70.0,
                ),
            )

        assertThat(lowerTrend.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(lowerTrend.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.ALLOW)
        assertThat(higherTrend.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(higherTrend.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.ALLOW)
    }

    @Test
    fun `observes SOL range bearish drift sell even when sell looser is not clean`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3SellLooserVerdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    confirmation = null,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RBD_SELL_PULLBACK_CONTINUATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(EntryArchetypePolicyEvaluator.Reason.ASSET_RANGE_BEARISH_DRIFT_SELL_PULLBACK_CONTINUATION)
    }

    @Test
    fun `observes ETH range bearish drift sell when live enforcement is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = false,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3SellLooserVerdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.ETH_RBD_SELL_PULLBACK_CONTINUATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `uses baseline for ETH range bearish drift buy weak follow through`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 84.0,
                    v3SellLooserVerdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                    priorDriftPercent = -1.0,
                    shortDriftPercent = -0.35,
                    trendStabilityScore = 68.0,
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.ALLOW)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `blocks ETH range bullish drift buy weak follow through probation slice after live failure`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                    v2Band = EntryConfidenceV2Evaluator.Band.NEUTRAL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 70.1,
                    confirmation = null,
                    shortDriftPercent = -0.29,
                    trendStabilityScore = 71.7,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(
                EntryArchetypePolicyEvaluator.PolicyId
                    .ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION,
            )
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.blocksEntry).isTrue()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(
                EntryArchetypePolicyEvaluator.Reason
                    .ETH_RANGE_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PAUSED,
            )
    }

    @Test
    fun `keeps ETH range bullish drift buy weak follow through shadow blocked outside probation short drift`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                    v2Band = EntryConfidenceV2Evaluator.Band.NEUTRAL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 70.1,
                    confirmation = null,
                    shortDriftPercent = 0.05,
                    trendStabilityScore = 71.7,
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `blocks ETH range bearish drift clean buy sixty five to seventy`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = confirmation(confirmed = false),
                    priorDriftPercent = -0.73,
                    shortDriftPercent = -0.08,
                    trendStabilityScore = 67.78,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.ETH_RBD_CLEAN_BUY_65_TO_70_BLOCK)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.blocksEntry).isTrue()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(
                EntryArchetypePolicyEvaluator.Reason
                    .ETH_RANGE_BEARISH_DRIFT_CLEAN_BUY_65_TO_70_BLOCK,
            )
    }

    @Test
    fun `blocks ETH range bearish drift clean buy seventy to seventy five without confirmation`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = confirmation(confirmed = false),
                    priorDriftPercent = -0.93,
                    shortDriftPercent = -0.08,
                    trendStabilityScore = 73.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.ETH_RBD_CLEAN_BUY_70_TO_75_BLOCK)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.blocksEntry).isTrue()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(
                EntryArchetypePolicyEvaluator.Reason
                    .ETH_RANGE_BEARISH_DRIFT_CLEAN_BUY_70_TO_75_BLOCK,
            )
    }

    @Test
    fun `blocks ETH range bearish drift clean buy seventy to seventy five with confirmation`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = confirmation(confirmed = true),
                    priorDriftPercent = -0.93,
                    shortDriftPercent = 0.08,
                    trendStabilityScore = 73.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.ETH_RBD_CLEAN_BUY_70_TO_75_BLOCK)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.blocksEntry).isTrue()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(
                EntryArchetypePolicyEvaluator.Reason
                    .ETH_RANGE_BEARISH_DRIFT_CLEAN_BUY_70_TO_75_BLOCK,
            )
    }

    @Test
    fun `observes ETH range bearish drift clean buy seventy to seventy five block when enforcement is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = false,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = confirmation(confirmed = false),
                    trendStabilityScore = 73.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.ETH_RBD_CLEAN_BUY_70_TO_75_BLOCK)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.blocksEntry).isFalse()
    }

    @Test
    fun `allows ETH range bearish drift buy early stabilization reversal to override V3`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 86.8,
                    confirmation = confirmation(confirmed = true),
                    priorDriftPercent = -2.15,
                    shortDriftPercent = 0.12,
                    trendStabilityScore = 66.7,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.ETH_RBD_BUY_EARLY_STABILIZATION_REVERSAL)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.ALLOW)
        assertThat(outcome.allowsV3BlockedEntry).isTrue()
        assertThat(outcome.reasons)
            .contains(
                EntryArchetypePolicyEvaluator.Reason
                    .ETH_RANGE_BEARISH_DRIFT_BUY_EARLY_STABILIZATION_REVERSAL,
            )
    }

    @Test
    fun `observes ETH range bearish drift buy early stabilization when live enforcement is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = false,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 86.8,
                    confirmation = confirmation(confirmed = true),
                    priorDriftPercent = -2.15,
                    shortDriftPercent = 0.12,
                    trendStabilityScore = 66.7,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.ETH_RBD_BUY_EARLY_STABILIZATION_REVERSAL)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `uses baseline for ETH range bearish drift buy when trend stability is outside promoted slice`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 86.8,
                    confirmation = confirmation(confirmed = true),
                    priorDriftPercent = -2.15,
                    shortDriftPercent = 0.12,
                    trendStabilityScore = 71.0,
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `allows ETH range bearish drift buy when confirmation replaces stale short drift gate`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 86.8,
                    confirmation = confirmation(confirmed = true),
                    priorDriftPercent = -2.15,
                    shortDriftPercent = 0.18,
                    trendStabilityScore = 66.7,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.ETH_RBD_BUY_EARLY_STABILIZATION_REVERSAL)
        assertThat(outcome.allowsV3BlockedEntry).isTrue()
    }

    @Test
    fun `uses baseline for ETH range bearish drift buy when prior drift is too shallow`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 86.8,
                    confirmation = confirmation(confirmed = true),
                    priorDriftPercent = -1.83,
                    shortDriftPercent = 0.12,
                    trendStabilityScore = 66.7,
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `uses baseline for ETH range bearish drift buy early stabilization without confirmation proof`() {
        val missingConfirmation =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 86.8,
                    confirmation = null,
                    priorDriftPercent = -2.15,
                    shortDriftPercent = 0.12,
                    trendStabilityScore = 66.7,
                ),
            )
        val unconfirmed =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "ETHEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 86.8,
                    confirmation = confirmation(confirmed = false),
                    priorDriftPercent = -2.15,
                    shortDriftPercent = 0.12,
                    trendStabilityScore = 66.7,
                ),
            )

        assertThat(missingConfirmation.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(missingConfirmation.allowsV3BlockedEntry).isFalse()
        assertThat(unconfirmed.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(unconfirmed.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `uses baseline for SOL range bearish drift sell when v2 is not strong`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v2Band = EntryConfidenceV2Evaluator.Band.NEUTRAL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3SellLooserVerdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `allows SOL persistent range expansion probation buy`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.WATCH,
                    confirmation = null,
                    missedRangeExpansionOpportunity = missedRangeExpansionOpportunity(),
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RANGE_EXPANSION_BUY_PROBATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.ALLOW)
        assertThat(outcome.requestedSignal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(outcome.allowsV3BlockedEntry).isTrue()
        assertThat(outcome.reasons)
            .contains(EntryArchetypePolicyEvaluator.Reason.SOL_RANGE_EXPANSION_BUY_PROBATION)
    }

    @Test
    fun `observes SOL persistent confirmed range expansion buy probation when live enforcement is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = false,
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.WATCH,
                    confirmation = null,
                    missedRangeExpansionOpportunity = missedRangeExpansionOpportunity(),
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.SOL_RANGE_EXPANSION_BUY_PROBATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.requestedSignal).isNull()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `keeps SOL range expansion on baseline when confirmation quality is weak`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.WATCH,
                    confirmation = null,
                    missedRangeExpansionOpportunity =
                        missedRangeExpansionOpportunity(
                            rangePositionPercent = 88.0,
                        ),
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(outcome.requestedSignal).isNull()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `keeps SOL range expansion on baseline when confirmation is not persistent`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "SOLEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.WATCH,
                    confirmation = null,
                    missedRangeExpansionOpportunity =
                        missedRangeExpansionOpportunity(
                            persistentConfirmed = false,
                        ),
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(outcome.requestedSignal).isNull()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `allows XRP range bearish drift sell probation slice to override V3 when live enforcement is enabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "XRPEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 83.2,
                    confirmation = null,
                    shortDriftPercent = 0.58,
                    trendStabilityScore = 67.6,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.XRP_RBD_SELL_PULLBACK_PROBATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.ALLOW)
        assertThat(outcome.blocksEntry).isFalse()
        assertThat(outcome.allowsV3BlockedEntry).isTrue()
        assertThat(outcome.reasons)
            .contains(EntryArchetypePolicyEvaluator.Reason.XRP_RANGE_BEARISH_DRIFT_SELL_PULLBACK_PROBATION)
    }

    @Test
    fun `observes XRP range bearish drift sell probation slice when live enforcement is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "XRPEUR",
                    liveEnforcementEnabled = false,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 83.2,
                    confirmation = null,
                    shortDriftPercent = 0.58,
                    trendStabilityScore = 67.6,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.XRP_RBD_SELL_PULLBACK_PROBATION)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.SHADOW_ONLY)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.OBSERVE)
        assertThat(outcome.blocksEntry).isFalse()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `keeps nearby XRP range bearish drift sell shapes on baseline outside probation slice`() {
        val lowTrend =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "XRPEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 83.2,
                    confirmation = null,
                    shortDriftPercent = 0.58,
                    trendStabilityScore = 64.9,
                ),
            )
        val lowShortDrift =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "XRPEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 83.2,
                    confirmation = null,
                    shortDriftPercent = 0.24,
                    trendStabilityScore = 67.6,
                ),
            )
        val cleanTrade =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "XRPEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_SELL,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    v3Score = 92.0,
                    confirmation = null,
                    shortDriftPercent = 0.58,
                    trendStabilityScore = 67.6,
                ),
            )

        assertThat(lowTrend.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(lowTrend.allowsV3BlockedEntry).isFalse()
        assertThat(lowShortDrift.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(lowShortDrift.allowsV3BlockedEntry).isFalse()
        assertThat(cleanTrade.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(cleanTrade.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `keeps XRP buy side on baseline`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "XRPEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.NO_TRADE_WEAK_FOLLOW_THROUGH,
                    v3Score = 83.2,
                    confirmation = null,
                    shortDriftPercent = 0.58,
                    trendStabilityScore = 67.6,
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
    }

    @Test
    fun `blocks XRP range bearish drift clean buy seventy to seventy five`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    symbol = "XRPEUR",
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = null,
                    trendStabilityScore = 72.0,
                ),
            )

        assertThat(outcome.policyId)
            .isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.XRP_RBD_CLEAN_BUY_70_TO_75_BLOCK)
        assertThat(outcome.mode).isEqualTo(EntryArchetypePolicyEvaluator.Mode.LIVE_STRICT)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.BLOCK)
        assertThat(outcome.blocksEntry).isTrue()
        assertThat(outcome.allowsV3BlockedEntry).isFalse()
        assertThat(outcome.reasons)
            .contains(
                EntryArchetypePolicyEvaluator.Reason
                    .XRP_RANGE_BEARISH_DRIFT_CLEAN_BUY_70_TO_75_BLOCK,
            )
    }

    @Test
    fun `uses baseline when policy layer is disabled`() {
        val outcome =
            EntryArchetypePolicyEvaluator.evaluate(
                input(
                    enabled = false,
                    liveEnforcementEnabled = true,
                    signal = TradeSignal.WOULD_BUY,
                    v3Verdict = EntryConfidenceV3Evaluator.Verdict.TRADE_CLEAN,
                    confirmation = confirmation(confirmed = false),
                ),
            )

        assertThat(outcome.policyId).isEqualTo(EntryArchetypePolicyEvaluator.PolicyId.BASELINE)
        assertThat(outcome.decision).isEqualTo(EntryArchetypePolicyEvaluator.Decision.ALLOW)
        assertThat(outcome.blocksEntry).isFalse()
    }

    private fun input(
        enabled: Boolean = true,
        liveEnforcementEnabled: Boolean = false,
        symbol: String = "BTCEUR",
        signal: TradeSignal,
        marketRegime: MarketRegime = MarketRegime.RANGE,
        rangeBias: RangeBias? = RangeBias.RANGE_BEARISH_DRIFT,
        v2Band: EntryConfidenceV2Evaluator.Band = EntryConfidenceV2Evaluator.Band.STRONG,
        v3Verdict: EntryConfidenceV3Evaluator.Verdict,
        v3Score: Double = 91.0,
        v3SellLooserVerdict: EntryConfidenceV3Evaluator.Verdict? = null,
        confirmation: RangeBearishDriftBuyConfirmationEvaluator.Outcome?,
        priorDriftPercent: Double? = -1.0,
        shortDriftPercent: Double? = 0.2,
        trendStabilityScore: Double? = 68.0,
        distanceToRecentLowPercent: Double? = 1.2,
        rangeLocationScore: Double? = 80.0,
        missedRangeExpansionOpportunity: MissedRangeExpansionOpportunityEvaluator.Outcome? = null,
    ): EntryArchetypePolicyEvaluator.Input =
        EntryArchetypePolicyEvaluator.Input(
            enabled = enabled,
            liveEnforcementEnabled = liveEnforcementEnabled,
            symbol = symbol,
            signal = signal,
            marketRegime = marketRegime,
            rangeBias = rangeBias,
            v2Outcome = v2Outcome(v2Band),
            v3Outcome = v3Outcome(v3Verdict, score = v3Score),
            v3SellLooserOutcome = v3SellLooserVerdict?.let(::v3Outcome),
            rangeBearishDriftBuyConfirmation = confirmation,
            priorDriftPercent = priorDriftPercent,
            shortDriftPercent = shortDriftPercent,
            trendStabilityScore = trendStabilityScore,
            distanceToRecentLowPercent = distanceToRecentLowPercent,
            rangeLocationScore = rangeLocationScore,
            missedRangeExpansionOpportunity = missedRangeExpansionOpportunity,
        )

    private fun missedRangeExpansionOpportunity(
        eligible: Boolean = true,
        confirmed: Boolean = true,
        persistentConfirmed: Boolean = true,
        breakoutDistancePercent: Double? = -0.09,
        shortDriftPercent: Double? = 0.51,
        rangeDriftPercent: Double? = 0.38,
        volumeExpansionRatio: Double? = 1.04,
        rangePositionPercent: Double = 91.0,
    ): MissedRangeExpansionOpportunityEvaluator.Outcome =
        MissedRangeExpansionOpportunityEvaluator.Outcome(
            eligible = eligible,
            confirmed = confirmed,
            persistentConfirmed = persistentConfirmed,
            breakoutDistancePercent = breakoutDistancePercent,
            shortDriftPercent = shortDriftPercent,
            rangeDriftPercent = rangeDriftPercent,
            volumeExpansionRatio = volumeExpansionRatio,
            rangePositionPercent = rangePositionPercent,
            reasons = listOf("CONFIRMED_RANGE_EXPANSION_BEHAVIOR", "PERSISTENT_RANGE_EXPANSION_BEHAVIOR"),
        )

    private fun v2Outcome(band: EntryConfidenceV2Evaluator.Band): EntryConfidenceV2Evaluator.Outcome =
        EntryConfidenceV2Evaluator.Outcome(
            score = 91.0,
            band = band,
            suggestedLeverage = 1.5,
            components =
                EntryConfidenceEvaluator.Components(
                    regimeScore = 80.0,
                    volatilityScore = 80.0,
                    rangeLocationScore = 80.0,
                    smaDistanceScore = 80.0,
                ),
            reasons = emptyList(),
            bandDisagreesWithV1 = false,
            v1StrongDowngraded = false,
            summary = "v2 test",
        )

    private fun v3Outcome(
        verdict: EntryConfidenceV3Evaluator.Verdict,
        score: Double = 91.0,
    ): EntryConfidenceV3Evaluator.Outcome =
        EntryConfidenceV3Evaluator.Outcome(
            score = score,
            band = EntryConfidenceV3Evaluator.Band.STRONG,
            verdict = verdict,
            suggestedLeverage = 1.5,
            components =
                EntryConfidenceV3Evaluator.Components(
                    v2Score = 90.0,
                    contextClarityScore = 85.0,
                    followThroughScore = 85.0,
                    volatilityScore = 75.0,
                    stretchRiskScore = 75.0,
                ),
            reasons = emptyList(),
            bandDisagreesWithV2 = false,
            v2StrongDowngraded = false,
            summary = "v3 test",
        )

    private fun confirmation(confirmed: Boolean): RangeBearishDriftBuyConfirmationEvaluator.Outcome =
        RangeBearishDriftBuyConfirmationEvaluator.Outcome(
            eligible = true,
            confirmed = confirmed,
            distanceToRecentLowPercent = 0.21,
            shortDriftPercent = if (confirmed) 0.18 else -0.04,
            reasons = if (confirmed) listOf("CONFIRMED_REVERSAL_BEHAVIOR") else listOf("SHORT_DRIFT_NOT_POSITIVE"),
        )
}
