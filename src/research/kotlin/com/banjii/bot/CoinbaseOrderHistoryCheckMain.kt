package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant

/** Account-specific historical notes omitted from the public source. */
fun main() {
    val productId = System.getenv("PRODUCT_ID")?.ifBlank { null } ?: "ETH-PERP-INTX"
    val since =
        System.getenv("SINCE")?.ifBlank { null }?.let(Instant::parse)
            ?: Instant.now().minusSeconds(DEFAULT_LOOKBACK_SECONDS)

    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireEnv("COINBASE_API_KEY"),
            rawSecret = requireEnv("COINBASE_API_SECRET"),
        )

    println("=== ORDER HISTORY, FROM THE VENUE ===")
    println("Product: $productId   since: $since")
    println()

    val body =
        runCatching { client.fetchHistoricalOrdersRaw(productId, since) }
            .getOrElse {
                println("FAILED — ${it.message?.take(FAILURE_LIMIT)}")
                return
            }

    if (System.getenv("DUMP_RAW")?.isNotBlank() == true) {
        println(body)
        return
    }
    val orders = jacksonObjectMapper().readTree(body)["orders"]
    if (orders == null || orders.isEmpty) {
        println("No orders in this window.")
        return
    }

    println(
        "  %-22s %-26s %-6s %-10s %10s %10s %10s".format(
            "created",
            "type",
            "side",
            "status",
            "limit",
            "stop",
            "filled",
        ),
    )
    orders.reversed().forEach { order ->
        val configuration = order["order_configuration"]
        val type = configuration?.propertyNames()?.firstOrNull() ?: "?"
        val leg = configuration?.get(type)
        println(
            "  %-22s %-26s %-6s %-10s %10s %10s %10s".format(
                order["created_time"].text().take(TIMESTAMP_WIDTH),
                type,
                order["side"].text(),
                order["status"].text(),
                leg.text("limit_price"),
                leg.text("stop_trigger_price", "stop_price"),
                order["filled_size"].text(),
            ),
        )
        val attached = order["attached_order_configuration"]
        if (attached != null && !attached.isNull && !attached.isEmpty) {
            println("      attached: $attached")
        }
        val reason = order["reject_reason"].text().ifBlank { order["cancel_message"].text() }
        if (reason.isNotBlank() && reason != "-") println("      reason: $reason")
    }

    println()
    println("An order the bot never submitted, or a cancellation it never requested, is the answer.")
}

private fun tools.jackson.databind.JsonNode?.text(vararg fields: String): String {
    if (this == null || isNull) return "-"
    if (fields.isEmpty()) return asString()?.takeIf { it.isNotBlank() } ?: "-"
    return fields.firstNotNullOfOrNull { this[it]?.asString()?.takeIf { value -> value.isNotBlank() } } ?: "-"
}

private fun requireEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: error("Missing required environment variable: $name")

private const val DEFAULT_LOOKBACK_SECONDS = 86_400L
private const val FAILURE_LIMIT = 300
private const val TIMESTAMP_WIDTH = 22
