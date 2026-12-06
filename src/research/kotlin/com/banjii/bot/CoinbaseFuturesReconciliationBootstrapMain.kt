package com.banjii.bot

import com.banjii.bot.config.ConfigLoader
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.execution.futures.CoinbaseIntxPerpFuturesLiveExecutionService
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.toExecutionModeOrDefault
import com.banjii.bot.persistence.ReconciliationBaseline
import com.banjii.bot.persistence.RepositoryFactory
import java.time.Instant

fun main() {
    val config = ConfigLoader().load()
    val executionMode = parseExecutionMode(config.executionMode)
    require(executionMode == ExecutionMode.FUTURES_LIVE) {
        "Refusing Coinbase futures baseline bootstrap because executionMode is $executionMode. " +
            "Set EXECUTION_MODE=FUTURES_LIVE."
    }
    val provider = config.futuresLiveProvider.uppercase()
    require(provider == "COINBASE_PERP_INTX") {
        "Refusing Coinbase futures baseline bootstrap because FUTURES_LIVE_PROVIDER is '${config.futuresLiveProvider}'. " +
            "Set FUTURES_LIVE_PROVIDER to COINBASE_PERP_INTX."
    }

    val coinbaseConfig = config.coinbaseConfig()
    require(coinbaseConfig.apiKey.isNotBlank()) { "Coinbase API key is not set." }
    require(coinbaseConfig.apiSecret.isNotBlank()) { "Coinbase API secret is not set." }

    val readOnlyClient =
        CoinbaseReadOnlyClient(
            apiKey = coinbaseConfig.apiKey,
            rawSecret = coinbaseConfig.apiSecret,
            baseUrl = coinbaseConfig.baseUrl,
        )
    val service =
        CoinbaseIntxPerpFuturesLiveExecutionService(
            readOnlyClient = readOnlyClient,
            intxProductId = config.futuresProductId,
            orderSubmitEnabled = false,
            intxPortfolioUuid = config.intxPortfolioUuid,
        )
    val snapshot = service.fetchAccountSnapshot()
    val symbol = config.futuresProductId
    val positionBtc = snapshot.positions.filter { it.symbol == symbol }.sumOf { it.positionAmt }
    val capturedAt = Instant.now()

    val repositories = RepositoryFactory().create(config)
    repositories.reconciliationBaselineRepository.save(
        ReconciliationBaseline(
            executionMode = ExecutionMode.FUTURES_LIVE,
            symbol = symbol,
            eurBalance = snapshot.totalWalletBalance,
            btcBalance = positionBtc,
            capturedAt = capturedAt,
        ),
    )

    println("Coinbase Futures Reconciliation Baseline Captured")
    println("Mode: FUTURES_LIVE")
    println("Provider: ${config.futuresLiveProvider}")
    println("Symbol: $symbol")
    println("Saved quote baseline (USD, from total wallet balance): ${snapshot.totalWalletBalance}")
    println("Saved base exposure baseline (BTC, from net positionAmt for symbol): $positionBtc")
    println("CapturedAt: $capturedAt")
}

private fun parseExecutionMode(executionMode: String): ExecutionMode = executionMode.toExecutionModeOrDefault()
