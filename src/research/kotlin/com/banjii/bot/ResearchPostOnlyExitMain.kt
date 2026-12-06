package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant

/** Historical account-specific details omitted from the public source. */
fun main() {
    val since =
        System.getenv("SINCE")?.ifBlank { null }?.let(Instant::parse)
            ?: Instant.parse("2026-01-01T00:00:00Z")
    val client =
        CoinbaseReadOnlyClient(
            apiKey = requirePostOnlyEnv("COINBASE_API_KEY"),
            rawSecret = requirePostOnlyEnv("COINBASE_API_SECRET"),
        )

    println("=== POST-ONLY EXIT FEASIBILITY ===")
    println("Signal-chosen exits only. Stops are excluded: a stop must cross the book by definition.")
    println("Saving when filled: %.5f%% of notional. Since: %s".format(MAKER_SAVING * PERCENT, since))
    println()

    val outcomes = mutableListOf<ExitReplay>()
    POST_ONLY_PRODUCTS.forEach { (symbol, productId) ->
        val mapper = jacksonObjectMapper()
        val pages = runCatching { client.fetchAllHistoricalOrdersRaw(productId, since) }.getOrElse { emptyList() }
        val fills = pages.flatMap { parseFills(mapper.readTree(it)["orders"]) }.sortedBy { it.at }
        val signalExits = reconstructPositions(fills).filterNot { it.closedByStop }
        var replayed = 0
        signalExits.forEach { position ->
            val candles =
                runCatching {
                    client.fetchCandlesBetween(
                        productId = productId,
                        granularity = "ONE_MINUTE",
                        startTime = position.closedAt,
                        endTime = position.closedAt.plusSeconds(HORIZON_MINUTES.max() * SECONDS_PER_MINUTE),
                    )
                }.getOrNull().orEmpty().sortedBy { it.closeTime }
            if (candles.isEmpty()) return@forEach
            replayed++
            outcomes += replay(position, candles)
        }
        println("  %-4s %3d signal exits, %3d replayed against 1m candles".format(symbol, signalExits.size, replayed))
    }

    if (outcomes.isEmpty()) {
        println("No signal exits could be replayed.")
        return
    }
    println()
    HORIZON_MINUTES.forEach { horizon -> report(outcomes, horizon) }
    println()
    println("A fill here means the tape traded at or through the resting price, which is necessary")
    println("but not sufficient — real queue position could still miss it. Treat these as an upper")
    println("bound on the fill rate, and therefore on the saving.")
}

private fun report(
    outcomes: List<ExitReplay>,
    horizon: Long,
) {
    val filled = outcomes.filter { it.fillMinute != null && it.fillMinute <= horizon }
    val missed = outcomes - filled.toSet()
    val fillRate = filled.size.toDouble() / outcomes.size
    // Saving is booked only on fills; a miss falls back to market at the horizon and pays the drift.
    val saving = fillRate * MAKER_SAVING
    val drift = if (missed.isEmpty()) 0.0 else missed.mapNotNull { it.adverseDriftAt(horizon) }.average()
    val cost = (1.0 - fillRate) * drift
    val net = saving - cost

    println("--- wait up to %d minute(s) ---".format(horizon))
    println("  filled            %3d of %3d  (%.0f%%)".format(filled.size, outcomes.size, fillRate * PERCENT))
    println("  saving when filled     %+.5f%% of notional".format(saving * PERCENT))
    println("  adverse drift on misses %+.5f%% (mean)".format(drift * PERCENT))
    println("  expected net           %+.5f%% per signal exit  %s".format(net * PERCENT, if (net > 0) "WORTH IT" else "NEGATIVE"))
}

/**
 * A closing sell rests where the market fill printed and needs the tape to come back up to it; a
 * closing buy needs it to come back down. Whichever way, the position is being exited into a move
 * that is going the other way.
 */
private fun replay(
    position: ClosedPosition,
    candles: List<com.banjii.bot.model.Candle>,
): ExitReplay {
    val isSellToClose = position.side == "LONG"
    val resting = position.exitPrice
    var fillMinute: Long? = null
    val drift = mutableMapOf<Long, Double>()
    candles.forEachIndexed { index, candle ->
        val minute = index + 1L
        val touched =
            if (isSellToClose) candle.high.toDouble() >= resting else candle.low.toDouble() <= resting
        if (touched && fillMinute == null) fillMinute = minute
        val close = candle.close.toDouble()
        // Positive means worse than having taken the immediate fill.
        drift[minute] = if (isSellToClose) (resting - close) / resting else (close - resting) / resting
    }
    return ExitReplay(fillMinute = fillMinute, driftByMinute = drift)
}

private data class ExitReplay(
    val fillMinute: Long?,
    val driftByMinute: Map<Long, Double>,
) {
    fun adverseDriftAt(horizon: Long): Double? = driftByMinute[horizon]?.coerceAtLeast(0.0)
}

private fun requirePostOnlyEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("Missing required environment variable: $name")

private val POST_ONLY_PRODUCTS =
    listOf(
        "BTC" to "BTC-PERP-INTX",
        "ETH" to "ETH-PERP-INTX",
        "SOL" to "SOL-PERP-INTX",
        "XRP" to "XRP-PERP-INTX",
    )

/**
 * The first run of this study capped the wait at 10 minutes, which was never argued for — passive
 * *entry* rests for 30 ([[FPE_WAIT]]), and patience is the whole mechanism. Extended to 30 and 60 so
 * the exit is given at least the patience the entry gets.
 */
private val HORIZON_MINUTES = listOf(1L, 2L, 5L, 10L, 20L, 30L, 60L)

/** Taker 0.02989% less maker 0.01495%, as a fraction. */
private const val MAKER_SAVING = 0.0001494

private const val SECONDS_PER_MINUTE = 60L
private const val PERCENT = 100.0
