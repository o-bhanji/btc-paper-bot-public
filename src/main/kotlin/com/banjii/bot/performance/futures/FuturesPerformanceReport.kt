package com.banjii.bot.performance.futures

data class FuturesPerformanceReport(
    val totalRuns: Int,
    val approvedSignals: Int,
    val rejectedSignals: Int,
    val wouldBuySignals: Int,
    val wouldSellSignals: Int,
    val holdSignals: Int,
    val latestPortfolioValue: Double,
    val latestPnl: Double,
    val latestPrice: Double,
    val latestExposurePercent: Double,
    val maxDrawdownPercent: Double,
    val totalEstimatedFees: Double,
    val totalEstimatedSlippage: Double,
    val totalEstimatedCosts: Double,
    val lifecycleExitCount: Int,
    val lifecyclePreventedFlipCount: Int,
    val lifecycleCloseOnlyCount: Int,
    val lifecycleExitReasonCounts: Map<String, Int>,
    val intentCount: Int,
    val intentStatusCounts: Map<String, Int>,
    val intentFailureReasonCounts: Map<String, Int>,
    val avgIntentLatencySeconds: Double,
    val regimeStats: List<FuturesRegimeStat>,
)

data class FuturesRegimeStat(
    val regime: String,
    val records: Int,
    val approvedSignals: Int,
    val rejectedSignals: Int,
    val wouldBuySignals: Int,
    val wouldSellSignals: Int,
    val holdSignals: Int,
    val avgPnl: Double,
)
