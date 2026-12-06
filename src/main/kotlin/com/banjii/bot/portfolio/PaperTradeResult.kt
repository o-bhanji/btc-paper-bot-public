package com.banjii.bot.portfolio

import com.banjii.bot.model.PaperPortfolio

data class PaperTradeResult(
    val portfolio: PaperPortfolio,
    val estimatedFeeEur: Double = 0.0,
    val estimatedSlippageCostEur: Double = 0.0,
    val totalEstimatedCostEur: Double = estimatedFeeEur + estimatedSlippageCostEur,
    val futuresStopTriggered: Boolean = false,
    val futuresLeveragedAllocationPercent: Double? = null,
    val futuresNotionalCapHit: Boolean = false,
    val futuresDailyLossBlocked: Boolean = false,
    val futuresLifecycleCloseRequestedQty: Double? = null,
    val futuresLifecycleCloseExecutedQty: Double? = null,
    val futuresLifecycleCloseOnlyUsed: Boolean = false,
    val futuresLifecyclePreventedFlip: Boolean = false,
    val futuresLifecycleResultingPositionAfterClose: Double? = null,
    val futuresPartialTpSkippedSmallPosition: Boolean = false,
    val futuresProtectiveStopUpdated: Boolean = false,
    val futuresOrderSubmitted: Boolean = false,
    val futuresOrderId: String? = null,
    val futuresPositionSide: String? = null,
    val futuresEntryPrice: Double? = null,
    val futuresExecutedQuantity: Double? = null,
    val futuresInitialStopPrice: Double? = null,
)
