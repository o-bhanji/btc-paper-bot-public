package com.banjii.bot.portfolio

import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.TradeSignal
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.jupiter.api.Test

class PaperPortfolioServiceTest {
    private val service = PaperPortfolioService()

    @Test
    fun `buy applies fee and slippage to paper portfolio`() {
        val portfolio =
            service.createInitialPortfolio(
                initialEurBalance = 1000.0,
                latestPrice = 100.0,
            )

        val result =
            service.applySignal(
                portfolio = portfolio,
                signal = TradeSignal.WOULD_BUY,
                riskDecision = approvedRiskDecision(),
                latestPrice = 100.0,
                tradeAllocationPercent = 20.0,
                tradingFeePercent = 0.10,
                slippagePercent = 0.05,
            )

        assertThat(result.portfolio.eurBalance).isEqualTo(800.0)
        assertThat(result.portfolio.btcBalance).isCloseTo(1.9970014992503747, offset(0.0000000001))
        assertThat(result.portfolio.portfolioValue).isCloseTo(999.7001499250374, offset(0.0000000001))
        assertThat(result.estimatedFeeEur).isCloseTo(0.20, offset(0.0000000001))
        assertThat(result.estimatedSlippageCostEur).isCloseTo(0.09985007496252005, offset(0.0000000001))
        assertThat(result.totalEstimatedCostEur).isCloseTo(0.2998500749625201, offset(0.0000000001))
    }

    @Test
    fun `buy can use smaller trend up allocation override`() {
        val portfolio =
            service.createInitialPortfolio(
                initialEurBalance = 1000.0,
                latestPrice = 100.0,
            )

        val result =
            service.applySignal(
                portfolio = portfolio,
                signal = TradeSignal.WOULD_BUY,
                riskDecision = approvedRiskDecision(),
                latestPrice = 100.0,
                tradeAllocationPercent = 10.0,
                tradingFeePercent = 0.10,
                slippagePercent = 0.05,
            )

        assertThat(result.portfolio.eurBalance).isEqualTo(900.0)
        assertThat(result.portfolio.btcBalance).isCloseTo(0.9985007496251874, offset(0.0000000001))
        assertThat(result.portfolio.portfolioValue).isCloseTo(999.8500749625187, offset(0.0000000001))
        assertThat(result.estimatedFeeEur).isCloseTo(0.10, offset(0.0000000001))
        assertThat(result.estimatedSlippageCostEur).isCloseTo(0.04992503748126002, offset(0.0000000001))
    }

    @Test
    fun `sell applies fee and slippage to paper portfolio`() {
        val portfolio =
            PaperPortfolio(
                eurBalance = 500.0,
                btcBalance = 2.0,
                initialEurBalance = 700.0,
                lastPrice = 100.0,
                portfolioValue = 700.0,
                pnl = 0.0,
            )

        val result =
            service.applySignal(
                portfolio = portfolio,
                signal = TradeSignal.WOULD_SELL,
                riskDecision = approvedRiskDecision(),
                latestPrice = 100.0,
                tradeAllocationPercent = 25.0,
                tradingFeePercent = 0.10,
                slippagePercent = 0.05,
            )

        assertThat(result.portfolio.eurBalance).isCloseTo(549.925025, offset(0.0000000001))
        assertThat(result.portfolio.btcBalance).isEqualTo(1.5)
        assertThat(result.portfolio.portfolioValue).isCloseTo(699.925025, offset(0.0000000001))
        assertThat(result.estimatedFeeEur).isCloseTo(0.049975, offset(0.0000000001))
        assertThat(result.estimatedSlippageCostEur).isCloseTo(0.025, offset(0.0000000001))
        assertThat(result.totalEstimatedCostEur).isCloseTo(0.074975, offset(0.0000000001))
    }

    @Test
    fun `sell uses risk allocation override when present`() {
        val portfolio =
            PaperPortfolio(
                eurBalance = 500.0,
                btcBalance = 2.0,
                initialEurBalance = 700.0,
                lastPrice = 100.0,
                portfolioValue = 700.0,
                pnl = 0.0,
            )

        val result =
            service.applySignal(
                portfolio = portfolio,
                signal = TradeSignal.WOULD_SELL,
                riskDecision =
                    RiskDecision(
                        approved = true,
                        reason = "Range sell reduced by trend-up exposure retention",
                        tradeAllocationPercentOverride = 5.0,
                    ),
                latestPrice = 100.0,
                tradeAllocationPercent = 25.0,
                tradingFeePercent = 0.10,
                slippagePercent = 0.05,
            )

        assertThat(result.portfolio.eurBalance).isCloseTo(509.985005, offset(0.0000000001))
        assertThat(result.portfolio.btcBalance).isCloseTo(1.9, offset(0.0000000001))
        assertThat(result.portfolio.portfolioValue).isCloseTo(699.985005, offset(0.0000000001))
        assertThat(result.estimatedFeeEur).isCloseTo(0.009995, offset(0.0000000001))
        assertThat(result.estimatedSlippageCostEur).isCloseTo(0.005, offset(0.0000000001))
        assertThat(result.totalEstimatedCostEur).isCloseTo(0.014995, offset(0.0000000001))
    }

    private fun approvedRiskDecision(): RiskDecision = RiskDecision(approved = true, reason = "Signal approved by risk engine")
}
