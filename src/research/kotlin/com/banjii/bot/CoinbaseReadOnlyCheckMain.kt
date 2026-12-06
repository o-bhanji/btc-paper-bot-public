package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient

private const val DEFAULT_COINBASE_ISSUER = "coinbase-cloud"
private const val DEFAULT_COINBASE_PRODUCT_ID = "BTC-EUR"
private const val CHECK_CANDLE_LIMIT = 5
private const val ACCOUNT_PREVIEW_LIMIT = 3

fun main() {
    val apiKey = requireEnv("COINBASE_API_KEY")
    val rawSecret = requireEnv("COINBASE_API_SECRET")
    val baseUrl = System.getenv("COINBASE_BASE_URL")
    val issuer = System.getenv("COINBASE_JWT_ISSUER")?.ifBlank { null } ?: DEFAULT_COINBASE_ISSUER
    val productId = System.getenv("COINBASE_PRODUCT_ID")?.ifBlank { null } ?: DEFAULT_COINBASE_PRODUCT_ID

    val client =
        CoinbaseReadOnlyClient(
            apiKey = apiKey,
            rawSecret = rawSecret,
            issuer = issuer,
            baseUrl = baseUrl ?: "https://api.coinbase.com",
        )

    val permissions = client.fetchKeyPermissions()
    val accounts = client.listAccounts()
    val product = client.fetchProductRules(productId)
    val candles =
        client.fetchCandles(
            productId = productId,
            granularity = "ONE_HOUR",
            limit = CHECK_CANDLE_LIMIT,
        )

    println("Coinbase Read-Only Check")
    println("canView=${permissions.canView}, canTrade=${permissions.canTrade}, canTransfer=${permissions.canTransfer}")
    println("portfolioUuid=${permissions.portfolioUuid}, portfolioType=${permissions.portfolioType}")
    println(
        "product=${product.productId}, status=${product.status}, " +
            "baseIncrement=${product.baseIncrement}, quoteIncrement=${product.quoteIncrement}",
    )
    println("candleCount=${candles.size}, lastClose=${candles.lastOrNull()?.close}")
    println("accountCount=${accounts.size}")
    accounts.take(ACCOUNT_PREVIEW_LIMIT).forEach { account ->
        println(
            "- ${account.currency}: ${account.availableValue} ${account.availableCurrency} " +
                "(name='${account.name}', platform=${account.platform})",
        )
    }
}

private fun requireEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: error("Missing required environment variable: $name")
