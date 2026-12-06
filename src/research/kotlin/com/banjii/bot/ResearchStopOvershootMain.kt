package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant

/**
 * What protective stops actually cost when they fire.
 *
 * A stop names the price at which it should trigger. The venue then has to find a counterparty, and
 * the fill can land worse than the trigger. That difference is a pure loss: it is not a bad decision,
 * a bad signal or a fee, it is the gap between the protection that was requested and the protection
 * that was delivered.
 *
 * **Why this and not another entry feature.** The research-method invalidation recorded stop overshoot
 * at roughly 2% per affected trade, about twenty times the entry effects that have failed seven
 * consecutive tests, and comfortably above the 0.433% noise floor. Unlike those, it needs no
 * significance test at all — the trigger price and the fill price are both facts the venue reports,
 * so this is arithmetic, in the same category as the fee work rather than the prediction work.
 *
 * Adverse means worse for the position: a sell stop protecting a long that fills *below* its trigger,
 * or a buy stop protecting a short that fills *above* it. Favourable gaps are reported separately
 * rather than netted away, because averaging them together would hide the tail this is looking for.
 *
 * Usage: SINCE=2026-01-01T00:00:00Z ./gradlew runResearchStopOvershoot
 */
fun main() {
    val since =
        System.getenv("SINCE")?.ifBlank { null }?.let(Instant::parse)
            ?: Instant.parse("2026-01-01T00:00:00Z")
    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireEnvOrThrow("COINBASE_API_KEY"),
            rawSecret = requireEnvOrThrow("COINBASE_API_SECRET"),
        )

    println("=== STOP OVERSHOOT, FROM VENUE FILLS ===")
    println("Since: $since")
    println("Trigger price and fill price are both reported by the venue. No inference, no model.")
    println()

    val all = mutableListOf<StopFill>()
    STOP_PRODUCTS.forEach { (symbol, productId) ->
        val stops =
            runCatching { collectStopFills(client, productId, since) }
                .getOrElse {
                    println("  %-4s FAILED — %s".format(symbol, it.message?.take(ERROR_CHARS)))
                    return@forEach
                }
        if (stops.isEmpty()) {
            println("  %-4s no filled protective stops".format(symbol))
            return@forEach
        }
        printGroup(symbol, stops)
        all += stops
    }

    if (all.isEmpty()) return
    println()
    println("=== FLEET ===")
    printGroup("all", all)
    printTail(all)
    printFeeRates(all)
}

/** Historical account-specific details omitted from the public source. */
private fun printFeeRates(stops: List<StopFill>) {
    val priced = stops.filter { it.fee > 0.0 && it.notional > 0.0 }
    if (priced.isEmpty()) return
    println()
    println("=== WHAT STOPS PAID ===")
    println("  maker card %.5f%%, taker card %.5f%%".format(MAKER_CARD, TAKER_CARD))
    priced.groupBy { it.orderType }.toSortedMap().forEach { (type, group) ->
        val midpoint = (MAKER_CARD + TAKER_CARD) / 2.0
        val makers = group.count { it.feeRatePercent < midpoint }
        println(
            "  %-26s n=%3d  rate %.5f%%  maker %d / taker %d  fees EUR %.2f".format(
                type.ifBlank { "(none)" },
                group.size,
                group.sumOf { it.fee } / group.sumOf { it.notional } * PERCENT,
                makers,
                group.size - makers,
                group.sumOf { it.fee },
            ),
        )
    }
}

private fun printGroup(
    label: String,
    stops: List<StopFill>,
) {
    val adverse = stops.filter { it.slippagePercent > 0.0 }
    val euros = stops.sumOf { it.slippagePercent / PERCENT * it.notional }
    println(
        "  %-4s n=%3d  slipped=%3d (%2.0f%%)  mean=%+.4f%%  worst=%+.4f%%  cost=EUR %+.2f".format(
            label,
            stops.size,
            adverse.size,
            adverse.size * PERCENT / stops.size,
            stops.map { it.slippagePercent }.average(),
            stops.maxOf { it.slippagePercent },
            -euros,
        ),
    )
}

/**
 * The tail is the point. A mean over mostly-clean fills understates a cost that arrives in a handful
 * of bad ones, which is exactly the shape the earlier ~2% estimate implied.
 */
private fun printTail(stops: List<StopFill>) {
    val sorted = stops.map { it.slippagePercent }.sorted()
    println()
    println("  median %+.4f%%   p90 %+.4f%%   p99 %+.4f%%".format(pct(sorted, P50), pct(sorted, P90), pct(sorted, P99)))
    val bad = stops.filter { it.slippagePercent > MATERIAL_SLIPPAGE }
    println(
        "  above %.2f%%: %d of %d (%.1f%%), costing EUR %.2f of the total".format(
            MATERIAL_SLIPPAGE,
            bad.size,
            stops.size,
            bad.size * PERCENT / stops.size,
            bad.sumOf { it.slippagePercent / PERCENT * it.notional },
        ),
    )
    println()
    println("  per closed position that exits on a stop, this is the average drag:")
    println("  %+.4f%% of notional".format(-stops.map { it.slippagePercent }.average()))
}

private fun pct(
    sorted: List<Double>,
    fraction: Double,
): Double {
    if (sorted.isEmpty()) return 0.0
    return sorted[((sorted.size - 1) * fraction).toInt().coerceIn(0, sorted.size - 1)]
}

private fun collectStopFills(
    client: CoinbaseReadOnlyClient,
    productId: String,
    since: Instant,
): List<StopFill> {
    val mapper = jacksonObjectMapper()
    return client.fetchAllHistoricalOrdersRaw(productId, since)
        .flatMap { body -> mapper.readTree(body)["orders"]?.toList().orEmpty() }
        .mapNotNull(::toStopFill)
}

private fun toStopFill(order: JsonNode): StopFill? {
    val configuration = order["order_configuration"]
    val leg =
        configuration
            ?.propertyNames()
            ?.firstOrNull { it.contains("trigger", true) || it.contains("stop", true) }
            ?.let { configuration[it] }
    val trigger = leg?.let { it["stop_trigger_price"].toDoubleOrNull() ?: it["stop_price"].toDoubleOrNull() }
    val filled = order["average_filled_price"].toDoubleOrNull()
    val size = order["filled_size"].toDoubleOrNull()
    val usable =
        trigger != null && filled != null && size != null &&
            trigger > 0.0 && filled > 0.0 && size > 0.0
    if (!usable) return null

    // A SELL stop protects a long and should fill at or above its trigger; a BUY stop protects a
    // short and should fill at or below. Either way, positive means the fill was worse than asked.
    val isSell = order["side"].asStringOrNull().equals("SELL", ignoreCase = true)
    val slippage =
        if (isSell) (trigger!! - filled!!) / trigger else (filled!! - trigger!!) / trigger
    return StopFill(
        slippagePercent = slippage * PERCENT,
        notional = filled * size!!,
        orderType = order["order_configuration"]?.propertyNames()?.firstOrNull().orEmpty(),
        fee = order["total_fees"].toDoubleOrNull() ?: 0.0,
    )
}

private data class StopFill(
    val slippagePercent: Double,
    val notional: Double,
    val orderType: String = "",
    val fee: Double = 0.0,
) {
    val feeRatePercent: Double get() = if (notional > 0.0) fee / notional * PERCENT else 0.0
}

private fun JsonNode?.toDoubleOrNull(): Double? = this?.asStringOrNull()?.toDoubleOrNull()

private fun JsonNode?.asStringOrNull(): String? = this?.takeIf { !it.isNull }?.asString()?.takeIf { it.isNotBlank() }

private fun requireEnvOrThrow(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("Missing required environment variable: $name")

private val STOP_PRODUCTS =
    listOf(
        "BTC" to "BTC-PERP-INTX",
        "ETH" to "ETH-PERP-INTX",
        "SOL" to "SOL-PERP-INTX",
        "XRP" to "XRP-PERP-INTX",
    )

private const val PERCENT = 100.0
private const val ERROR_CHARS = 200
private const val MATERIAL_SLIPPAGE = 0.25
private const val P50 = 0.50
private const val P90 = 0.90
private const val P99 = 0.99
private const val MAKER_CARD = 0.01495
private const val TAKER_CARD = 0.02989
