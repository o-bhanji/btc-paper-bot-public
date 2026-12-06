package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.model.Candle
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
            apiKey = requireNeutralityEnv("COINBASE_API_KEY"),
            rawSecret = requireNeutralityEnv("COINBASE_API_SECRET"),
        )
    val mapper = jacksonObjectMapper()

    println("=== SHORT NEUTRALITY ===")
    println("Benchmark: the same bet on the other assets, over each trade's own window. Since: $since")
    println()

    val positions =
        NEUTRALITY_PRODUCTS.flatMap { (symbol, productId) ->
            val fills =
                runCatching { client.fetchAllHistoricalOrdersRaw(productId, since) }
                    .getOrElse { emptyList() }
                    .flatMap { page -> parseFills(mapper.readTree(page)["orders"]) }
                    .sortedBy { it.at }
            reconstructPositions(fills).map { symbol to it }
        }
    if (positions.isEmpty()) {
        println("No closed positions.")
        return
    }

    val windowStart = positions.minOf { it.second.openedAt }
    val windowEnd = positions.maxOf { it.second.closedAt }
    val series =
        NEUTRALITY_PRODUCTS.associate { (symbol, productId) ->
            val candles =
                runCatching {
                    client.fetchCandlesBetween(
                        productId = productId,
                        granularity = "ONE_HOUR",
                        startTime = windowStart.minusSeconds(SECONDS_PER_HOUR),
                        endTime = windowEnd.plusSeconds(SECONDS_PER_HOUR),
                    )
                }.getOrNull().orEmpty().sortedBy { it.closeTime }
            println("  %-4s %5d hourly candles".format(symbol, candles.size))
            symbol to candles
        }
    println()

    val rows = positions.mapNotNull { (symbol, position) -> neutralise(symbol, position, series) }
    val skipped = positions.size - rows.size
    println("Neutralised %d of %d closed positions. %d had no peer coverage at both ends.".format(rows.size, positions.size, skipped))
    println()

    listOf("SHORT", "LONG").forEach { side ->
        val sideRows = rows.filter { it.side == side }
        if (sideRows.isEmpty()) return@forEach
        println("--- $side ---")
        report("all windows", sideRows)
        report("peer market FELL", sideRows.filter { it.peerMovePercent < 0.0 })
        report("peer market ROSE", sideRows.filter { it.peerMovePercent >= 0.0 })
        // If the gap is asset mix rather than timing, it lives in one or two symbols and vanishes
        // in the rest. Printed per asset so that cannot hide inside the pooled number.
        NEUTRALITY_PRODUCTS.forEach { (symbol, _) ->
            report("  ROSE / $symbol", sideRows.filter { it.peerMovePercent >= 0.0 && it.symbol == symbol })
        }
        println()
    }
    println("Prediction 3: neutral indistinguishable from zero in both buckets means there is no")
    println("per-trade skill to find, and the question becomes when to be exposed, not which trade.")
}

private fun report(
    label: String,
    rows: List<NeutralRow>,
) {
    if (rows.size < MIN_NEUTRAL_GROUP) {
        println("  %-18s n=%-4d too few to report".format(label, rows.size))
        return
    }
    val raw = rows.map { it.rawPercent }
    val benchmark = rows.map { it.benchmarkPercent }
    val neutral = rows.map { it.neutralPercent }
    println(
        "  %-18s n=%-4d raw %+.4f%%  benchmark %+.4f%%  neutral %+.4f%% (t=%+.2f)  beat market %.0f%%".format(
            label,
            rows.size,
            raw.average(),
            benchmark.average(),
            neutral.average(),
            tStatistic(neutral),
            PERCENT * neutral.count { it > 0.0 } / neutral.size,
        ),
    )
}

private fun tStatistic(values: List<Double>): Double {
    val mean = values.average()
    val sd = sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
    return if (sd == 0.0) 0.0 else mean / (sd / sqrt(values.size.toDouble()))
}

/**
 * The benchmark is the same directional bet on every *other* asset that has price coverage at both
 * ends of this trade's window. Conditioning on the trade's own asset would make the asset choice
 * invisible, which is exactly what is being measured.
 */
private fun neutralise(
    symbol: String,
    position: ClosedPosition,
    series: Map<String, List<Candle>>,
): NeutralRow? {
    val peerMoves =
        series.filterKeys { it != symbol }.values.mapNotNull { candles ->
            val start = candles.priceAt(position.openedAt) ?: return@mapNotNull null
            val end = candles.priceAt(position.closedAt) ?: return@mapNotNull null
            if (start <= 0.0) null else ((end - start) / start) * PERCENT
        }
    if (peerMoves.isEmpty()) return null

    val peerMove = peerMoves.average()
    val isLong = position.side == "LONG"
    // Gross, not net: fees are identical either side of the comparison and only add noise.
    val raw =
        if (isLong) {
            ((position.exitPrice - position.entryPrice) / position.entryPrice) * PERCENT
        } else {
            ((position.entryPrice - position.exitPrice) / position.entryPrice) * PERCENT
        }
    val benchmark = if (isLong) peerMove else -peerMove
    return NeutralRow(
        symbol = symbol,
        side = position.side,
        rawPercent = raw,
        benchmarkPercent = benchmark,
        neutralPercent = raw - benchmark,
        peerMovePercent = peerMove,
    )
}

/** Last close at or before [at]; null when the series does not reach back that far. */
private fun List<Candle>.priceAt(at: Instant): Double? = lastOrNull { it.closeTime <= at.toEpochMilli() }?.close?.toDouble()

private data class NeutralRow(
    val symbol: String,
    val side: String,
    val rawPercent: Double,
    val benchmarkPercent: Double,
    val neutralPercent: Double,
    val peerMovePercent: Double,
)

private fun requireNeutralityEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("Missing required environment variable: $name")

private val NEUTRALITY_PRODUCTS =
    listOf(
        "BTC" to "BTC-PERP-INTX",
        "ETH" to "ETH-PERP-INTX",
        "SOL" to "SOL-PERP-INTX",
        "XRP" to "XRP-PERP-INTX",
    )

private const val SECONDS_PER_HOUR = 3600L
private const val MIN_NEUTRAL_GROUP = 15
private const val PERCENT = 100.0
