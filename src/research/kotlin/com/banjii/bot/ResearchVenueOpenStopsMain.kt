package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * What protective stop is actually resting on the venue, per product.
 *
 * Two components write the same stop: the bot's own TP/SL lifecycle and the position guardian. Both
 * log what they *submitted*, and the guardian additionally reports a `currentStop` that comes from
 * its persisted state rather than from the exchange. That leaves no single place to read what is
 * genuinely live, which matters because a stop is the only thing standing between an open position
 * and an unbounded loss.
 *
 * This reads the venue directly and prints every open order per product, so the answer never depends
 * on which component logged last. **Read-only** — it places, edits and cancels nothing.
 *
 * Usage: ./gradlew runResearchVenueOpenStops
 */
fun main() {
    val since =
        System.getenv("SINCE")?.ifBlank { null }?.let(Instant::parse)
            ?: Instant.now().minus(OPEN_ORDER_LOOKBACK_DAYS, ChronoUnit.DAYS)
    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireStopEnv("COINBASE_API_KEY"),
            rawSecret = requireStopEnv("COINBASE_API_SECRET"),
        )
    val mapper = jacksonObjectMapper()

    println("=== OPEN ORDERS ON THE VENUE ===")
    println("Since: $since. Read-only.")
    println()

    STOP_PRODUCTS.forEach { (symbol, productId) ->
        val orders =
            runCatching { client.fetchAllHistoricalOrdersRaw(productId, since) }
                .getOrElse { failure ->
                    println("  %-4s could not be read: %s".format(symbol, failure.message))
                    return@forEach
                }
                .flatMap { page -> mapper.readTree(page)["orders"]?.toList().orEmpty() }
                .filter { it["status"]?.asString() == OPEN_STATUS }

        if (orders.isEmpty()) {
            println("  %-4s no open orders".format(symbol))
            return@forEach
        }
        orders.forEach { order ->
            println(
                "  %-4s %-5s %-28s trigger=%-12s limit=%-12s size=%s".format(
                    symbol,
                    order["side"]?.asString() ?: "?",
                    order["order_type"]?.asString() ?: "?",
                    order.triggerPrice() ?: "n/a",
                    order.limitPrice() ?: "n/a",
                    order["order_configuration"]?.firstConfig()?.get("base_size")?.asString() ?: "?",
                ),
            )
            println("       orderId=${order["order_id"]?.asString() ?: "?"}")
        }
    }
    println()
    println("Compare `trigger` against POSITION_GUARDIAN currentStop and the bot's last")
    println("`edited protective stop` line. The venue is the only one of the three that is authoritative.")
}

/** Stop price lives under a different key per order type, so try each rather than assume one shape. */
private fun JsonNode.triggerPrice(): String? =
    this["order_configuration"]?.firstConfig()?.let { config ->
        config["stop_price"]?.asString()
            ?: config["stop_trigger_price"]?.asString()
            ?: config["trigger_price"]?.asString()
    }

private fun JsonNode.limitPrice(): String? = this["order_configuration"]?.firstConfig()?.get("limit_price")?.asString()

private fun JsonNode.firstConfig(): JsonNode? = propertyNames().firstOrNull()?.let { this[it] }

private fun requireStopEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("Missing required environment variable: $name")

private val STOP_PRODUCTS =
    listOf(
        "BTC" to "BTC-PERP-INTX",
        "ETH" to "ETH-PERP-INTX",
        "SOL" to "SOL-PERP-INTX",
        "XRP" to "XRP-PERP-INTX",
    )

private const val OPEN_STATUS = "OPEN"
private const val OPEN_ORDER_LOOKBACK_DAYS = 3L
