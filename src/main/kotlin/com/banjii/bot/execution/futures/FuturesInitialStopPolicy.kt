package com.banjii.bot.execution.futures

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias

object FuturesInitialStopPolicy {
    data class Input(
        val enabled: Boolean,
        val defaultStopLossPercent: Double,
        val rangeNeutralLowerEdgeBuyStopLossPercent: Double,
        val rangeDriftReversalStopLossPercent: Double,
        val rangeDriftContinuationStopLossPercent: Double,
        val ethBullishDriftBuyWeakFollowThroughProbationStopLossPercent: Double,
        val signal: TradeSignal,
        val regime: MarketRegime,
        val rangeBias: RangeBias?,
        val rangeNeutralContext: String?,
        val entryArchetypePolicyId: String?,
        val bullishDriftBuyContinuationEnabled: Boolean = false,
    )

    data class Decision(
        val stopLossPercent: Double,
        val reason: Reason,
    )

    enum class Reason {
        DEFAULT_DISABLED,
        DEFAULT_NON_RANGE,
        DEFAULT_NO_CONTEXT_MATCH,
        RANGE_NEUTRAL_LOWER_EDGE_BUY,
        RANGE_BEARISH_DRIFT_BUY,
        RANGE_BEARISH_DRIFT_SELL,
        RANGE_BULLISH_DRIFT_BUY,
        RANGE_BULLISH_DRIFT_SELL,
        ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION,
    }

    fun evaluate(input: Input): Decision {
        val defaultStop = input.defaultStopLossPercent.coerceAtLeast(MIN_STOP_PERCENT)
        if (!input.enabled) return Decision(defaultStop, Reason.DEFAULT_DISABLED)
        if (input.regime != MarketRegime.RANGE) return Decision(defaultStop, Reason.DEFAULT_NON_RANGE)

        val selected =
            when {
                isEthBullishDriftBuyWeakFollowThroughProbation(input) ->
                    Decision(
                        stopLossPercent = input.ethBullishDriftBuyWeakFollowThroughProbationStopLossPercent,
                        reason = Reason.ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION,
                    )
                isRangeNeutralLowerEdgeBuy(input) ->
                    Decision(
                        stopLossPercent = input.rangeNeutralLowerEdgeBuyStopLossPercent,
                        reason = Reason.RANGE_NEUTRAL_LOWER_EDGE_BUY,
                    )
                isRangeBearishDriftBuy(input) ->
                    Decision(
                        stopLossPercent = input.rangeDriftReversalStopLossPercent,
                        reason = Reason.RANGE_BEARISH_DRIFT_BUY,
                    )
                isRangeBullishDriftSell(input) ->
                    Decision(
                        stopLossPercent = input.rangeDriftReversalStopLossPercent,
                        reason = Reason.RANGE_BULLISH_DRIFT_SELL,
                    )
                isRangeBearishDriftSell(input) ->
                    Decision(
                        stopLossPercent = input.rangeDriftContinuationStopLossPercent,
                        reason = Reason.RANGE_BEARISH_DRIFT_SELL,
                    )
                // The mirror of the branch above: buying into bullish drift is the other continuation
                // case, and it fell through to the default stop while its counterpart did not.
                isRangeBullishDriftBuy(input) ->
                    Decision(
                        stopLossPercent = input.rangeDriftContinuationStopLossPercent,
                        reason = Reason.RANGE_BULLISH_DRIFT_BUY,
                    )
                else -> Decision(defaultStop, Reason.DEFAULT_NO_CONTEXT_MATCH)
            }

        return selected.copy(stopLossPercent = selected.stopLossPercent.coerceAtLeast(MIN_STOP_PERCENT))
    }

    private fun isRangeNeutralLowerEdgeBuy(input: Input): Boolean =
        input.signal == TradeSignal.WOULD_BUY &&
            input.rangeBias == RangeBias.RANGE_NEUTRAL &&
            input.rangeNeutralContext == LOWER_EDGE_STABILIZING

    private fun isEthBullishDriftBuyWeakFollowThroughProbation(input: Input): Boolean =
        input.entryArchetypePolicyId == ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION

    private fun isRangeBearishDriftBuy(input: Input): Boolean =
        input.signal == TradeSignal.WOULD_BUY && input.rangeBias == RangeBias.RANGE_BEARISH_DRIFT

    private fun isRangeBullishDriftBuy(input: Input): Boolean =
        input.bullishDriftBuyContinuationEnabled &&
            input.signal == TradeSignal.WOULD_BUY &&
            input.rangeBias == RangeBias.RANGE_BULLISH_DRIFT

    private fun isRangeBullishDriftSell(input: Input): Boolean =
        input.signal == TradeSignal.WOULD_SELL && input.rangeBias == RangeBias.RANGE_BULLISH_DRIFT

    private fun isRangeBearishDriftSell(input: Input): Boolean =
        input.signal == TradeSignal.WOULD_SELL && input.rangeBias == RangeBias.RANGE_BEARISH_DRIFT

    private const val LOWER_EDGE_STABILIZING = "LOWER_EDGE_STABILIZING"
    private const val ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION =
        "ETH_BULLISH_DRIFT_BUY_WEAK_FOLLOW_THROUGH_PROBATION"
    private const val MIN_STOP_PERCENT = 0.01
}
