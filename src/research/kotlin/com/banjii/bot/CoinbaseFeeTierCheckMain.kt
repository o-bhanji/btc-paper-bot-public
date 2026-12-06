package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient

private const val DEFAULT_COINBASE_ISSUER = "coinbase-cloud"

/** Account-specific historical notes omitted from the public source. */
fun main() {
    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireEnv("COINBASE_API_KEY"),
            rawSecret = requireEnv("COINBASE_API_SECRET"),
            issuer = System.getenv("COINBASE_JWT_ISSUER")?.ifBlank { null } ?: DEFAULT_COINBASE_ISSUER,
            baseUrl = System.getenv("COINBASE_BASE_URL") ?: "https://api.coinbase.com",
        )

    println("=== COINBASE FEE TIER ===")
    runCatching { client.fetchTransactionSummaryRaw() }
        .onSuccess { body -> printStructured(body) }
        .onFailure { println("transaction_summary: FAILED — ${it.message?.take(FAILURE_MESSAGE_LIMIT)}") }

    val portfolioUuid = runCatching { client.fetchKeyPermissions().portfolioUuid }.getOrNull()
    if (portfolioUuid.isNullOrBlank()) {
        println()
        println("intx.portfolio: SKIP (no portfolioUuid on this key)")
        return
    }
    runCatching { client.fetchIntxPortfolioRaw(portfolioUuid) }
        .onSuccess { body -> printFeeFields("intx.portfolio", body) }
        .onFailure { println("intx.portfolio: FAILED — ${it.message?.take(FAILURE_MESSAGE_LIMIT)}") }
}

/**
 * Pretty-prints the fee summary so tier nesting is visible. A flattened key/value dump cannot show
 * which `taker_fee_rate` belongs to which tier, and reading the wrong one misprices the whole
 * question. Carries volumes and tier thresholds only — no balances, keys or identifiers.
 */
private fun printStructured(body: String) {
    println()
    println("--- transaction_summary ---")
    var indent = 0
    val out = StringBuilder()
    val balanceField = Regex("\"(total_balance|[a-z_]*balance[a-z_]*)\"\\s*:\\s*\"[^\"]*\"")
    val redacted = balanceField.replace(body) { "\"${it.groupValues[1]}\":\"<redacted>\"" }
    redacted.forEach { ch ->
        when (ch) {
            '{', '[' -> {
                indent++
                out.append(ch).append('\n').append("  ".repeat(indent))
            }
            '}', ']' -> {
                indent--
                out.append('\n').append("  ".repeat(indent)).append(ch)
            }
            ',' -> out.append(ch).append('\n').append("  ".repeat(indent))
            else -> out.append(ch)
        }
    }
    println(out)
}

/**
 * Prints only fee-bearing fields rather than the whole document: these responses carry balances and
 * portfolio identifiers that have no business being echoed into a terminal or a transcript.
 */
private fun printFeeFields(
    label: String,
    body: String,
) {
    println()
    println("--- $label ---")
    val matches =
        Regex("\"([a-z_]*(?:fee|tier|volume)[a-z_]*)\"\\s*:\\s*\"?([^,\"}\\]]*)\"?", RegexOption.IGNORE_CASE)
            .findAll(body)
            .map { it.groupValues[1] to it.groupValues[2].trim() }
            .filter { it.second.isNotBlank() }
            .distinct()
            .toList()
    if (matches.isEmpty()) {
        println("  no fee-related fields in the response")
        return
    }
    matches.forEach { (key, value) -> println("  %-34s %s".format(key, value)) }
}

private fun requireEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: error("Missing required environment variable: $name")

private const val FAILURE_MESSAGE_LIMIT = 300
