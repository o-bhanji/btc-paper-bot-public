package com.banjii.bot.execution.futures

import com.banjii.bot.model.FuturesExecutionApproval
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.portfolio.PaperTradeResult

interface FuturesLiveExecutionService {
    data class PositionSnapshot(
        val symbol: String,
        val positionAmt: Double,
        val entryPrice: Double,
        val unrealizedPnl: Double,
        val leverage: Int,
        val markPrice: Double? = null,
    )

    data class AccountSnapshot(
        val totalWalletBalance: Double,
        val availableBalance: Double,
        val positions: List<PositionSnapshot>,
    )

    data class Request(
        val symbol: String,
        val dryRunEnabled: Boolean,
        val portfolio: PaperPortfolio,
        val signal: TradeSignal,
        val riskDecision: RiskDecision,
        val latestPrice: Double,
        val tradeAllocationPercent: Double,
        val tradingFeePercent: Double,
        val slippagePercent: Double,
        val maxLeverage: Double,
        val requireExchangeStopLoss: Boolean,
        val stopLossPercent: Double,
        val stopTriggerPrice: Double? = null,
        val tpSlExchangeSyncEnabled: Boolean = false,
        val replaceProtectiveStopBeforeSubmit: Boolean = false,
        val maxNotionalEuro: Double,
        val maxDailyLossEuro: Double,
        val entryRegime: String? = null,
        val entryRangeBias: String? = null,
        val entryRangeNeutralContext: String? = null,
        val initialStopLossPercent: Double? = null,
        val initialStopReason: String? = null,
        val entryArchetypePolicyId: String? = null,
        val entryConfidenceV3Verdict: String? = null,
        val entryTrendStabilityScore: Double? = null,
        val executionIntent: FuturesExecutionIntent = FuturesExecutionIntent.NORMAL_ENTRY,
        val executionApproval: FuturesExecutionApproval =
            if (riskDecision.approved) {
                FuturesExecutionApproval.ENTRY_APPROVED
            } else {
                FuturesExecutionApproval.ENTRY_REJECTED
            },
    )

    fun fetchAccountSnapshot(): AccountSnapshot

    fun applySignal(request: Request): PaperTradeResult

    fun retryDeferredRealCostCapture(symbol: String) = Unit
}
