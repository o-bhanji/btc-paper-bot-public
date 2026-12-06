package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient

/**
 * Prints the live top of book for the perps this system trades, beside the last trade.
 *
 * Step 2 of `plans/passive-entry-execution-v1.md` needs a price to rest at, and Coinbase's reference
 * for `best_bid_ask` never states whether it covers INTX perpetual futures — the documented example
 * is a spot pair. Unit tests can only prove the parsing; whether the venue serves a book for
 * `BTC-PERP-INTX` at all is a question only the venue answers.
 *
 * The spread is the second reason to run this, and it is easy to read backwards. A resting order does
 * not *pay* the spread — a buy that fills on the bid gets a better price than one that crosses to the
 * ask, so a wide spread makes passive entry look *more* attractive on paper. What it actually measures
 * is distance: how far a resting order sits from the price that would have filled instantly, and
 * therefore how much harder it is to fill and how much of any apparent gain is adverse selection.
 * Narrow spread means resting is nearly free; wide spread means the fill is the risk. Nothing in the
 * codebase has ever measured it.
 *
 * Read-only. Prints market data; changes nothing.
 *
 * Usage: ./gradlew runCoinbaseBestQuoteCheck
 */
fun main() {
    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireEnvVar("COINBASE_API_KEY"),
            rawSecret = requireEnvVar("COINBASE_API_SECRET"),
        )
    val products =
        System.getenv("PRODUCT_IDS")?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }
            ?: LIVE_PERPS

    println("=== TOP OF BOOK ===")
    println("Fee saved by resting instead of crossing: %.4f%% of notional.".format(FEE_SAVING_PERCENT))
    println("The spread is how far a resting order sits from an instant fill — distance, not cost.")
    println()
    println("  %-16s %12s %12s %12s %10s %10s".format("product", "bid", "ask", "last", "spread%", "x fee"))

    products.forEach { productId ->
        runCatching { client.fetchBestQuote(productId) to client.fetchCurrentPrice(productId) }
            .onSuccess { (quote, last) ->
                val note = if (quote.crossed) "CROSSED" else "%.2fx".format(quote.spreadPercent / FEE_SAVING_PERCENT)
                println(
                    "  %-16s %12.4f %12.4f %12.4f %10.4f %10s".format(
                        productId,
                        quote.bidPrice,
                        quote.askPrice,
                        last,
                        quote.spreadPercent,
                        note,
                    ),
                )
            }
            .onFailure { println("  %-16s FAILED — %s".format(productId, it.message?.take(FAILURE_LIMIT))) }
    }

    println()
    println("  'x fee' is the spread as a multiple of the fee saving. Well under 1x means resting is")
    println("  nearly free in price terms and the fee saving is close to pure gain. Near or above 1x")
    println("  means the fill is the risk: the order waits further from the market, fills less often,")
    println("  and any price improvement it does capture is mostly adverse selection.")
    println()
    println("  One instant on one day. Spreads widen in exactly the conditions that matter most, so")
    println("  this bounds nothing — it only says which asset is the easy case and which is not.")
}

private fun requireEnvVar(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: error("Missing required environment variable: $name")

private val LIVE_PERPS = listOf("BTC-PERP-INTX", "ETH-PERP-INTX", "SOL-PERP-INTX", "XRP-PERP-INTX")

/** Account-specific historical notes omitted from the public source. */
private const val FEE_SAVING_PERCENT = 0.01494

private const val FAILURE_LIMIT = 200
