package com.banjii.bot.market

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class CoinbaseIntxPerpSignalCandleProviderTest {
    @Test
    fun `throws for unsupported interval`() {
        val provider =
            CoinbaseIntxPerpSignalCandleProvider(
                readOnlyClientProvider = { CoinbaseReadOnlyClient("k", "s") },
                productId = "BTC-PERP-INTX",
            )
        assertThatThrownBy { provider.fetchCandles(symbol = "BTCEUR", interval = "4h", limit = 100) }
            .hasMessageContaining("Unsupported interval for Coinbase futures candles")
    }
}
