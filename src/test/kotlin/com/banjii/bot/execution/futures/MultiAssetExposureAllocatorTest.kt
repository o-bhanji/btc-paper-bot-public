package com.banjii.bot.execution.futures

import com.banjii.bot.config.FuturesMultiAssetExposureAllocatorConfig
import com.banjii.bot.model.TradeSignal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class MultiAssetExposureAllocatorTest {
    @Test
    fun `returns requested allocation when disabled`() {
        val decision =
            MultiAssetExposureAllocator(
                FuturesMultiAssetExposureAllocatorConfig(enabled = false),
            ).evaluate(
                input(
                    symbol = "BTCEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 10.0,
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.adjustedAllocationPercent).isEqualTo(10.0)
        assertThat(decision.reasons).containsExactly("DISABLED")
    }

    @Test
    fun `applies asset multiplier for normal entry`() {
        val decision =
            allocator().evaluate(
                input(
                    symbol = "BTCEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 10.0,
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.assetMultiplier).isEqualTo(0.6)
        assertThat(decision.adjustedAllocationPercent).isEqualTo(6.0)
        assertThat(decision.reasons).contains("ASSET_MULTIPLIER_APPLIED")
    }

    @Test
    fun `applies policy multiplier and leverage cap for probationary override slice`() {
        val decision =
            allocator(
                policySizing = "E:0.5:2",
            ).evaluate(
                input(
                    symbol = "ETHEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 50.0,
                    requestedMaxLeverage = 3.0,
                    entryArchetypePolicyId = "ETH_RBD_BUY_EARLY_STABILIZATION_REVERSAL",
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.policyMultiplier).isEqualTo(0.5)
        assertThat(decision.adjustedAllocationPercent).isEqualTo(25.0)
        assertThat(decision.requestedMaxLeverage).isEqualTo(3.0)
        assertThat(decision.adjustedMaxLeverage).isEqualTo(2.0)
        assertThat(decision.policyLeverageCap).isEqualTo(2.0)
        assertThat(decision.reasons).contains("POLICY_MULTIPLIER_APPLIED", "POLICY_LEVERAGE_CAP_APPLIED")
    }

    @Test
    fun `does not apply policy sizing to baseline clean entries`() {
        val decision =
            allocator(
                policySizing = "E:0.5:2",
            ).evaluate(
                input(
                    symbol = "ETHEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 50.0,
                    requestedMaxLeverage = 3.0,
                    entryArchetypePolicyId = "BASELINE",
                    entryConfidenceV3Verdict = "TRADE_CLEAN",
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.policyMultiplier).isEqualTo(1.0)
        assertThat(decision.adjustedAllocationPercent).isEqualTo(50.0)
        assertThat(decision.adjustedMaxLeverage).isEqualTo(3.0)
        assertThat(decision.reasons).doesNotContain("POLICY_MULTIPLIER_APPLIED", "POLICY_LEVERAGE_CAP_APPLIED")
    }

    @Test
    fun `applies edge sizing only to the exact ETH premium clean slice`() {
        val decision =
            allocator(
                edgeSizing = "E:S:R:B:65:70:TC:1000:5",
            ).evaluate(
                input(
                    symbol = "ETHEUR",
                    signal = TradeSignal.WOULD_SELL,
                    requestedAllocationPercent = 50.0,
                    requestedMaxLeverage = 3.0,
                    entryRegime = "RANGE",
                    entryRangeBias = "RANGE_BEARISH_DRIFT",
                    entryConfidenceV3Verdict = "TRADE_CLEAN",
                    entryTrendStabilityScore = 67.8,
                    portfolioValue = 400.0,
                    maxNotionalEuro = 250.0,
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.edgeSizingKey).isEqualTo("E:S:R:B:65:70:TC:1000:5")
        assertThat(decision.edgeTargetNotional).isEqualTo(1_000.0)
        assertThat(decision.adjustedAllocationPercent).isEqualTo(250.0)
        assertThat(decision.estimatedAdjustedNotional).isEqualTo(1_000.0)
        assertThat(decision.adjustedMaxLeverage).isEqualTo(5.0)
        assertThat(decision.adjustedMaxNotionalEuro).isEqualTo(1_000.0)
        assertThat(decision.reasons).contains("EDGE_SLICE_SIZING_APPLIED")
    }

    @Test
    fun `does not apply edge sizing to weaker ETH clean slices outside trend bucket`() {
        val decision =
            allocator(
                edgeSizing = "E:S:R:B:65:70:TC:1000:5",
            ).evaluate(
                input(
                    symbol = "ETHEUR",
                    signal = TradeSignal.WOULD_SELL,
                    requestedAllocationPercent = 50.0,
                    requestedMaxLeverage = 3.0,
                    entryRegime = "RANGE",
                    entryRangeBias = "RANGE_BEARISH_DRIFT",
                    entryConfidenceV3Verdict = "TRADE_CLEAN",
                    entryTrendStabilityScore = 58.4,
                    portfolioValue = 400.0,
                    maxNotionalEuro = 250.0,
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.edgeSizingKey).isNull()
        assertThat(decision.edgeTargetNotional).isNull()
        assertThat(decision.adjustedAllocationPercent).isEqualTo(50.0)
        assertThat(decision.estimatedAdjustedNotional).isEqualTo(200.0)
        assertThat(decision.adjustedMaxLeverage).isEqualTo(3.0)
        assertThat(decision.adjustedMaxNotionalEuro).isEqualTo(250.0)
        assertThat(decision.reasons).doesNotContain("EDGE_SLICE_SIZING_APPLIED")
    }

    @Test
    fun `scales less proven ETH buy override slice down to probation sizing`() {
        val decision =
            allocator(
                edgeSizing = "E:S:R:B:65:70:T:1000:5,E:B:R:B:65:70:N:150:H,E:S:R:B:60:65:N:75:H",
            ).evaluate(
                input(
                    symbol = "ETHEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 50.0,
                    requestedMaxLeverage = 3.0,
                    entryRegime = "RANGE",
                    entryRangeBias = "RANGE_BEARISH_DRIFT",
                    entryConfidenceV3Verdict = "NO_TRADE_WEAK_FOLLOW_THROUGH",
                    entryTrendStabilityScore = 66.4,
                    portfolioValue = 400.0,
                    maxNotionalEuro = 250.0,
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.edgeSizingKey).isEqualTo("E:B:R:B:65:70:N:150:H")
        assertThat(decision.edgeTargetNotional).isEqualTo(150.0)
        assertThat(decision.adjustedAllocationPercent).isEqualTo(37.5)
        assertThat(decision.estimatedAdjustedNotional).isEqualTo(150.0)
        assertThat(decision.adjustedMaxLeverage).isEqualTo(1.5)
        assertThat(decision.adjustedMaxNotionalEuro).isEqualTo(150.0)
    }

    @Test
    fun `scales ETH sell weak follow probation slice down to defensive sizing`() {
        val decision =
            allocator(
                edgeSizing = "E:S:R:B:65:70:T:1000:5,E:B:R:B:65:70:N:150:H,E:S:R:B:60:65:N:75:H",
            ).evaluate(
                input(
                    symbol = "ETHEUR",
                    signal = TradeSignal.WOULD_SELL,
                    requestedAllocationPercent = 50.0,
                    requestedMaxLeverage = 3.0,
                    entryRegime = "RANGE",
                    entryRangeBias = "RANGE_BEARISH_DRIFT",
                    entryConfidenceV3Verdict = "NO_TRADE_WEAK_FOLLOW_THROUGH",
                    entryTrendStabilityScore = 63.0,
                    portfolioValue = 400.0,
                    maxNotionalEuro = 250.0,
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.edgeSizingKey).isEqualTo("E:S:R:B:60:65:N:75:H")
        assertThat(decision.edgeTargetNotional).isEqualTo(75.0)
        assertThat(decision.adjustedAllocationPercent).isEqualTo(18.75)
        assertThat(decision.estimatedAdjustedNotional).isEqualTo(75.0)
        assertThat(decision.adjustedMaxLeverage).isEqualTo(1.5)
        assertThat(decision.adjustedMaxNotionalEuro).isEqualTo(75.0)
    }

    @Test
    fun `does not edge scale paused ETH bullish drift buy weak follow through probation slice`() {
        val decision =
            allocator(
                edgeSizing = "E:S:R:B:65:70:T:1000:5,E:B:R:B:65:70:N:150:H,E:S:R:B:60:65:N:75:H",
            ).evaluate(
                input(
                    symbol = "ETHEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 50.0,
                    requestedMaxLeverage = 3.0,
                    entryRegime = "RANGE",
                    entryRangeBias = "RANGE_BULLISH_DRIFT",
                    entryConfidenceV3Verdict = "NO_TRADE_WEAK_FOLLOW_THROUGH",
                    entryTrendStabilityScore = 71.7,
                    portfolioValue = 400.0,
                    maxNotionalEuro = 250.0,
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.edgeSizingKey).isNull()
        assertThat(decision.edgeTargetNotional).isNull()
        assertThat(decision.estimatedAdjustedNotional).isEqualTo(200.0)
        assertThat(decision.adjustedMaxLeverage).isEqualTo(3.0)
        assertThat(decision.adjustedMaxNotionalEuro).isEqualTo(250.0)
        assertThat(decision.reasons).doesNotContain("EDGE_SLICE_SIZING_APPLIED")
    }

    @Test
    fun `scales SOL premium and weak slices while paused buy probation uses baseline sizing`() {
        val edgeSizing =
            "S:S:R:B:70:75:T:1000:5," +
                "S:S:R:B:60:65:T:100:H," +
                "S:S:R:B:60:65:N:100:H," +
                "S:S:R:B:65:70:T:75:H," +
                "S:S:R:B:65:70:N:75:H"

        val normalBuy =
            allocator(edgeSizing = edgeSizing).evaluate(
                input(
                    symbol = "SOLEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 25.0,
                    requestedMaxLeverage = 3.0,
                    entryRegime = "RANGE",
                    entryRangeBias = "RANGE_BEARISH_DRIFT",
                    entryConfidenceV3Verdict = "TRADE_CLEAN",
                    entryTrendStabilityScore = 72.4,
                    portfolioValue = 400.0,
                    maxNotionalEuro = 125.0,
                ),
            )
        val premiumSell =
            allocator(edgeSizing = edgeSizing).evaluate(
                input(
                    symbol = "SOLEUR",
                    signal = TradeSignal.WOULD_SELL,
                    requestedAllocationPercent = 25.0,
                    requestedMaxLeverage = 3.0,
                    entryRegime = "RANGE",
                    entryRangeBias = "RANGE_BEARISH_DRIFT",
                    entryConfidenceV3Verdict = "TRADE_CLEAN",
                    entryTrendStabilityScore = 72.4,
                    portfolioValue = 400.0,
                    maxNotionalEuro = 125.0,
                ),
            )
        val weakSell =
            allocator(edgeSizing = edgeSizing).evaluate(
                input(
                    symbol = "SOLEUR",
                    signal = TradeSignal.WOULD_SELL,
                    requestedAllocationPercent = 25.0,
                    requestedMaxLeverage = 3.0,
                    entryRegime = "RANGE",
                    entryRangeBias = "RANGE_BEARISH_DRIFT",
                    entryConfidenceV3Verdict = "TRADE_CLEAN",
                    entryTrendStabilityScore = 67.1,
                    portfolioValue = 400.0,
                    maxNotionalEuro = 125.0,
                ),
            )
        val weakFollowThroughProbationSell =
            allocator(edgeSizing = edgeSizing).evaluate(
                input(
                    symbol = "SOLEUR",
                    signal = TradeSignal.WOULD_SELL,
                    requestedAllocationPercent = 25.0,
                    requestedMaxLeverage = 3.0,
                    entryRegime = "RANGE",
                    entryRangeBias = "RANGE_BEARISH_DRIFT",
                    entryConfidenceV3Verdict = "NO_TRADE_WEAK_FOLLOW_THROUGH",
                    entryTrendStabilityScore = 63.0,
                    portfolioValue = 400.0,
                    maxNotionalEuro = 125.0,
                ),
            )
        val weakFollowThroughProbationBuy =
            allocator(edgeSizing = edgeSizing).evaluate(
                input(
                    symbol = "SOLEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 25.0,
                    requestedMaxLeverage = 3.0,
                    entryRegime = "RANGE",
                    entryRangeBias = "RANGE_BEARISH_DRIFT",
                    entryConfidenceV3Verdict = "NO_TRADE_WEAK_FOLLOW_THROUGH",
                    entryTrendStabilityScore = 68.3,
                    portfolioValue = 400.0,
                    maxNotionalEuro = 125.0,
                ),
            )

        assertThat(normalBuy.edgeSizingKey).isNull()
        assertThat(normalBuy.estimatedAdjustedNotional).isEqualTo(50.0)
        assertThat(normalBuy.adjustedMaxLeverage).isEqualTo(3.0)
        assertThat(normalBuy.adjustedMaxNotionalEuro).isEqualTo(125.0)

        assertThat(premiumSell.edgeSizingKey).isEqualTo("S:S:R:B:70:75:T:1000:5")
        assertThat(premiumSell.estimatedAdjustedNotional).isEqualTo(1_000.0)
        assertThat(premiumSell.adjustedMaxLeverage).isEqualTo(5.0)
        assertThat(premiumSell.adjustedMaxNotionalEuro).isEqualTo(1_000.0)

        assertThat(weakFollowThroughProbationBuy.edgeSizingKey).isNull()
        assertThat(weakFollowThroughProbationBuy.estimatedAdjustedNotional).isEqualTo(50.0)
        assertThat(weakFollowThroughProbationBuy.adjustedMaxLeverage).isEqualTo(3.0)
        assertThat(weakFollowThroughProbationBuy.adjustedMaxNotionalEuro).isEqualTo(125.0)

        assertThat(weakSell.edgeSizingKey).isEqualTo("S:S:R:B:65:70:T:75:H")
        assertThat(weakSell.estimatedAdjustedNotional).isEqualTo(75.0)
        assertThat(weakSell.adjustedMaxLeverage).isEqualTo(1.5)
        assertThat(weakSell.adjustedMaxNotionalEuro).isEqualTo(75.0)

        assertThat(weakFollowThroughProbationSell.edgeSizingKey).isEqualTo("S:S:R:B:60:65:N:100:H")
        assertThat(weakFollowThroughProbationSell.estimatedAdjustedNotional).isEqualTo(100.0)
        assertThat(weakFollowThroughProbationSell.adjustedMaxLeverage).isEqualTo(1.5)
        assertThat(weakFollowThroughProbationSell.adjustedMaxNotionalEuro).isEqualTo(100.0)
    }

    @Test
    fun `does not scale BTC when only ETH and SOL edge sizing rules are configured`() {
        val edgeSizing =
            "E:S:R:B:65:70:T:1000:5," +
                "E:B:R:B:65:70:N:150:H," +
                "S:S:R:B:70:75:T:1000:5," +
                "S:S:R:B:60:65:T:100:H," +
                "S:S:R:B:60:65:N:100:H"

        val decision =
            allocator(
                assetMultipliers = "BTCEUR:1.00,ETHEUR:1.00,SOLEUR:1.00",
                edgeSizing = edgeSizing,
            ).evaluate(
                input(
                    symbol = "BTCEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 25.0,
                    requestedMaxLeverage = 1.5,
                    entryRegime = "RANGE",
                    entryRangeBias = "RANGE_BEARISH_DRIFT",
                    entryConfidenceV3Verdict = "NO_TRADE_WEAK_FOLLOW_THROUGH",
                    entryTrendStabilityScore = 72.0,
                    portfolioValue = 400.0,
                    maxNotionalEuro = 100.0,
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.edgeSizingKey).isNull()
        assertThat(decision.edgeTargetNotional).isNull()
        assertThat(decision.adjustedMaxLeverage).isEqualTo(1.5)
        assertThat(decision.adjustedMaxNotionalEuro).isEqualTo(100.0)
        assertThat(decision.estimatedAdjustedNotional).isEqualTo(100.0)
        assertThat(decision.reasons).doesNotContain("EDGE_SLICE_SIZING_APPLIED")
    }

    @Test
    fun `does not scale XRP when only ETH and SOL edge sizing rules are configured`() {
        val edgeSizing =
            "E:S:R:B:65:70:T:1000:5," +
                "S:S:R:B:70:75:T:1000:5"

        val decision =
            allocator(
                assetMultipliers = "BTCEUR:1.00,ETHEUR:1.00,SOLEUR:1.00,XRPEUR:1.00",
                edgeSizing = edgeSizing,
            ).evaluate(
                input(
                    symbol = "XRPEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 10.0,
                    requestedMaxLeverage = 1.5,
                    entryRegime = "RANGE",
                    entryRangeBias = "RANGE_BEARISH_DRIFT",
                    entryConfidenceV3Verdict = "TRADE_CLEAN",
                    entryTrendStabilityScore = 72.0,
                    portfolioValue = 400.0,
                    maxNotionalEuro = 50.0,
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.edgeSizingKey).isNull()
        assertThat(decision.edgeTargetNotional).isNull()
        assertThat(decision.adjustedMaxLeverage).isEqualTo(1.5)
        assertThat(decision.adjustedMaxNotionalEuro).isEqualTo(50.0)
        assertThat(decision.estimatedAdjustedNotional).isEqualTo(40.0)
        assertThat(decision.reasons).doesNotContain("EDGE_SLICE_SIZING_APPLIED")
    }

    @Test
    fun `applies XRP edge sizing only when XRP rule is configured`() {
        val decision =
            allocator(
                edgeSizing = "X:B:R:B:70:75:T:100:H",
            ).evaluate(
                input(
                    symbol = "XRPEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 10.0,
                    requestedMaxLeverage = 3.0,
                    entryRegime = "RANGE",
                    entryRangeBias = "RANGE_BEARISH_DRIFT",
                    entryConfidenceV3Verdict = "TRADE_CLEAN",
                    entryTrendStabilityScore = 72.0,
                    portfolioValue = 400.0,
                    maxNotionalEuro = 50.0,
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.edgeSizingKey).isEqualTo("X:B:R:B:70:75:T:100:H")
        assertThat(decision.edgeTargetNotional).isEqualTo(100.0)
        assertThat(decision.estimatedAdjustedNotional).isEqualTo(100.0)
        assertThat(decision.adjustedMaxLeverage).isEqualTo(1.5)
        assertThat(decision.adjustedMaxNotionalEuro).isEqualTo(100.0)
    }

    @Test
    fun `uses asset target allocation instead of requested allocation when configured`() {
        val decision =
            allocator(targetAllocationPercents = "BTCEUR:25.0,ETHEUR:35.0,SOLEUR:15.0").evaluate(
                input(
                    symbol = "ETHEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 20.0,
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.targetAllocationPercent).isEqualTo(35.0)
        assertThat(decision.baseAllocationPercent).isEqualTo(35.0)
        assertThat(decision.assetMultiplier).isEqualTo(1.0)
        assertThat(decision.adjustedAllocationPercent).isEqualTo(35.0)
        assertThat(decision.estimatedAdjustedNotional).isEqualTo(200.0)
        assertThat(decision.reasons).contains("ASSET_TARGET_ALLOCATION_APPLIED")
        assertThat(decision.reasons).doesNotContain("ASSET_MULTIPLIER_APPLIED")
    }

    @Test
    fun `reduces asset target allocation when same direction exposure already exists`() {
        val decision =
            allocator(targetAllocationPercents = "BTCEUR:25.0,ETHEUR:35.0,SOLEUR:15.0").evaluate(
                input(
                    symbol = "SOLEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 20.0,
                    positions =
                        listOf(
                            position(symbol = "BTC-PERP-INTX", positionAmt = 0.005, entryPrice = 60_000.0),
                        ),
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.targetAllocationPercent).isEqualTo(15.0)
        assertThat(decision.baseAllocationPercent).isEqualTo(15.0)
        assertThat(decision.sameDirectionMultiplier).isEqualTo(0.5)
        assertThat(decision.adjustedAllocationPercent).isEqualTo(7.5)
        assertThat(decision.reasons).contains("SAME_DIRECTION_EXPOSURE_REDUCED")
    }

    @Test
    fun `reduces allocation when same direction exposure already exists`() {
        val decision =
            allocator().evaluate(
                input(
                    symbol = "SOLEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 10.0,
                    positions =
                        listOf(
                            position(symbol = "BTC-PERP-INTX", positionAmt = 0.005, entryPrice = 60_000.0),
                        ),
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.assetMultiplier).isEqualTo(0.5)
        assertThat(decision.sameDirectionMultiplier).isEqualTo(0.5)
        assertThat(decision.adjustedAllocationPercent).isEqualTo(2.5)
        assertThat(decision.reasons).contains("SAME_DIRECTION_EXPOSURE_REDUCED")
    }

    @Test
    fun `does not reduce for opposite direction exposure`() {
        val decision =
            allocator().evaluate(
                input(
                    symbol = "ETHEUR",
                    signal = TradeSignal.WOULD_BUY,
                    requestedAllocationPercent = 10.0,
                    positions =
                        listOf(
                            position(symbol = "BTC-PERP-INTX", positionAmt = -0.01, entryPrice = 60_000.0),
                        ),
                ),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.sameDirectionMultiplier).isEqualTo(1.0)
        assertThat(decision.adjustedAllocationPercent).isEqualTo(10.0)
    }

    @Test
    fun `rejects when same direction cap is reached`() {
        val decision =
            allocator(maxSameDirectionExposurePercent = 50.0, maxTotalExposurePercent = 200.0).evaluate(
                input(
                    symbol = "ETHEUR",
                    signal = TradeSignal.WOULD_BUY,
                    positions =
                        listOf(
                            position(symbol = "BTC-PERP-INTX", positionAmt = 0.02, entryPrice = 60_000.0),
                        ),
                ),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reasons).containsExactly("SAME_DIRECTION_EXPOSURE_CAP_REACHED")
    }

    @Test
    fun `rejects when total exposure cap is reached`() {
        val decision =
            allocator(maxTotalExposurePercent = 50.0).evaluate(
                input(
                    symbol = "ETHEUR",
                    signal = TradeSignal.WOULD_BUY,
                    positions =
                        listOf(
                            position(symbol = "BTC-PERP-INTX", positionAmt = -0.02, entryPrice = 60_000.0),
                        ),
                ),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reasons).containsExactly("TOTAL_EXPOSURE_CAP_REACHED")
    }

    // --- absolute notional backstop (plans/absolute-notional-backstop-v1.md) ---

    private fun solPremiumSell(
        edgeSizing: String,
        absoluteMaxNotionalEuro: Double = 2_500.0,
    ) = allocator(
        edgeSizing = edgeSizing,
        absoluteMaxNotionalEuro = absoluteMaxNotionalEuro,
    ).evaluate(
        input(
            symbol = "SOLEUR",
            signal = TradeSignal.WOULD_SELL,
            requestedAllocationPercent = 25.0,
            requestedMaxLeverage = 3.0,
            entryRegime = "RANGE",
            entryRangeBias = "RANGE_BEARISH_DRIFT",
            entryConfidenceV3Verdict = "TRADE_CLEAN",
            entryTrendStabilityScore = 72.4,
            portfolioValue = 400.0,
            maxNotionalEuro = 125.0,
        ),
    )

    @Test
    fun `current live SOL sizing is unaffected by the absolute backstop`() {
        // The deployed rule. This asserts the guard is inert at today's configuration.
        val decision = solPremiumSell("S:S:R:B:70:75:T:1000:5")

        assertThat(decision.approved).isTrue()
        assertThat(decision.estimatedAdjustedNotional).isEqualTo(1_000.0)
        assertThat(decision.reasons).doesNotContain("ABSOLUTE_NOTIONAL_CAP_EXCEEDED")
    }

    @Test
    fun `an edge rule above the absolute cap is rejected rather than clamped`() {
        // A fat-fingered extra digit on the deployed rule.
        val decision = solPremiumSell("S:S:R:B:70:75:T:120000:5")

        assertThat(decision.approved).isFalse()
        assertThat(decision.reasons).containsExactly("ABSOLUTE_NOTIONAL_CAP_EXCEEDED")
    }

    @Test
    fun `the pre-rollback SOL sizing would now be rejected`() {
        // S:S:R:B:70:75:T:12000:40 is what a stale branch nearly redeployed on 2026-08-07.
        val decision = solPremiumSell("S:S:R:B:70:75:T:12000:40")

        assertThat(decision.approved).isFalse()
        assertThat(decision.reasons).containsExactly("ABSOLUTE_NOTIONAL_CAP_EXCEEDED")
    }

    @Test
    fun `notional exactly at the absolute cap still approves`() {
        val decision = solPremiumSell("S:S:R:B:70:75:T:2500:5", absoluteMaxNotionalEuro = 2_500.0)

        assertThat(decision.approved).isTrue()
        assertThat(decision.estimatedAdjustedNotional).isEqualTo(2_500.0)
    }

    @Test
    fun `a non-positive absolute cap disables the backstop`() {
        val decision = solPremiumSell("S:S:R:B:70:75:T:120000:5", absoluteMaxNotionalEuro = 0.0)

        assertThat(decision.approved).isTrue()
        assertThat(decision.reasons).doesNotContain("ABSOLUTE_NOTIONAL_CAP_EXCEEDED")
    }

    private fun allocator(
        maxSameDirectionExposurePercent: Double = 60.0,
        maxTotalExposurePercent: Double = 100.0,
        targetAllocationPercents: String = "",
        policySizing: String = "",
        policyMultipliers: String = "",
        policyMaxLeverage: String = "",
        edgeSizing: String = "",
        assetMultipliers: String = "BTCEUR:0.60,ETHEUR:1.00,SOLEUR:0.50",
        absoluteMaxNotionalEuro: Double = 2_500.0,
    ): MultiAssetExposureAllocator =
        MultiAssetExposureAllocator(
            FuturesMultiAssetExposureAllocatorConfig(
                enabled = true,
                targetAllocationPercents = targetAllocationPercents,
                assetMultipliers = assetMultipliers,
                policySizing = policySizing,
                policyMultipliers = policyMultipliers,
                policyMaxLeverage = policyMaxLeverage,
                edgeSizing = edgeSizing,
                sameDirectionExposureMultiplier = 0.50,
                maxSameDirectionExposurePercent = maxSameDirectionExposurePercent,
                maxTotalExposurePercent = maxTotalExposurePercent,
                absoluteMaxNotionalEuro = absoluteMaxNotionalEuro,
            ),
        )

    private fun input(
        symbol: String,
        signal: TradeSignal,
        requestedAllocationPercent: Double = 10.0,
        requestedMaxLeverage: Double = 3.0,
        entryRegime: String? = null,
        entryRangeBias: String? = null,
        entryArchetypePolicyId: String? = null,
        entryConfidenceV3Verdict: String? = null,
        entryTrendStabilityScore: Double? = null,
        portfolioValue: Double = 1_000.0,
        maxNotionalEuro: Double = 200.0,
        positions: List<FuturesLiveExecutionService.PositionSnapshot> = emptyList(),
    ): MultiAssetExposureAllocator.Input =
        MultiAssetExposureAllocator.Input(
            symbol = symbol,
            signal = signal,
            entryRegime = entryRegime,
            entryRangeBias = entryRangeBias,
            entryArchetypePolicyId = entryArchetypePolicyId,
            entryConfidenceV3Verdict = entryConfidenceV3Verdict,
            entryTrendStabilityScore = entryTrendStabilityScore,
            requestedAllocationPercent = requestedAllocationPercent,
            requestedMaxLeverage = requestedMaxLeverage,
            portfolioValue = portfolioValue,
            maxNotionalEuro = maxNotionalEuro,
            accountSnapshot =
                FuturesLiveExecutionService.AccountSnapshot(
                    totalWalletBalance = 1_000.0,
                    availableBalance = 1_000.0,
                    positions = positions,
                ),
        )

    private fun position(
        symbol: String,
        positionAmt: Double,
        entryPrice: Double,
    ): FuturesLiveExecutionService.PositionSnapshot =
        FuturesLiveExecutionService.PositionSnapshot(
            symbol = symbol,
            positionAmt = positionAmt,
            entryPrice = entryPrice,
            unrealizedPnl = 0.0,
            leverage = 1,
        )
}
