package com.banjii.bot.portfolio

import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.TradeSignal

class PaperPortfolioService {
    fun createInitialPortfolio(
        initialEurBalance: Double,
        latestPrice: Double,
    ): PaperPortfolio =
        buildPortfolio(
            eurBalance = initialEurBalance,
            btcBalance = 0.0,
            initialEurBalance = initialEurBalance,
            latestPrice = latestPrice,
        )

    fun applySignal(
        portfolio: PaperPortfolio,
        signal: TradeSignal,
        riskDecision: RiskDecision,
        latestPrice: Double,
        tradeAllocationPercent: Double = 20.0,
        tradingFeePercent: Double = 0.10,
        slippagePercent: Double = 0.05,
    ): PaperTradeResult {
        if (!riskDecision.approved) {
            return PaperTradeResult(portfolio = portfolio.withUpdatedPrice(latestPrice))
        }
        val effectiveTradeAllocationPercent =
            riskDecision.tradeAllocationPercentOverride
                ?: tradeAllocationPercent

        return when (signal) {
            TradeSignal.WOULD_BUY ->
                buyWithEurAllocation(
                    portfolio = portfolio,
                    latestPrice = latestPrice,
                    tradeAllocationPercent = effectiveTradeAllocationPercent,
                    tradingFeePercent = tradingFeePercent,
                    slippagePercent = slippagePercent,
                )
            TradeSignal.WOULD_SELL ->
                sellBtcAllocation(
                    portfolio = portfolio,
                    latestPrice = latestPrice,
                    tradeAllocationPercent = effectiveTradeAllocationPercent,
                    tradingFeePercent = tradingFeePercent,
                    slippagePercent = slippagePercent,
                )
            TradeSignal.HOLD,
            TradeSignal.PAUSE_GRID,
            -> PaperTradeResult(portfolio = portfolio.withUpdatedPrice(latestPrice))
        }
    }

    private fun buyWithEurAllocation(
        portfolio: PaperPortfolio,
        latestPrice: Double,
        tradeAllocationPercent: Double,
        tradingFeePercent: Double,
        slippagePercent: Double,
    ): PaperTradeResult {
        val tradeAmountEur = portfolio.eurBalance * allocationFraction(tradeAllocationPercent)
        val effectiveBuyPrice = latestPrice * (1 + percentFraction(slippagePercent))
        val fee = tradeAmountEur * percentFraction(tradingFeePercent)
        val netTradeAmount = tradeAmountEur - fee
        val btcBought = netTradeAmount / effectiveBuyPrice
        val slippageCost = btcBought * (effectiveBuyPrice - latestPrice)

        return PaperTradeResult(
            portfolio =
                buildPortfolio(
                    eurBalance = portfolio.eurBalance - tradeAmountEur,
                    btcBalance = portfolio.btcBalance + btcBought,
                    initialEurBalance = portfolio.initialEurBalance,
                    latestPrice = latestPrice,
                ),
            estimatedFeeEur = fee,
            estimatedSlippageCostEur = slippageCost,
        )
    }

    private fun sellBtcAllocation(
        portfolio: PaperPortfolio,
        latestPrice: Double,
        tradeAllocationPercent: Double,
        tradingFeePercent: Double,
        slippagePercent: Double,
    ): PaperTradeResult {
        val btcToSell = portfolio.btcBalance * allocationFraction(tradeAllocationPercent)
        val effectiveSellPrice = latestPrice * (1 - percentFraction(slippagePercent))
        val grossEurReceived = btcToSell * effectiveSellPrice
        val fee = grossEurReceived * percentFraction(tradingFeePercent)
        val netEurReceived = grossEurReceived - fee
        val slippageCost = btcToSell * (latestPrice - effectiveSellPrice)

        return PaperTradeResult(
            portfolio =
                buildPortfolio(
                    eurBalance = portfolio.eurBalance + netEurReceived,
                    btcBalance = portfolio.btcBalance - btcToSell,
                    initialEurBalance = portfolio.initialEurBalance,
                    latestPrice = latestPrice,
                ),
            estimatedFeeEur = fee,
            estimatedSlippageCostEur = slippageCost,
        )
    }

    private fun allocationFraction(tradeAllocationPercent: Double): Double = tradeAllocationPercent / 100.0

    private fun percentFraction(percent: Double): Double = percent / 100.0

    private fun PaperPortfolio.withUpdatedPrice(latestPrice: Double): PaperPortfolio =
        buildPortfolio(
            eurBalance = eurBalance,
            btcBalance = btcBalance,
            initialEurBalance = initialEurBalance,
            latestPrice = latestPrice,
        )

    private fun buildPortfolio(
        eurBalance: Double,
        btcBalance: Double,
        initialEurBalance: Double,
        latestPrice: Double,
    ): PaperPortfolio {
        val portfolioValue = eurBalance + (btcBalance * latestPrice)

        return PaperPortfolio(
            eurBalance = eurBalance,
            btcBalance = btcBalance,
            initialEurBalance = initialEurBalance,
            lastPrice = latestPrice,
            portfolioValue = portfolioValue,
            pnl = portfolioValue - initialEurBalance,
        )
    }
}
