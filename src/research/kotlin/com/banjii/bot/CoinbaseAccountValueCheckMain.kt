package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient

/**
 * Read-only account value check using the exchange as the source of truth.
 * Usage: ./gradlew runCoinbaseAccountValueCheck
 */
fun main() {
    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireEnvValue("COINBASE_API_KEY"),
            rawSecret = requireEnvValue("COINBASE_API_SECRET"),
        )

    val portfolioUuid =
        runCatching { client.fetchKeyPermissions().portfolioUuid }.getOrNull()
            ?.takeIf { it.isNotBlank() }
    if (portfolioUuid == null) {
        println("No portfolioUuid on this API key; cannot read the INTX account.")
        return
    }

    println("=== ACCOUNT VALUE, FROM THE VENUE ===")
    runCatching { client.fetchIntxPortfolioRaw(portfolioUuid) }
        .onSuccess { printMonetaryFields("intx.portfolio", it) }
        .onFailure { println("intx.portfolio FAILED — ${it.message?.take(FAILURE_LIMIT)}") }

    runCatching { client.fetchIntxBalancesRaw(portfolioUuid) }
        .onSuccess { printMonetaryFields("intx.balances", it) }
        .onFailure { println("intx.balances FAILED — ${it.message?.take(FAILURE_LIMIT)}") }

    runCatching { client.fetchIntxPositionsRaw(portfolioUuid) }
        .onSuccess { body ->
            println()
            println("--- open positions ---")
            val symbols = Regex("\"symbol\"\\s*:\\s*\"([^\"]+)\"").findAll(body).map { it.groupValues[1] }.toList()
            println(if (symbols.isEmpty()) "  none" else "  ${symbols.joinToString()}")
        }
        .onFailure { println("intx.positions FAILED — ${it.message?.take(FAILURE_LIMIT)}") }

    println()
    println("Compare against the starting balance to get true P&L. Trading began 2026-05-27.")
    println("Deposits or withdrawals since then would invalidate a simple difference — check those")
    println("before treating any gap as profit or loss.")
}

/**
 * Prints only balance and equity fields. These responses carry portfolio identifiers that have no
 * business being echoed into a terminal or a transcript.
 */
private fun printMonetaryFields(
    label: String,
    body: String,
) {
    println()
    println("--- $label ---")
    val pattern =
        Regex(
            "\"([a-z_]*(?:balance|equity|value|margin|pnl|collateral|funds)[a-z_]*)\"\\s*:\\s*" +
                "\\{?\\s*\"?(?:value\"\\s*:\\s*\")?([0-9.\\-]+)",
            RegexOption.IGNORE_CASE,
        )
    val matches = pattern.findAll(body).map { it.groupValues[1] to it.groupValues[2] }.distinct().toList()
    if (matches.isEmpty()) {
        println("  no monetary fields matched; raw length=${body.length}")
        return
    }
    matches.forEach { (key, value) -> println("  %-38s %s".format(key, value)) }
}

private fun requireEnvValue(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: error("Missing required environment variable: $name")

private const val FAILURE_LIMIT = 200
