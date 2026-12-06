package com.banjii.bot.portfolio

import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.TradeSignal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class FuturesLiveStopLossPolicyTest {
    @Test
    fun `triggers when drawdown from last price exceeds threshold while holding btc`() {
        val portfolio = portfolio(lastPrice = 100.0, btcBalance = 1.0)

        val triggered =
            FuturesLiveStopLossPolicy.stopTriggered(
                portfolio = portfolio,
                latestPrice = 97.0,
                stopLossPercent = 2.5,
                requireExchangeStopLoss = true,
            )

        assertThat(triggered).isTrue()
        assertThat(FuturesLiveStopLossPolicy.stopSignal()).isEqualTo(TradeSignal.WOULD_SELL)
    }

    @Test
    fun `does not trigger when requirement disabled or no btc exposure`() {
        val noBtc = portfolio(lastPrice = 100.0, btcBalance = 0.0)
        val withBtc = portfolio(lastPrice = 100.0, btcBalance = 1.0)

        val disabled =
            FuturesLiveStopLossPolicy.stopTriggered(
                portfolio = withBtc,
                latestPrice = 95.0,
                stopLossPercent = 2.5,
                requireExchangeStopLoss = false,
            )
        val noExposure =
            FuturesLiveStopLossPolicy.stopTriggered(
                portfolio = noBtc,
                latestPrice = 95.0,
                stopLossPercent = 2.5,
                requireExchangeStopLoss = true,
            )

        assertThat(disabled).isFalse()
        assertThat(noExposure).isFalse()
    }

    private fun portfolio(
        lastPrice: Double,
        btcBalance: Double,
    ): PaperPortfolio =
        PaperPortfolio(
            eurBalance = 500.0,
            btcBalance = btcBalance,
            initialEurBalance = 1000.0,
            lastPrice = lastPrice,
            portfolioValue = 500.0 + (btcBalance * lastPrice),
            pnl = 0.0,
        )
}
