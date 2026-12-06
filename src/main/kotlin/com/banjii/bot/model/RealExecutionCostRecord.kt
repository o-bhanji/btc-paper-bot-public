package com.banjii.bot.model

data class RealExecutionCostRecord(
    val recordId: String,
    val intentId: String,
    val orderId: String,
    val symbol: String,
    val executionMode: ExecutionMode,
    val lifecycleStage: String,
    val side: OrderSide,
    val referencePrice: Double,
    val averageFillPrice: Double,
    val filledQuantity: Double,
    val feeAmount: Double,
    val feeCurrency: String?,
    val slippageBps: Double,
    val effectiveFeePercent: Double,
    val allInCostPercent: Double,
    val capturedAt: String,
    val sourceDecisionTimestamp: String,
)
