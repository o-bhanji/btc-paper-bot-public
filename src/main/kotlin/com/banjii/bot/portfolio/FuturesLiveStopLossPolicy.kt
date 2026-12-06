package com.banjii.bot.portfolio

import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.TradeSignal

object FuturesLiveStopLossPolicy {
    fun stopTriggered(
        portfolio: PaperPortfolio,
        latestPrice: Double,
        stopLossPercent: Double,
        requireExchangeStopLoss: Boolean,
    ): Boolean {
        if (!requireExchangeStopLoss) return false
        if (portfolio.btcBalance <= 0.0) return false
        if (portfolio.lastPrice <= 0.0) return false
        val drawdownPercent = ((portfolio.lastPrice - latestPrice) / portfolio.lastPrice) * 100.0
        return drawdownPercent >= stopLossPercent
    }

    fun stopSignal(): TradeSignal = TradeSignal.WOULD_SELL
}
