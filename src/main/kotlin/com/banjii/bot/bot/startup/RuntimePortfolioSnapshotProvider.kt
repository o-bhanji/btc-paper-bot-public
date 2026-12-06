package com.banjii.bot.bot.startup

import com.banjii.bot.execution.futures.FuturesLiveExecutionService
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.PaperPortfolio

object RuntimePortfolioSnapshotProvider {
    @Suppress("LongParameterList")
    fun snapshot(
        executionMode: ExecutionMode,
        futuresLiveExecutionService: FuturesLiveExecutionService?,
        symbol: String,
        latestPrice: Double,
        fallback: PaperPortfolio,
    ): PaperPortfolio {
        return when (executionMode) {
            ExecutionMode.FUTURES_LIVE ->
                snapshotFromFuturesLive(
                    futuresLiveExecutionService = futuresLiveExecutionService,
                    symbol = symbol,
                    latestPrice = latestPrice,
                    fallback = fallback,
                )
            ExecutionMode.PAPER, ExecutionMode.DRY_RUN -> fallback
        }
    }

    private fun snapshotFromFuturesLive(
        futuresLiveExecutionService: FuturesLiveExecutionService?,
        symbol: String,
        latestPrice: Double,
        fallback: PaperPortfolio,
    ): PaperPortfolio {
        val snapshot =
            futuresLiveExecutionService
                ?.let { service ->
                    runCatching { service.fetchAccountSnapshot() }
                        .onFailure { throwable ->
                            BotLogger.info(
                                "Failed to fetch futures account snapshot for mode=FUTURES_LIVE. " +
                                    "Falling back to track portfolio for this decision record. " +
                                    "reason=${throwable.message}",
                            )
                        }
                        .getOrNull()
                }

        return if (snapshot == null) {
            fallback
        } else {
            val symbolPosition =
                snapshot.positions.firstOrNull { position ->
                    position.symbol.equals(symbol, ignoreCase = true)
                }
            val baseExposure = symbolPosition?.positionAmt ?: 0.0
            val quoteBalance = snapshot.availableBalance
            val portfolioValue = quoteBalance + (baseExposure * latestPrice)
            fallback.copy(
                eurBalance = quoteBalance,
                btcBalance = baseExposure,
                initialEurBalance = quoteBalance,
                lastPrice = latestPrice,
                portfolioValue = portfolioValue,
                pnl = 0.0,
            )
        }
    }
}
