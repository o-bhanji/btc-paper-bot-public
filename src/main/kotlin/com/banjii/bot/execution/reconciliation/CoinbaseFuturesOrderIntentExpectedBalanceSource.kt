package com.banjii.bot.execution.reconciliation

import com.banjii.bot.config.CoinbaseIntxFuturesInstrument
import com.banjii.bot.config.SymbolConfig
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import com.banjii.bot.persistence.OrderIntentRepository
import java.time.Instant

class CoinbaseFuturesOrderIntentExpectedBalanceSource(
    private val symbol: String,
    private val initialEurBalance: Double?,
    private val initialBtcBalance: Double?,
    private val baselineCapturedAt: Instant?,
    private val orderIntentRepository: OrderIntentRepository,
    private val symbolConfig: SymbolConfig? = null,
) : ExpectedBalanceSource {
    fun resolveFuturesBalances(): Pair<FuturesReconciliationBalances?, String?> {
        val resolution = resolve()
        val balances = resolution.balances
        val baseAsset =
            symbolConfig?.baseAsset
                ?: CoinbaseIntxFuturesInstrument.resolveProductId(symbol)?.baseAsset?.code
                ?: BASE_ASSET_BTC
        val futuresBalances =
            balances?.let {
                FuturesReconciliationBalances(
                    quoteBalance = it.eur,
                    quoteCurrency = QUOTE_CURRENCY_USD,
                    baseExposure = it.btc,
                    baseAsset = baseAsset,
                    source = it.source,
                )
            }
        return futuresBalances to resolution.reason
    }

    override fun resolve(): ExpectedBalanceResolution {
        val resolvedSymbol = symbolConfig?.symbol ?: symbol
        val initialEur =
            initialEurBalance ?: return ExpectedBalanceResolution(
                balances = null,
                reason =
                    "Expected Coinbase INTX futures baseline is not initialized. " +
                        "Set COINBASE_FUTURES_EXPECTED_EUR_BALANCE and COINBASE_FUTURES_EXPECTED_BTC_BALANCE.",
            )
        val initialBtc =
            initialBtcBalance ?: return ExpectedBalanceResolution(
                balances = null,
                reason =
                    "Expected Coinbase INTX futures baseline is not initialized. " +
                        "Set COINBASE_FUTURES_EXPECTED_EUR_BALANCE and COINBASE_FUTURES_EXPECTED_BTC_BALANCE.",
            )
        val filledIntents =
            orderIntentRepository.findAll(resolvedSymbol)
                .asSequence()
                .filter { it.executionMode == ExecutionMode.FUTURES_LIVE }
                .filter { it.status == OrderIntentStatus.FILLED || it.status == OrderIntentStatus.PARTIALLY_FILLED }
                .filter { intent ->
                    baselineCapturedAt?.let { parseTimestamp(intent.updatedAt) > it } ?: true
                }
                .sortedBy { parseTimestamp(it.updatedAt) }
                .toList()

        var expectedEur = initialEur
        var expectedBtc = initialBtc
        filledIntents.forEach { intent ->
            when (intent.side) {
                OrderSide.BUY -> {
                    expectedEur -= intent.estimatedNotionalEur
                    expectedBtc += intent.estimatedQuantityBtc
                }
                OrderSide.SELL -> {
                    expectedEur += intent.estimatedNotionalEur
                    expectedBtc -= intent.estimatedQuantityBtc
                }
            }
        }

        return ExpectedBalanceResolution(
            balances =
                ExpectedBalances(
                    eur = expectedEur,
                    btc = expectedBtc,
                    source = "coinbase-intx-futures-order-intent-replay:$resolvedSymbol",
                ),
            reason =
                if (filledIntents.isEmpty()) {
                    "No filled FUTURES_LIVE intents yet. Expected balances equal configured baseline."
                } else {
                    null
                },
        )
    }

    private fun parseTimestamp(timestamp: String): Instant = runCatching { Instant.parse(timestamp) }.getOrDefault(Instant.EPOCH)

    private companion object {
        const val QUOTE_CURRENCY_USD = "USD"
        const val BASE_ASSET_BTC = "BTC"
    }
}
