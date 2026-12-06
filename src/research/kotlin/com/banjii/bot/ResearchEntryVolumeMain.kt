package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.model.Candle
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Does how much was traded at entry relate to how the trade turned out?
 *
 * **Pre-registered 2026-08-13, before the first run.**
 *
 * - **H1:** relative volume at entry is associated with realised net return as a percentage of
 *   notional.
 * - **Pass:** |t| >= 2.0 on the full sample **and** the same sign in both halves of history.
 * - **Fail:** anything else.
 *
 * **Why relative and not raw.** A BTC volume figure and an XRP one are not the same unit, and volume
 * drifts over months on every asset. Each candle's volume is therefore divided by the mean of the
 * [VOLUME_WINDOW] candles before it, giving "busier or quieter than lately" — comparable across
 * assets and across time, which raw volume is not.
 *
 * **Why it is worth asking.** `RangeStrategy` is 81 lines and decides everything from where price
 * sits inside its recent range. `Candle` carries `volume`, the candles are passed into the function,
 * and the word never appears. Drifting to the bottom of a range on thin trade is a different event
 * from being driven there on heavy selling, and the strategy cannot tell them apart.
 *
 * **The prior is poor and stated in advance.** This is a *predictive* feature, and predictive
 * features in this project are 0 for 7. It is not in the mechanical category that produced the fee
 * result. Expect a fail; run it because it is the last input nobody has examined and it costs an hour.
 *
 * Outcomes are realised net from venue fills. Nothing here trusts our own trade records.
 *
 * Usage: SINCE=2026-01-01T00:00:00Z ./gradlew runResearchEntryVolume
 */
fun main() {
    val since =
        System.getenv("SINCE")?.ifBlank { null }?.let(Instant::parse)
            ?: Instant.parse("2026-01-01T00:00:00Z")
    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireVolumeEnv("COINBASE_API_KEY"),
            rawSecret = requireVolumeEnv("COINBASE_API_SECRET"),
        )

    println("=== ENTRY VOLUME vs OUTCOME ===")
    println("Pre-registered: pass needs |t| >= $VOLUME_MIN_T on the full sample AND matching signs across halves.")
    println("Relative volume = candle volume / mean of the previous $VOLUME_WINDOW candles.")
    println("Since: $since")
    println()

    val observations = collectVolumeObservations(client, since)
    if (observations.size < VOLUME_MIN_SAMPLE) {
        println("Only ${observations.size} matched trades; below the $VOLUME_MIN_SAMPLE needed. No verdict.")
        return
    }

    println()
    volumeEvaluate(observations, "ALL SIDES")
    listOf("LONG", "SHORT").forEach { side ->
        val group = observations.filter { it.side == side }
        if (group.size >= VOLUME_MIN_SIDE) {
            volumeEvaluate(group, side)
        } else {
            println("  $side: only ${group.size} trades, skipped")
        }
    }

    println()
    println("A fail means the effect is smaller than this sample can see, not that it is zero.")
}

private fun volumeEvaluate(
    observations: List<VolumeObservation>,
    label: String,
) {
    val full = volumeSplit(observations)
    val ordered = observations.sortedBy { it.at }
    val first = volumeSplit(ordered.take(ordered.size / 2))
    val second = volumeSplit(ordered.drop(ordered.size / 2))
    val passes = abs(full.t) >= VOLUME_MIN_T && first.sign == second.sign && first.sign != 0

    println("--- $label (n=${observations.size}) ---")
    println(
        "  quiet entries  n=%3d  relVol %.2fx  net %+.4f%%"
            .format(full.lowCount, full.lowFeature, full.lowMean),
    )
    println(
        "  busy  entries  n=%3d  relVol %.2fx  net %+.4f%%"
            .format(full.highCount, full.highFeature, full.highMean),
    )
    println("  difference (quiet - busy) %+.4f%%   t=%+.2f".format(full.difference, full.t))
    println(
        "  halves: first %+.4f%%, second %+.4f%% — %s"
            .format(first.difference, second.difference, if (first.sign == second.sign) "MATCH" else "DIFFER"),
    )
    println(if (passes) "  >>> PASS" else "  >>> FAIL")
}

private fun volumeSplit(observations: List<VolumeObservation>): VolumeSplit {
    val ordered = observations.sortedBy { it.relativeVolume }
    val half = ordered.size / 2
    val low = ordered.take(half)
    val high = ordered.drop(half)
    if (low.isEmpty() || high.isEmpty()) return VolumeSplit(0, 0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
    val lowMean = low.map { it.netPercent }.average()
    val highMean = high.map { it.netPercent }.average()
    val difference = lowMean - highMean
    val lowVariance = volumeVariance(low.map { it.netPercent })
    val highVariance = volumeVariance(high.map { it.netPercent })
    val standardError = sqrt(lowVariance / low.size + highVariance / high.size)
    return VolumeSplit(
        lowCount = low.size,
        highCount = high.size,
        lowFeature = low.map { it.relativeVolume }.average(),
        highFeature = high.map { it.relativeVolume }.average(),
        lowMean = lowMean,
        highMean = highMean,
        difference = difference,
        t = if (standardError > 0.0) difference / standardError else 0.0,
    )
}

private fun volumeVariance(values: List<Double>): Double {
    if (values.size < 2) return 0.0
    val mean = values.average()
    return values.sumOf { (it - mean) * (it - mean) } / (values.size - 1)
}

private fun collectVolumeObservations(
    client: CoinbaseReadOnlyClient,
    since: Instant,
): List<VolumeObservation> {
    val mapper = jacksonObjectMapper()
    val observations = mutableListOf<VolumeObservation>()
    VOLUME_PRODUCTS.forEach { (symbol, productId) ->
        val pages = runCatching { client.fetchAllHistoricalOrdersRaw(productId, since) }.getOrElse { emptyList() }
        val fills = pages.flatMap { parseFills(mapper.readTree(it)["orders"]) }.sortedBy { it.at }
        val positions = reconstructPositions(fills)
        if (positions.isEmpty()) {
            println("  %-4s no closed positions".format(symbol))
            return@forEach
        }
        val candles =
            runCatching {
                client.fetchCandlesBetween(
                    productId = productId,
                    granularity = "FIFTEEN_MINUTE",
                    startTime = positions.minOf { it.openedAt }.minusSeconds(VOLUME_WARMUP_SECONDS),
                    endTime = positions.maxOf { it.closedAt },
                )
            }.getOrElse {
                println("  %-4s candles FAILED — %s".format(symbol, it.message?.take(VOLUME_ERROR_CHARS)))
                return@forEach
            }
        val series = relativeVolumeSeries(candles)
        val matched =
            positions.mapNotNull { position ->
                val notional = position.entryPrice * position.quantity
                if (notional <= 0.0) return@mapNotNull null
                val reading = series.lastOrNull { !it.first.isAfter(position.openedAt) } ?: return@mapNotNull null
                VolumeObservation(
                    at = position.openedAt,
                    side = position.side,
                    relativeVolume = reading.second,
                    netPercent = position.net / notional * VOLUME_PERCENT,
                )
            }
        println(
            "  %-4s %3d closed trades, %3d matched to a volume reading"
                .format(symbol, positions.size, matched.size),
        )
        observations += matched
    }
    return observations
}

/** Each bar's volume against the mean of the [VOLUME_WINDOW] bars before it. */
private fun relativeVolumeSeries(candles: List<Candle>): List<Pair<Instant, Double>> {
    val ordered = candles.sortedBy { it.closeTime }
    if (ordered.size <= VOLUME_WINDOW) return emptyList()
    return ordered.windowed(VOLUME_WINDOW + 1).mapNotNull { window ->
        val baseline = window.dropLast(1).map { it.volume.toDouble() }.average()
        if (baseline <= 0.0) return@mapNotNull null
        val current = window.last().volume.toDouble()
        Instant.ofEpochMilli(window.last().closeTime) to (current / baseline)
    }
}

private data class VolumeObservation(
    val at: Instant,
    val side: String,
    val relativeVolume: Double,
    val netPercent: Double,
)

private data class VolumeSplit(
    val lowCount: Int,
    val highCount: Int,
    val lowFeature: Double,
    val highFeature: Double,
    val lowMean: Double,
    val highMean: Double,
    val difference: Double,
    val t: Double,
) {
    val sign: Int
        get() =
            when {
                difference > 0 -> 1
                difference < 0 -> -1
                else -> 0
            }
}

private fun requireVolumeEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("Missing required environment variable: $name")

private val VOLUME_PRODUCTS =
    listOf(
        "BTC" to "BTC-PERP-INTX",
        "ETH" to "ETH-PERP-INTX",
        "SOL" to "SOL-PERP-INTX",
        "XRP" to "XRP-PERP-INTX",
    )

/** Twenty 15m candles, matching the indicator window the strategy already uses. */
private const val VOLUME_WINDOW = 20

private const val VOLUME_WARMUP_SECONDS = 21L * 15L * 60L
private const val VOLUME_PERCENT = 100.0
private const val VOLUME_MIN_T = 2.0
private const val VOLUME_MIN_SAMPLE = 60
private const val VOLUME_MIN_SIDE = 30
private const val VOLUME_ERROR_CHARS = 200
