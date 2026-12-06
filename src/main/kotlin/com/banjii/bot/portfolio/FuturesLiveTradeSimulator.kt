package com.banjii.bot.portfolio

import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.TradeSignal
import kotlin.math.min

class FuturesLiveTradeSimulator(
    private val paperPortfolioService: PaperPortfolioService = PaperPortfolioService(),
) {
    fun applySignal(
        portfolio: PaperPortfolio,
        signal: TradeSignal,
        riskDecision: RiskDecision,
        latestPrice: Double,
        tradeAllocationPercent: Double,
        tradingFeePercent: Double,
        slippagePercent: Double,
        maxLeverage: Double,
        requireExchangeStopLoss: Boolean,
        stopLossPercent: Double,
        maxNotionalEuro: Double,
        maxDailyLossEuro: Double,
    ): PaperTradeResult {
        val dailyLossDefensive = portfolio.pnl <= -maxDailyLossEuro
        val leverage =
            if (dailyLossDefensive) {
                1.0
            } else {
                maxLeverage.coerceAtLeast(1.0)
            }
        val baseAllocationPercent =
            if (dailyLossDefensive && signal == TradeSignal.WOULD_BUY) {
                tradeAllocationPercent * 0.25
            } else {
                tradeAllocationPercent
            }
        val leveragedAllocationPercentRaw = min(100.0, baseAllocationPercent * leverage)
        val requestedNotional = portfolio.eurBalance * (leveragedAllocationPercentRaw / 100.0)
        val cappedNotional = min(maxNotionalEuro, requestedNotional)
        val notionalCapHit = cappedNotional + 0.0000001 < requestedNotional
        val leveragedAllocationPercent =
            if (portfolio.eurBalance > 0.0) {
                min(100.0, (cappedNotional / portfolio.eurBalance) * 100.0)
            } else {
                0.0
            }
        val stopTriggered =
            FuturesLiveStopLossPolicy.stopTriggered(
                portfolio = portfolio,
                latestPrice = latestPrice,
                stopLossPercent = stopLossPercent,
                requireExchangeStopLoss = requireExchangeStopLoss,
            )
        val effectiveSignal =
            if (stopTriggered) {
                FuturesLiveStopLossPolicy.stopSignal()
            } else {
                signal
            }
        val baseResult =
            paperPortfolioService.applySignal(
                portfolio = portfolio,
                signal = effectiveSignal,
                riskDecision = riskDecision,
                latestPrice = latestPrice,
                tradeAllocationPercent = leveragedAllocationPercent,
                tradingFeePercent = tradingFeePercent,
                slippagePercent = slippagePercent,
            )
        return baseResult.copy(
            futuresStopTriggered = stopTriggered,
            futuresLeveragedAllocationPercent = leveragedAllocationPercent,
            futuresNotionalCapHit = notionalCapHit,
            futuresDailyLossBlocked = dailyLossDefensive && signal == TradeSignal.WOULD_BUY,
        )
    }
}
