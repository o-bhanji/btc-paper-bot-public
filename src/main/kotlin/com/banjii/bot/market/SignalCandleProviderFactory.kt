package com.banjii.bot.market

import com.banjii.bot.config.CoinbaseConfig
import com.banjii.bot.config.ExecutionConfig
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient

class SignalCandleProviderFactory {
    fun create(
        executionConfig: ExecutionConfig,
        coinbaseConfig: CoinbaseConfig,
        futuresSignalCandleSource: String = System.getenv("FUTURES_SIGNAL_CANDLE_SOURCE") ?: "COINBASE_INTX_PERP",
        futuresProductId: String = "BTC-PERP-INTX",
    ): SignalCandleProvider {
        val source = futuresSignalCandleSource.uppercase()
        val useCoinbasePerp =
            executionConfig.executionMode.equals("FUTURES_LIVE", ignoreCase = true) &&
                executionConfig.futuresLiveProvider.equals("COINBASE_PERP_INTX", ignoreCase = true) &&
                source == "COINBASE_INTX_PERP"
        val readOnlyClientProvider = {
            CoinbaseReadOnlyClient(
                apiKey = coinbaseConfig.apiKey,
                rawSecret = coinbaseConfig.apiSecret,
                baseUrl = coinbaseConfig.baseUrl,
            )
        }

        return if (useCoinbasePerp) {
            CoinbaseIntxPerpSignalCandleProvider(
                readOnlyClientProvider = readOnlyClientProvider,
                productId = futuresProductId,
            )
        } else {
            CoinbaseSpotSignalCandleProvider(readOnlyClientProvider = readOnlyClientProvider)
        }
    }
}
