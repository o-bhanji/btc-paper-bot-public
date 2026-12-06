package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseProductRules
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.OrderSide
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.TradeSignal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CoinbaseIntxOrderIntentBuilderTest {
    @Test
    fun `build creates true partial tp close from open position notional`() {
        val result =
            CoinbaseIntxOrderIntentBuilder.build(
                CoinbaseIntxOrderIntentBuilder.Input(
                    request =
                        request(signal = TradeSignal.WOULD_BUY).copy(
                            executionIntent = FuturesExecutionIntent.PARTIAL_TP,
                            tradeAllocationPercent = 50.0,
                            maxNotionalEuro = 10_000.0,
                        ),
                    lifecycleCloseTargetNotional = null,
                    reduceOnlySizing =
                        CoinbaseIntxReduceOnlyOrderSizing(
                            maxReducibleQty = 0.0002,
                            maxReducibleNotional = 13.0,
                        ),
                    productRules = productRules(baseIncrement = "0.0001", baseMinSize = "0.0001"),
                ),
            )

        val intent = result.intent
        assertThat(result.partialTpSkippedSmallPosition).isFalse()
        assertThat(intent).isNotNull
        assertThat(intent?.sideLabel).isEqualTo("BUY_CLOSE")
        assertThat(intent?.orderSide).isEqualTo(OrderSide.BUY)
        assertThat(intent?.targetNotional).isEqualTo(6.5)
        assertThat(intent?.approximateQuantity).isEqualTo(0.0001)
    }

    @Test
    fun `build skips partial tp when rounded close would leave dust remainder`() {
        val result =
            CoinbaseIntxOrderIntentBuilder.build(
                CoinbaseIntxOrderIntentBuilder.Input(
                    request =
                        request(signal = TradeSignal.WOULD_BUY).copy(
                            executionIntent = FuturesExecutionIntent.PARTIAL_TP,
                            tradeAllocationPercent = 50.0,
                            maxNotionalEuro = 10_000.0,
                        ),
                    lifecycleCloseTargetNotional = null,
                    reduceOnlySizing =
                        CoinbaseIntxReduceOnlyOrderSizing(
                            maxReducibleQty = 0.00015,
                            maxReducibleNotional = 9.75,
                        ),
                    productRules = productRules(baseIncrement = "0.0001", baseMinSize = "0.0001"),
                ),
            )

        assertThat(result.intent).isNull()
        assertThat(result.partialTpSkippedSmallPosition).isTrue()
    }

    private fun request(signal: TradeSignal): FuturesLiveExecutionService.Request =
        FuturesLiveExecutionService.Request(
            symbol = "BTC-PERP-INTX",
            dryRunEnabled = true,
            portfolio =
                PaperPortfolio(
                    eurBalance = 1000.0,
                    btcBalance = 0.0,
                    initialEurBalance = 1000.0,
                    lastPrice = 65000.0,
                    portfolioValue = 1000.0,
                    pnl = 0.0,
                ),
            signal = signal,
            riskDecision = RiskDecision(approved = true, reason = "ok"),
            latestPrice = 65000.0,
            tradeAllocationPercent = 20.0,
            tradingFeePercent = 0.1,
            slippagePercent = 0.05,
            maxLeverage = 2.0,
            requireExchangeStopLoss = true,
            stopLossPercent = 1.5,
            maxNotionalEuro = 200.0,
            maxDailyLossEuro = 25.0,
        )

    private fun productRules(
        baseIncrement: String,
        baseMinSize: String,
    ): CoinbaseProductRules =
        CoinbaseProductRules(
            productId = "BTC-PERP-INTX",
            baseCurrencyId = "BTC",
            quoteCurrencyId = "USDC",
            baseIncrement = baseIncrement,
            quoteIncrement = "0.1",
            quoteMinSize = null,
            quoteMaxSize = null,
            baseMinSize = baseMinSize,
            baseMaxSize = null,
            status = "online",
        )
}
