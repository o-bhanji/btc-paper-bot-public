package com.banjii.bot.execution.reconciliation

interface ExpectedBalanceSource {
    fun resolve(): ExpectedBalanceResolution
}

data class ExpectedBalanceResolution(
    val balances: ExpectedBalances?,
    val reason: String? = null,
)

data class ExpectedBalances(
    val eur: Double,
    val btc: Double,
    val source: String,
)

data class FuturesReconciliationBalances(
    val quoteBalance: Double,
    val quoteCurrency: String,
    val baseExposure: Double,
    val baseAsset: String,
    val source: String,
)
