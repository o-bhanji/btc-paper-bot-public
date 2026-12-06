package com.banjii.bot.execution.futures

import com.banjii.bot.config.CoinbaseConfig
import com.banjii.bot.config.CoinbaseIntxFuturesInstrument
import com.banjii.bot.config.ExecutionConfig
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.market.SignalCandleProviderFactory
import com.banjii.bot.persistence.PositionGuardianState

class PositionGuardianMarketPriceProvider(
    private val executionConfig: ExecutionConfig,
    private val coinbaseConfig: CoinbaseConfig,
    private val interval: String,
    private val candleLimit: Int,
    private val candleProviderFactory: SignalCandleProviderFactory = SignalCandleProviderFactory(),
) {
    fun latestPrice(state: PositionGuardianState): Double? {
        val instrument =
            CoinbaseIntxFuturesInstrument.entries
                .firstOrNull { it.internalSymbol.equals(state.symbol, ignoreCase = true) }
        if (instrument == null) {
            BotLogger.info(
                "POSITION_GUARDIAN market price unavailable: unsupported symbol=${state.symbol}",
            )
            return null
        }

        return runCatching {
            val provider =
                candleProviderFactory.create(
                    executionConfig = executionConfig,
                    coinbaseConfig = coinbaseConfig,
                    futuresProductId = instrument.productId,
                )
            provider
                .fetchCandles(
                    symbol = instrument.internalSymbol,
                    interval = interval,
                    limit = candleLimit.coerceAtLeast(1),
                )
                .lastOrNull()
                ?.close
                ?.toDouble()
                ?.takeIf { it.isFinite() && it > 0.0 }
        }
            .onFailure { exception ->
                BotLogger.info(
                    "POSITION_GUARDIAN market price fetch failed: symbol=${state.symbol}, " +
                        "productId=${instrument.productId}, reason=${exception.message ?: exception::class.simpleName}",
                )
            }
            .getOrNull()
    }
}
