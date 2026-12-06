package com.banjii.bot.model

data class OrderIntent(
    val intentId: String,
    val sourceDecisionTimestamp: String,
    val symbol: String,
    val strategyVersion: String,
    val experimentName: String?,
    val executionMode: ExecutionMode,
    val side: OrderSide,
    val estimatedPrice: Double,
    val requestedTradeAllocationPercent: Double,
    val estimatedNotionalEur: Double,
    val estimatedQuantityBtc: Double,
    val riskApproved: Boolean,
    val strategyReason: String,
    val riskReason: String,
    val status: OrderIntentStatus,
    val statusReason: String,
    val createdAt: String,
    val updatedAt: String,
    val entryRegime: String? = null,
    val entryRangeBias: String? = null,
    val entryRangeNeutralContext: String? = null,
    val initialStopLossPercent: Double? = null,
    val initialStopReason: String? = null,
    /**
     * The venue's order id, recorded when an entry is left resting on the book.
     *
     * Market entries never needed it: they resolved inside the submission that created them, so the
     * id only ever appeared in [statusReason] as prose. A resting order has to be found again on a
     * later invocation — possibly after a cold start — and prose is not a lookup key.
     */
    val venueOrderId: String? = null,
    /**
     * When the venue will expire a resting order, as ISO-8601.
     *
     * Held so the bot can tell "still waiting" from "should be long gone" without trusting its own
     * clock arithmetic to match the `end_time` it sent.
     */
    val restingExpiresAt: String? = null,
    /**
     * The protective stop submitted with a resting entry, as the venue holds it.
     *
     * A market entry hands its stop straight to the position guardian, because submission and fill
     * are the same event. A resting entry fills in a later invocation, and the price that produced
     * the stop is long gone by then — recomputing it there would yield a different number from the
     * one Coinbase is actually holding, and the guardian would trail from a stop that does not
     * exist. So the submitted value is carried rather than recalculated.
     */
    val attachedStopPrice: Double? = null,
) {
    companion object {
        fun fromApprovedDecision(
            decision: DecisionRecord,
            executionMode: ExecutionMode,
            createdAt: String = decision.timestamp,
        ): OrderIntent? {
            if (!decision.riskApproved) {
                return null
            }

            val side =
                when (decision.tradeSignal) {
                    TradeSignal.WOULD_BUY.name -> OrderSide.BUY
                    TradeSignal.WOULD_SELL.name -> OrderSide.SELL
                    else -> return null
                }
            val estimatedNotionalEur = decision.estimatedNotionalEur(side)
            val estimatedQuantityBtc =
                if (decision.latestPrice > 0.0) {
                    estimatedNotionalEur / decision.latestPrice
                } else {
                    0.0
                }
            val status = executionMode.initialStatus()

            return OrderIntent(
                intentId = "${decision.symbol}#${decision.timestamp}#${side.name}",
                sourceDecisionTimestamp = decision.timestamp,
                symbol = decision.symbol,
                strategyVersion = decision.strategyVersion,
                experimentName = decision.experimentName,
                executionMode = executionMode,
                side = side,
                estimatedPrice = decision.latestPrice,
                requestedTradeAllocationPercent = decision.effectiveTradeAllocationPercent,
                estimatedNotionalEur = estimatedNotionalEur,
                estimatedQuantityBtc = estimatedQuantityBtc,
                riskApproved = decision.riskApproved,
                strategyReason = decision.strategyReason,
                riskReason = decision.riskReason,
                status = status,
                statusReason = executionMode.initialStatusReason(),
                createdAt = createdAt,
                updatedAt = createdAt,
            )
        }

        private fun DecisionRecord.estimatedNotionalEur(side: OrderSide): Double {
            val allocation = effectiveTradeAllocationPercent / 100.0

            return when (side) {
                OrderSide.BUY -> eurBalance * allocation
                OrderSide.SELL -> btcBalance * latestPrice * allocation
            }
        }

        private fun ExecutionMode.initialStatus(): OrderIntentStatus =
            when (this) {
                ExecutionMode.PAPER -> OrderIntentStatus.SKIPPED
                ExecutionMode.DRY_RUN,
                ExecutionMode.FUTURES_LIVE,
                -> OrderIntentStatus.CREATED
            }

        private fun ExecutionMode.initialStatusReason(): String =
            when (this) {
                ExecutionMode.PAPER -> "Paper mode only"
                ExecutionMode.DRY_RUN -> "Ready for dry-run execution"
                ExecutionMode.FUTURES_LIVE -> "Ready for futures paper execution"
            }
    }
}
