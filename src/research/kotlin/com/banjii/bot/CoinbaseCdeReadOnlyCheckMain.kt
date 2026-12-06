package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseCdeReadOnlyClient

fun main() {
    val apiKey = requireEnv("COINBASE_CDE_API_KEY")
    val apiSecret = requireEnv("COINBASE_CDE_API_SECRET")
    val passphrase = requireEnv("COINBASE_CDE_API_PASSPHRASE")
    val baseUrl = System.getenv("COINBASE_CDE_BASE_URL")?.ifBlank { null } ?: "https://api.exchange.fairx.net"

    val client =
        CoinbaseCdeReadOnlyClient(
            apiKey = apiKey,
            apiSecret = apiSecret,
            passphrase = passphrase,
            baseUrl = baseUrl,
        )

    println("Coinbase CDE Read-Only Check")
    println("baseUrl=$baseUrl")
    println("endpoint=/rest/block-trade")

    val body = client.getBlockTradesRaw()
    println("responseLength=${body.length}")
    println("preview=${body.take(300)}")
}

private fun requireEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: error("Missing required environment variable: $name")
