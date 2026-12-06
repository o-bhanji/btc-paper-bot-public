package com.banjii.bot

import com.banjii.bot.config.ConfigLoader
import com.banjii.bot.exchange.coinbase.CoinbaseOrderExecutionClient
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.persistence.RepositoryFactory
import java.nio.file.Path

/** Historical account-specific details omitted from the public source. */
object RealExecutionCostGapMain {
    private val ORDER_ID = Regex("orderId=([a-zA-Z0-9\\-]+)")

    @JvmStatic
    fun main(args: Array<String>) {
        val symbols =
            (System.getenv("SYMBOLS") ?: "BTCEUR,ETHEUR,SOLEUR,XRPEUR")
                .split(",").map { it.trim() }.filter { it.isNotBlank() }
        val config = ConfigLoader(configFile = Path.of("config.json")).load()
        val repositories = RepositoryFactory().create(config)
        val intentRepository = repositories.orderIntentRepository
        val costRepository = repositories.realExecutionCostRepository
        if (intentRepository == null || costRepository == null) {
            println("Order-intent or real-execution-cost repository unavailable; nothing to check.")
            return
        }
        val client =
            CoinbaseOrderExecutionClient(
                apiKey = config.coinbaseApiKey,
                rawSecret = config.coinbaseApiSecret,
                baseUrl = config.coinbaseBaseUrl,
            )

        println("=== WHICH ORDERS HAVE NO COST ROW, AND WHY ===")
        println("CANCELLED or EXPIRED is correct — a replaced stop never filled.")
        println("FILLED is a hole: real money moved and nothing recorded it.")
        println()

        val outcomes = mutableMapOf<String, MutableList<String>>()
        var checked = 0
        symbols.forEach { symbol ->
            intentRepository.findAll(symbol)
                .filter { it.status == OrderIntentStatus.SUBMITTED }
                .forEach { intent ->
                    val orderId =
                        intent.venueOrderId?.takeIf { it.isNotBlank() }
                            ?: ORDER_ID.find(intent.statusReason)?.groupValues?.getOrNull(1)
                            ?: return@forEach
                    if (costRepository.findByOrderId(orderId) != null) return@forEach
                    checked++
                    val status =
                        runCatching { client.getHistoricalOrder(orderId) }
                            .getOrNull()
                            ?.takeIf { it.success }
                            ?.status
                            ?.uppercase()
                            ?: "LOOKUP_FAILED"
                    outcomes.getOrPut(status) { mutableListOf() }.add("$symbol ${intent.createdAt.take(19)} $orderId")
                }
        }

        println("Stranded orders checked against the venue: $checked")
        println()
        outcomes.entries.sortedByDescending { it.value.size }.forEach { (status, rows) ->
            val verdict =
                when (status) {
                    "FILLED" -> "  <-- REAL GAP: money moved, nothing recorded"
                    "CANCELLED", "EXPIRED" -> "  (correct: never filled)"
                    else -> "  (unresolved)"
                }
            println("  %-16s %4d%s".format(status, rows.size, verdict))
        }

        val filled = outcomes["FILLED"].orEmpty()
        if (filled.isEmpty()) {
            println()
            println("No filled orders are missing a cost row. The gap is replaced stops, which is correct,")
            println("and the incompleteness has some other cause.")
            return
        }
        println()
        println("The ${filled.size} filled-but-unrecorded orders:")
        filled.sorted().take(MAX_LISTED).forEach { println("  $it") }
        if (filled.size > MAX_LISTED) println("  ... and ${filled.size - MAX_LISTED} more")
    }

    private const val MAX_LISTED = 25
}
