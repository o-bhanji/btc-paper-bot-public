package com.banjii.bot.execution.futures

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class FuturesInitialStopPolicyTest {
    @Test
    fun `uses default stop when context policy is disabled`() {
        val decision =
            FuturesInitialStopPolicy.evaluate(
                baseInput(
                    enabled = false,
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                ),
            )

        assertThat(decision.stopLossPercent).isEqualTo(DEFAULT_STOP)
        assertThat(decision.reason).isEqualTo(FuturesInitialStopPolicy.Reason.DEFAULT_DISABLED)
    }

    @Test
    fun `uses neutral lower-edge buy stop for range neutral stabilizing buy`() {
        val decision =
            FuturesInitialStopPolicy.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_NEUTRAL,
                    rangeNeutralContext = "LOWER_EDGE_STABILIZING",
                ),
            )

        assertThat(decision.stopLossPercent).isEqualTo(RANGE_NEUTRAL_STOP)
        assertThat(decision.reason)
            .isEqualTo(FuturesInitialStopPolicy.Reason.RANGE_NEUTRAL_LOWER_EDGE_BUY)
    }

    @Test
    fun `uses drift reversal stop for range bearish drift buy`() {
        val decision =
            FuturesInitialStopPolicy.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                ),
            )

        assertThat(decision.stopLossPercent).isEqualTo(DRIFT_REVERSAL_STOP)
        assertThat(decision.reason).isEqualTo(FuturesInitialStopPolicy.Reason.RANGE_BEARISH_DRIFT_BUY)
    }

    @Test
    fun `uses drift reversal stop for range bullish drift sell`() {
        val decision =
            FuturesInitialStopPolicy.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_SELL,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                ),
            )

        assertThat(decision.stopLossPercent).isEqualTo(DRIFT_REVERSAL_STOP)
        assertThat(decision.reason).isEqualTo(FuturesInitialStopPolicy.Reason.RANGE_BULLISH_DRIFT_SELL)
    }

    @Test
    fun `uses tighter stop for ETH bullish drift buy weak follow through probation policy`() {
        val decision =
            FuturesInitialStopPolicy.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                    entryArchetypePolicyId = "ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION",
                ),
            )

        assertThat(decision.stopLossPercent).isEqualTo(ETH_BULLISH_DRIFT_BUY_PROBATION_STOP)
        assertThat(decision.reason)
            .isEqualTo(
                FuturesInitialStopPolicy.Reason
                    .ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION,
            )
    }

    @Test
    fun `uses drift continuation stop for range bearish drift sell`() {
        val decision =
            FuturesInitialStopPolicy.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_SELL,
                    rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                ),
            )

        assertThat(decision.stopLossPercent).isEqualTo(DRIFT_CONTINUATION_STOP)
        assertThat(decision.reason).isEqualTo(FuturesInitialStopPolicy.Reason.RANGE_BEARISH_DRIFT_SELL)
    }

    @Test
    fun `uses default stop outside range`() {
        val decision =
            FuturesInitialStopPolicy.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    regime = MarketRegime.TREND_UP,
                    rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                ),
            )

        assertThat(decision.stopLossPercent).isEqualTo(DEFAULT_STOP)
        assertThat(decision.reason).isEqualTo(FuturesInitialStopPolicy.Reason.DEFAULT_NON_RANGE)
    }

    /**
     * Pins today's behaviour, which is the whole reason the flag exists: a bullish-drift buy is the
     * mirror of the bearish-drift sell above, and it currently takes the widest stop in the system
     * rather than the continuation width named for it.
     */
    @Test
    fun `falls through to the default stop for range bullish drift buy while the flag is off`() {
        val decision =
            FuturesInitialStopPolicy.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                ),
            )

        assertThat(decision.stopLossPercent).isEqualTo(DEFAULT_STOP)
        assertThat(decision.reason).isEqualTo(FuturesInitialStopPolicy.Reason.DEFAULT_NO_CONTEXT_MATCH)
    }

    @Test
    fun `uses drift continuation stop for range bullish drift buy when enabled`() {
        val decision =
            FuturesInitialStopPolicy.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                    bullishDriftBuyContinuationEnabled = true,
                ),
            )

        assertThat(decision.stopLossPercent).isEqualTo(DRIFT_CONTINUATION_STOP)
        assertThat(decision.reason).isEqualTo(FuturesInitialStopPolicy.Reason.RANGE_BULLISH_DRIFT_BUY)
    }

    /**
     * The probation slice already carries a bespoke, tighter width. The new branch matches the same
     * bias and side, so precedence has to keep the archetype ahead of it — otherwise enabling this
     * flag would silently loosen an unproven slice from 0.6% to 0.9%.
     */
    @Test
    fun `keeps the ETH probation stop ahead of the bullish drift buy branch`() {
        val decision =
            FuturesInitialStopPolicy.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                    entryArchetypePolicyId = "ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION",
                    bullishDriftBuyContinuationEnabled = true,
                ),
            )

        assertThat(decision.stopLossPercent).isEqualTo(ETH_BULLISH_DRIFT_BUY_PROBATION_STOP)
        assertThat(decision.reason)
            .isEqualTo(
                FuturesInitialStopPolicy.Reason
                    .ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION,
            )
    }

    @Test
    fun `leaves the other drift cells untouched when the flag is on`() {
        val bullishSell =
            FuturesInitialStopPolicy.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_SELL,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                    bullishDriftBuyContinuationEnabled = true,
                ),
            )
        val bearishBuy =
            FuturesInitialStopPolicy.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                    bullishDriftBuyContinuationEnabled = true,
                ),
            )

        assertThat(bullishSell.reason).isEqualTo(FuturesInitialStopPolicy.Reason.RANGE_BULLISH_DRIFT_SELL)
        assertThat(bullishSell.stopLossPercent).isEqualTo(DRIFT_REVERSAL_STOP)
        assertThat(bearishBuy.reason).isEqualTo(FuturesInitialStopPolicy.Reason.RANGE_BEARISH_DRIFT_BUY)
        assertThat(bearishBuy.stopLossPercent).isEqualTo(DRIFT_REVERSAL_STOP)
    }

    @Test
    fun `stays on the default stop outside range even with the flag on`() {
        val decision =
            FuturesInitialStopPolicy.evaluate(
                baseInput(
                    signal = TradeSignal.WOULD_BUY,
                    regime = MarketRegime.HIGH_VOLATILITY,
                    rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                    bullishDriftBuyContinuationEnabled = true,
                ),
            )

        assertThat(decision.stopLossPercent).isEqualTo(DEFAULT_STOP)
        assertThat(decision.reason).isEqualTo(FuturesInitialStopPolicy.Reason.DEFAULT_NON_RANGE)
    }

    private fun baseInput(
        enabled: Boolean = true,
        signal: TradeSignal = TradeSignal.HOLD,
        regime: MarketRegime = MarketRegime.RANGE,
        rangeBias: RangeBias? = null,
        rangeNeutralContext: String? = null,
        entryArchetypePolicyId: String? = null,
        bullishDriftBuyContinuationEnabled: Boolean = false,
    ): FuturesInitialStopPolicy.Input =
        FuturesInitialStopPolicy.Input(
            enabled = enabled,
            defaultStopLossPercent = DEFAULT_STOP,
            rangeNeutralLowerEdgeBuyStopLossPercent = RANGE_NEUTRAL_STOP,
            rangeDriftReversalStopLossPercent = DRIFT_REVERSAL_STOP,
            rangeDriftContinuationStopLossPercent = DRIFT_CONTINUATION_STOP,
            ethBullishDriftBuyWeakFollowThroughProbationStopLossPercent = ETH_BULLISH_DRIFT_BUY_PROBATION_STOP,
            signal = signal,
            regime = regime,
            rangeBias = rangeBias,
            rangeNeutralContext = rangeNeutralContext,
            entryArchetypePolicyId = entryArchetypePolicyId,
            bullishDriftBuyContinuationEnabled = bullishDriftBuyContinuationEnabled,
        )

    private companion object {
        const val DEFAULT_STOP = 1.5
        const val RANGE_NEUTRAL_STOP = 0.8
        const val DRIFT_REVERSAL_STOP = 0.75
        const val DRIFT_CONTINUATION_STOP = 0.9
        const val ETH_BULLISH_DRIFT_BUY_PROBATION_STOP = 0.6
    }
}
