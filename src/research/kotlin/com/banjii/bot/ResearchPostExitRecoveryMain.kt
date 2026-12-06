package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import kotlin.math.sqrt

/** Account-specific historical notes omitted from the public source. */
fun main() {
    val since =
        System.getenv("SINCE")?.ifBlank { null }?.let(Instant::parse)
            ?: Instant.parse("2026-05-01T00:00:00Z")
    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireRecoveryEnv("COINBASE_API_KEY"),
            rawSecret = requireRecoveryEnv("COINBASE_API_SECRET"),
        )
    val mapper = jacksonObjectMapper()

    println("=== POST-EXIT RECOVERY ===")
    println("Did price keep going the trade's way after the trade was closed? Since: $since")
    println("Positive = the trade left money behind. Read the LONG-vs-SHORT gap, not the levels.")
    println()

    val observations = mutableListOf<PostExitObservation>()
    RECOVERY_PRODUCTS.forEach { (symbol, productId) ->
        val fills =
            runCatching { client.fetchAllHistoricalOrdersRaw(productId, since) }
                .getOrElse { emptyList() }
                .flatMap { page -> parseFills(mapper.readTree(page)["orders"]) }
                .sortedBy { it.at }
        val positions = reconstructPositions(fills)
        var measured = 0
        positions.forEach { position ->
            val candles =
                runCatching {
                    client.fetchCandlesBetween(
                        productId = productId,
                        granularity = "FIVE_MINUTE",
                        startTime = position.closedAt,
                        endTime = position.closedAt.plusSeconds(RECOVERY_HORIZONS.max() * SECONDS_PER_MINUTE),
                    )
                }.getOrNull().orEmpty().sortedBy { it.closeTime }
            if (candles.isEmpty()) return@forEach
            measured++
            observations += observe(position, candles)
        }
        println("  %-4s %3d closed positions, %3d measured against 5m candles".format(symbol, positions.size, measured))
    }

    if (observations.isEmpty()) {
        println("Nothing could be measured.")
        return
    }
    println()
    RECOVERY_HORIZONS.forEach { horizon -> report(observations, horizon) }
    println()
    println("Prediction 3: if LONG and SHORT signal exits drift the same way, the rules are")
    println("exonerated and the long entries are the problem. Read that row first.")
}

private fun report(
    observations: List<PostExitObservation>,
    horizon: Long,
) {
    println("--- %d minutes after the exit ---".format(horizon))
    listOf("SIGNAL", "STOP").forEach { kind ->
        listOf("LONG", "SHORT").forEach { side ->
            val moves = observations.filter { it.exitKind == kind && it.side == side }.mapNotNull { it.moveAt(horizon) }
            if (moves.size < MIN_GROUP) {
                println("  %-6s %-6s n=%-4d too few to report".format(kind, side, moves.size))
                return@forEach
            }
            val mean = moves.average()
            val sd = sqrt(moves.sumOf { (it - mean) * (it - mean) } / moves.size)
            val t = if (sd == 0.0) 0.0 else mean / (sd / sqrt(moves.size.toDouble()))
            println(
                "  %-6s %-6s n=%-4d mean %+.4f%%  sd %.3f  t=%+.2f"
                    .format(kind, side, moves.size, mean * PERCENT, sd * PERCENT, t),
            )
        }
    }
}

/** Move in the direction the closed trade was betting on, measured from its own exit price. */
private fun observe(
    position: ClosedPosition,
    candles: List<com.banjii.bot.model.Candle>,
): PostExitObservation {
    val exit = position.exitPrice
    val isLong = position.side == "LONG"
    val byMinute =
        candles.mapIndexed { index, candle ->
            val minute = (index + 1L) * CANDLE_MINUTES
            val close = candle.close.toDouble()
            minute to if (isLong) (close - exit) / exit else (exit - close) / exit
        }.toMap()
    return PostExitObservation(
        side = position.side,
        exitKind = if (position.closedByStop) "STOP" else "SIGNAL",
        moveByMinute = byMinute,
    )
}

private data class PostExitObservation(
    val side: String,
    val exitKind: String,
    val moveByMinute: Map<Long, Double>,
) {
    /** Nearest measured point at or before the horizon, so a short candle series is not silently zero. */
    fun moveAt(horizon: Long): Double? {
        val nearest: Long = moveByMinute.keys.filter { minute -> minute <= horizon }.maxOrNull() ?: return null
        return moveByMinute[nearest]
    }
}

private fun requireRecoveryEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("Missing required environment variable: $name")

private val RECOVERY_PRODUCTS =
    listOf(
        "BTC" to "BTC-PERP-INTX",
        "ETH" to "ETH-PERP-INTX",
        "SOL" to "SOL-PERP-INTX",
        "XRP" to "XRP-PERP-INTX",
    )

/**
 * Half an hour to four hours. The short end is where a rule that bails out of a dip would show up;
 * the long end is roughly the median hold, so it asks whether a whole second trade's worth of move
 * was left behind.
 */
private const val HALF_HOUR_MINUTES = 30L
private const val ONE_HOUR_MINUTES = 60L
private const val TWO_HOUR_MINUTES = 120L
private const val FOUR_HOUR_MINUTES = 240L

private val RECOVERY_HORIZONS = listOf(HALF_HOUR_MINUTES, ONE_HOUR_MINUTES, TWO_HOUR_MINUTES, FOUR_HOUR_MINUTES)

private const val CANDLE_MINUTES = 5L
private const val SECONDS_PER_MINUTE = 60L
private const val MIN_GROUP = 15
private const val PERCENT = 100.0
