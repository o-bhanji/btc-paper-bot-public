package com.banjii.bot.market

import com.banjii.bot.config.CoinbaseConfig
import com.banjii.bot.config.ExecutionConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SignalCandleProviderFactoryTest {
    private val factory = SignalCandleProviderFactory()
    private val coinbaseConfig =
        CoinbaseConfig(
            apiKey = "k",
            apiSecret = "s",
            baseUrl = "https://api.coinbase.com",
        )

    @Test
    fun `defaults to Coinbase spot provider`() {
        val provider =
            factory.create(
                executionConfig = defaultExecutionConfig(),
                coinbaseConfig = coinbaseConfig,
                futuresSignalCandleSource = "COINBASE_SPOT",
            )
        assertThat(provider).isInstanceOf(CoinbaseSpotSignalCandleProvider::class.java)
    }

    @Test
    fun `uses Coinbase perp provider only for FUTURES_LIVE INTX with explicit source`() {
        val provider =
            factory.create(
                executionConfig =
                    defaultExecutionConfig(
                        executionMode = "FUTURES_LIVE",
                        futuresLiveProvider = "COINBASE_PERP_INTX",
                    ),
                coinbaseConfig = coinbaseConfig,
                futuresSignalCandleSource = "COINBASE_INTX_PERP",
            )
        assertThat(provider).isInstanceOf(CoinbaseIntxPerpSignalCandleProvider::class.java)
    }

    @Test
    fun `falls back to Coinbase spot when provider is unknown`() {
        val provider =
            factory.create(
                executionConfig =
                    defaultExecutionConfig(
                        executionMode = "FUTURES_LIVE",
                        futuresLiveProvider = "UNKNOWN_PROVIDER",
                    ),
                coinbaseConfig = coinbaseConfig,
                futuresSignalCandleSource = "COINBASE_INTX_PERP",
            )
        assertThat(provider).isInstanceOf(CoinbaseSpotSignalCandleProvider::class.java)
    }

    private fun defaultExecutionConfig(
        executionMode: String = "PAPER",
        futuresLiveProvider: String = "COINBASE_PERP_INTX",
    ): ExecutionConfig =
        ExecutionConfig(
            executionMode = executionMode,
            futuresLiveProvider = futuresLiveProvider,
            futuresProductId = "BTC-PERP-INTX",
            venueScopedRiskEnabled = false,
            tradingEnabled = false,
            killSwitchEnabled = true,
            futuresLiveEnabled = false,
            futuresLiveExecutionEnabled = false,
            futuresLiveDryRunEnabled = true,
            futuresLiveOrderSubmitEnabled = false,
            futuresAllowShortFromFlat = false,
            futuresLifecycleEnabled = false,
            futuresLifecycleMaxLossPercent = 0.0,
            futuresLifecycleMaxHoldMinutes = 0,
            futuresLifecycleLongInvalidationOnTrendDown = true,
            futuresLifecycleShortInvalidationOnTrendUp = true,
            intxPortfolioUuid = null,
            intxAllocateEnabled = false,
            intxAllocateCurrency = "USD",
            futuresMinSizePolicy = "SKIP",
            futuresMaxLeverage = 1.1,
            futuresMaxNotionalEuro = 200.0,
            futuresMaxDailyLossEuro = 25.0,
            futuresRequireExchangeStopLoss = true,
            futuresStopLossPercent = 1.5,
        )
}
