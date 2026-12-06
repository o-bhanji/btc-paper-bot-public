package com.banjii.bot.portfolio

import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.TradeSignal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class FuturesLiveTradeSimulatorTest {
    private val simulator = FuturesLiveTradeSimulator()

    @Test
    fun `uses leveraged allocation and reports telemetry fields`() {
        val portfolio = basePortfolio(lastPrice = 100.0, btcBalance = 0.0, eurBalance = 1000.0)

        val result =
            simulator.applySignal(
                portfolio = portfolio,
                signal = TradeSignal.WOULD_BUY,
                riskDecision = RiskDecision(approved = true, reason = "ok"),
                latestPrice = 100.0,
                tradeAllocationPercent = 20.0,
                tradingFeePercent = 0.10,
                slippagePercent = 0.05,
                maxLeverage = 1.5,
                requireExchangeStopLoss = true,
                stopLossPercent = 2.5,
                maxNotionalEuro = 300.0,
                maxDailyLossEuro = 25.0,
            )

        assertThat(result.futuresStopTriggered).isFalse()
        assertThat(result.futuresLeveragedAllocationPercent).isEqualTo(30.0)
        assertThat(result.portfolio.btcBalance).isGreaterThan(0.0)
    }

    @Test
    fun `stop trigger overrides hold into sell path`() {
        val portfolio = basePortfolio(lastPrice = 100.0, btcBalance = 1.0, eurBalance = 500.0)

        val result =
            simulator.applySignal(
                portfolio = portfolio,
                signal = TradeSignal.HOLD,
                riskDecision = RiskDecision(approved = true, reason = "ok"),
                latestPrice = 97.0,
                tradeAllocationPercent = 20.0,
                tradingFeePercent = 0.10,
                slippagePercent = 0.05,
                maxLeverage = 1.5,
                requireExchangeStopLoss = true,
                stopLossPercent = 2.5,
                maxNotionalEuro = 300.0,
                maxDailyLossEuro = 25.0,
            )

        assertThat(result.futuresStopTriggered).isTrue()
        assertThat(result.portfolio.btcBalance).isLessThan(1.0)
    }

    @Test
    fun `notional cap limits leveraged allocation`() {
        val portfolio = basePortfolio(lastPrice = 100.0, btcBalance = 0.0, eurBalance = 1000.0)

        val result =
            simulator.applySignal(
                portfolio = portfolio,
                signal = TradeSignal.WOULD_BUY,
                riskDecision = RiskDecision(approved = true, reason = "ok"),
                latestPrice = 100.0,
                tradeAllocationPercent = 40.0,
                tradingFeePercent = 0.10,
                slippagePercent = 0.05,
                maxLeverage = 2.0,
                requireExchangeStopLoss = true,
                stopLossPercent = 2.5,
                maxNotionalEuro = 300.0,
                maxDailyLossEuro = 25.0,
            )

        assertThat(result.futuresNotionalCapHit).isTrue()
        assertThat(result.futuresLeveragedAllocationPercent).isEqualTo(30.0)
    }

    @Test
    fun `daily loss guard softens new buy participation`() {
        val portfolio =
            PaperPortfolio(
                eurBalance = 1000.0,
                btcBalance = 0.0,
                initialEurBalance = 1000.0,
                lastPrice = 100.0,
                portfolioValue = 960.0,
                pnl = -40.0,
            )
        val result =
            simulator.applySignal(
                portfolio = portfolio,
                signal = TradeSignal.WOULD_BUY,
                riskDecision = RiskDecision(approved = true, reason = "ok"),
                latestPrice = 100.0,
                tradeAllocationPercent = 20.0,
                tradingFeePercent = 0.10,
                slippagePercent = 0.05,
                maxLeverage = 1.5,
                requireExchangeStopLoss = true,
                stopLossPercent = 2.5,
                maxNotionalEuro = 300.0,
                maxDailyLossEuro = 25.0,
            )

        assertThat(result.futuresDailyLossBlocked).isTrue()
        assertThat(result.futuresLeveragedAllocationPercent).isEqualTo(5.0)
        assertThat(result.portfolio.eurBalance).isLessThan(1000.0)
        assertThat(result.portfolio.btcBalance).isGreaterThan(0.0)
    }

    private fun basePortfolio(
        lastPrice: Double,
        btcBalance: Double,
        eurBalance: Double,
    ): PaperPortfolio =
        PaperPortfolio(
            eurBalance = eurBalance,
            btcBalance = btcBalance,
            initialEurBalance = 1000.0,
            lastPrice = lastPrice,
            portfolioValue = eurBalance + (btcBalance * lastPrice),
            pnl = 0.0,
        )
}
