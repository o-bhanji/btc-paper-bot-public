package com.banjii.bot.market

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.model.Candle

class CoinbaseSpotSignalCandleProvider(
    private val readOnlyClientProvider: () -> CoinbaseReadOnlyClient,
) : SignalCandleProvider {
    override fun fetchCandles(
        symbol: String,
        interval: String,
        limit: Int,
    ): List<Candle> {
        val granularity = toCoinbaseGranularity(interval)
        return readOnlyClientProvider().fetchCandles(
            productId = toCoinbaseProductId(symbol),
            granularity = granularity,
            limit = limit.coerceIn(MIN_LIMIT, MAX_LIMIT),
        )
    }

    private fun toCoinbaseGranularity(interval: String): String =
        when (interval.lowercase()) {
            "1m" -> "ONE_MINUTE"
            "5m" -> "FIVE_MINUTE"
            "15m" -> "FIFTEEN_MINUTE"
            "30m" -> "THIRTY_MINUTE"
            "1h" -> "ONE_HOUR"
            "2h" -> "TWO_HOUR"
            "6h" -> "SIX_HOUR"
            "1d" -> "ONE_DAY"
            else -> error("Unsupported interval for Coinbase spot candles: $interval")
        }

    private fun toCoinbaseProductId(symbol: String): String {
        val normalized = symbol.uppercase().replace(Regex("[^A-Z0-9]"), "")
        return when {
            normalized.length >= 6 -> "${normalized.substring(0, 3)}-${normalized.substring(3)}"
            else -> error("Unsupported symbol format for Coinbase spot candles: $symbol")
        }
    }

    private companion object {
        const val MIN_LIMIT = 1
        const val MAX_LIMIT = 300
    }
}
