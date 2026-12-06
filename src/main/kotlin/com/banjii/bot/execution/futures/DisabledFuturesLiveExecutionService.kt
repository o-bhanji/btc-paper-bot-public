package com.banjii.bot.execution.futures

import com.banjii.bot.logging.BotLogger
import com.banjii.bot.portfolio.PaperTradeResult

class DisabledFuturesLiveExecutionService : FuturesLiveExecutionService {
    override fun fetchAccountSnapshot(): FuturesLiveExecutionService.AccountSnapshot =
        FuturesLiveExecutionService.AccountSnapshot(
            totalWalletBalance = 0.0,
            availableBalance = 0.0,
            positions = emptyList(),
        )

    override fun applySignal(request: FuturesLiveExecutionService.Request): PaperTradeResult {
        BotLogger.info(
            "FUTURES_LIVE execution service is disabled in this build. Returning no-op trade result.",
        )
        return PaperTradeResult(portfolio = request.portfolio)
    }

    override fun retryDeferredRealCostCapture(symbol: String) = Unit
}
