package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient

private const val DEFAULT_COINBASE_ISSUER = "coinbase-cloud"

fun main() {
    val apiKey = requireEnv("COINBASE_API_KEY")
    val rawSecret = requireEnv("COINBASE_API_SECRET")
    val baseUrl = System.getenv("COINBASE_BASE_URL")
    val issuer = System.getenv("COINBASE_JWT_ISSUER")?.ifBlank { null } ?: DEFAULT_COINBASE_ISSUER

    val client =
        CoinbaseReadOnlyClient(
            apiKey = apiKey,
            rawSecret = rawSecret,
            issuer = issuer,
            baseUrl = baseUrl ?: "https://api.coinbase.com",
        )

    val permissions = client.fetchKeyPermissions()
    val products = client.listProductSummaries()
    val derivativeProducts =
        products.filter { product ->
            val productType = product.productType?.uppercase().orEmpty()
            productType != "SPOT"
        }
    val derivativeLikeByName =
        products.filter { product ->
            val normalized = product.productId.uppercase()
            normalized.contains("PERP") || normalized.contains("FUT") || normalized.contains("FUTURE")
        }

    println("Coinbase Derivatives Eligibility Check")
    println("canView=${permissions.canView}, canTrade=${permissions.canTrade}, canTransfer=${permissions.canTransfer}")
    println("portfolioUuid=${permissions.portfolioUuid}, portfolioType=${permissions.portfolioType}")
    println("productCount=${products.size}")
    println("derivativeByTypeCount=${derivativeProducts.size}")
    println("derivativeLikeByNameCount=${derivativeLikeByName.size}")
    derivativeProducts.take(10).forEach { product ->
        println(
            "- ${product.productId} type=${product.productType ?: "unknown"}",
        )
    }
    println(
        if (derivativeProducts.isEmpty() && derivativeLikeByName.isEmpty()) {
            "No derivatives/futures-like products detected in this product catalog context."
        } else {
            "Derivatives/futures-like products detected."
        },
    )

    println()
    println("Advanced Trade Derivatives Endpoint Probes")
    val intxPortfolioUuid = permissions.portfolioUuid?.takeIf { it.isNotBlank() }
    if (intxPortfolioUuid == null) {
        println("- intx.portfolio: SKIP (missing portfolioUuid from key permissions)")
        println("- intx.positions: SKIP (missing portfolioUuid from key permissions)")
    } else {
        probe("intx.portfolio") { client.fetchIntxPortfolioRaw(intxPortfolioUuid) }
        probe("intx.positions") { client.fetchIntxPositionsRaw(intxPortfolioUuid) }
    }
}

private fun requireEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: error("Missing required environment variable: $name")

private fun probe(
    label: String,
    call: () -> String,
) {
    runCatching { call() }
        .onSuccess { body ->
            println("- $label: OK (responseLength=${body.length})")
        }.onFailure { error ->
            println("- $label: FAIL (${error.message})")
        }
}
