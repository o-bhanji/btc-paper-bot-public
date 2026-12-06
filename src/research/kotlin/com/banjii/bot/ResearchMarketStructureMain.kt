package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.ScanRequest
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Do the three market-structure readings the bot records but never consults predict anything?
 *
 * **Pre-registered 2026-08-13, before the first run.**
 *
 * - **H1 funding rate** — how one-sided positioning is. When everyone is long, longs pay shorts.
 * - **H2 open interest** — how much money is in the contract.
 * - **H3 basis** — how far the futures mark sits above or below the index.
 *
 * For each: **pass** needs |t| >= 2.0 **and** the same sign in both halves of history. Anything else
 * is a fail. Three tests raise the chance of one looking good by luck, which is exactly what the
 * both-halves requirement is there to absorb — it is a replication demand, not a significance one.
 *
 * **Why these are worth asking when seven entry hypotheses have failed.** All three are recorded in
 * `paper-bot-futures-funding-rate-snapshots` — 41,429 rows — and referenced *nowhere* in `strategy/`,
 * `risk/` or `bot/track/`. They are genuinely untested rather than repeatedly refuted. And unlike the
 * indicator features, funding is **mechanical**: it is a payment that happens, observable in advance,
 * in the same category as the fee work rather than the prediction work.
 *
 * **Not being tested: funding as a cost.** At ~0.0013%/hour over a ~90 minute median hold that is
 * ~0.002% against 0.045% of fees, already known immaterial. This asks whether the *level* marks
 * crowded positioning.
 *
 * Outcomes are realised net from venue fills. Nothing here trusts our own trade records.
 *
 * Usage: SINCE=2026-01-01T00:00:00Z ./gradlew runResearchMarketStructure
 */
fun main() {
    val since =
        System.getenv("SINCE")?.ifBlank { null }?.let(Instant::parse)
            ?: Instant.parse("2026-01-01T00:00:00Z")

    println("=== MARKET STRUCTURE vs OUTCOME ===")
    println("Pre-registered: each feature passes only on |t| >= $STRUCTURE_MIN_T AND matching signs across halves.")
    println("Since: $since")
    println()

    val snapshots = loadStructureSnapshots()
    println("Loaded ${snapshots.values.sumOf { it.size }} funding snapshots across ${snapshots.size} symbols.")

    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireStructureEnv("COINBASE_API_KEY"),
            rawSecret = requireStructureEnv("COINBASE_API_SECRET"),
        )
    val observations = collectStructureObservations(client, snapshots, since)
    if (observations.size < STRUCTURE_MIN_SAMPLE) {
        println("Only ${observations.size} matched trades; below the $STRUCTURE_MIN_SAMPLE needed. No verdict.")
        return
    }

    STRUCTURE_FEATURES.forEach { feature ->
        val usable = observations.filter { feature.extract(it) != null }
        println()
        println("############ ${feature.label} (n=${usable.size}) ############")
        if (usable.size < STRUCTURE_MIN_SAMPLE) {
            println("  only ${usable.size} trades carry this reading; below $STRUCTURE_MIN_SAMPLE. No verdict.")
            return@forEach
        }
        structureEvaluate(feature, usable, "ALL SIDES")
        listOf("LONG", "SHORT").forEach { side ->
            val group = usable.filter { it.side == side }
            if (group.size >= MIN_SIDE_SAMPLE) {
                structureEvaluate(feature, group, side)
            } else {
                println("  $side: only ${group.size}, skipped")
            }
        }
    }

    println()
    println("Outcomes are realised net as a percentage of notional, from Coinbase's own fills.")
    println("A fail here means the effect is smaller than this sample can see, not that it is zero.")
}

private fun structureEvaluate(
    feature: StructureFeature,
    observations: List<StructureObservation>,
    label: String,
) {
    val full = structureSplit(feature, observations)
    val ordered = observations.sortedBy { it.at }
    val first = structureSplit(feature, ordered.take(ordered.size / 2))
    val second = structureSplit(feature, ordered.drop(ordered.size / 2))
    val passes = abs(full.t) >= STRUCTURE_MIN_T && first.sign == second.sign && first.sign != 0

    println("--- $label (n=${observations.size}) ---")
    println(
        "  low  half  n=%3d  mean feature %+.6f  net %+.4f%%"
            .format(full.lowCount, full.lowFeature, full.lowMean),
    )
    println(
        "  high half  n=%3d  mean feature %+.6f  net %+.4f%%"
            .format(full.highCount, full.highFeature, full.highMean),
    )
    println("  difference (low - high) %+.4f%%  t=%+.2f".format(full.difference, full.t))
    println(
        "  halves: first %+.4f%%, second %+.4f%% — %s"
            .format(first.difference, second.difference, if (first.sign == second.sign) "MATCH" else "DIFFER"),
    )
    println(if (passes) "  >>> PASS" else "  >>> FAIL")
}

private fun structureSplit(
    feature: StructureFeature,
    observations: List<StructureObservation>,
): StructureSplit {
    val ordered = observations.sortedBy { feature.extract(it) ?: 0.0 }
    val half = ordered.size / 2
    val low = ordered.take(half)
    val high = ordered.drop(half)
    if (low.isEmpty() || high.isEmpty()) return StructureSplit(0, 0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
    val lowMean = low.map { it.netPercent }.average()
    val highMean = high.map { it.netPercent }.average()
    val difference = lowMean - highMean
    val lowVariance = structureVariance(low.map { it.netPercent })
    val highVariance = structureVariance(high.map { it.netPercent })
    val standardError = sqrt(lowVariance / low.size + highVariance / high.size)
    return StructureSplit(
        lowCount = low.size,
        highCount = high.size,
        lowFeature = low.mapNotNull(feature.extract).average(),
        highFeature = high.mapNotNull(feature.extract).average(),
        lowMean = lowMean,
        highMean = highMean,
        difference = difference,
        t = if (standardError > 0.0) difference / standardError else 0.0,
    )
}

private fun structureVariance(values: List<Double>): Double {
    if (values.size < 2) return 0.0
    val mean = values.average()
    return values.sumOf { (it - mean) * (it - mean) } / (values.size - 1)
}

/**
 * Pairs every real closed trade with the most recent snapshot at or before it opened — what was
 * observable at entry, never a later reading.
 */
private fun collectStructureObservations(
    client: CoinbaseReadOnlyClient,
    snapshots: Map<String, List<StructureSnapshot>>,
    since: Instant,
): List<StructureObservation> {
    val mapper = jacksonObjectMapper()
    val observations = mutableListOf<StructureObservation>()
    STRUCTURE_PRODUCTS.forEach { (symbol, productId) ->
        val pages = runCatching { client.fetchAllHistoricalOrdersRaw(productId, since) }.getOrElse { emptyList() }
        val fills = pages.flatMap { parseFills(mapper.readTree(it)["orders"]) }.sortedBy { it.at }
        val positions = reconstructPositions(fills)
        val series = snapshots[symbol].orEmpty()
        val matched =
            positions.mapNotNull { position ->
                val notional = position.entryPrice * position.quantity
                if (notional <= 0.0) return@mapNotNull null
                val snapshot = series.lastOrNull { !it.at.isAfter(position.openedAt) } ?: return@mapNotNull null
                StructureObservation(
                    at = position.openedAt,
                    side = position.side,
                    netPercent = position.net / notional * STRUCTURE_PERCENT,
                    fundingRate = snapshot.fundingRate,
                    openInterest = snapshot.openInterest,
                    basisPercent = snapshot.basisPercent,
                )
            }
        println("  %-4s %3d closed trades, %3d matched to a snapshot".format(symbol, positions.size, matched.size))
        observations += matched
    }
    return observations
}

private fun loadStructureSnapshots(): Map<String, List<StructureSnapshot>> {
    val client = DynamoDbClient.create()
    val rows = mutableListOf<StructureSnapshot>()
    var startKey: Map<String, AttributeValue>? = null
    do {
        val response =
            client.scan(
                ScanRequest.builder()
                    .tableName("paper-bot-futures-funding-rate-snapshots")
                    .apply { if (!startKey.isNullOrEmpty()) exclusiveStartKey(startKey) }
                    .build(),
            )
        response.items().forEach { item -> toStructureSnapshot(item)?.let { rows += it } }
        startKey = response.lastEvaluatedKey()
    } while (!startKey.isNullOrEmpty())
    return rows.groupBy { it.symbol }.mapValues { (_, list) -> list.sortedBy { it.at } }
}

private fun toStructureSnapshot(item: Map<String, AttributeValue>): StructureSnapshot? {
    val symbol = item["symbol"]?.s()
    val at =
        (item["fundingTime"]?.s() ?: item["capturedAt"]?.s())
            ?.let { runCatching { Instant.parse(it) }.getOrNull() }
    if (symbol == null || at == null) return null
    val mark = item["markPrice"]?.n()?.toDoubleOrNull()
    val index = item["indexPrice"]?.n()?.toDoubleOrNull()
    return StructureSnapshot(
        symbol = symbol,
        at = at,
        fundingRate = item["fundingRatePercentPerHour"]?.n()?.toDoubleOrNull(),
        openInterest = item["openInterest"]?.s()?.toDoubleOrNull(),
        basisPercent =
            if (mark != null && index != null && index > 0.0) {
                (mark - index) / index * STRUCTURE_PERCENT
            } else {
                null
            },
    )
}

private data class StructureSnapshot(
    val symbol: String,
    val at: Instant,
    val fundingRate: Double?,
    val openInterest: Double?,
    val basisPercent: Double?,
)

private data class StructureObservation(
    val at: Instant,
    val side: String,
    val netPercent: Double,
    val fundingRate: Double?,
    val openInterest: Double?,
    val basisPercent: Double?,
)

private data class StructureFeature(
    val label: String,
    val extract: (StructureObservation) -> Double?,
)

private data class StructureSplit(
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

private fun requireStructureEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("Missing required environment variable: $name")

private val STRUCTURE_FEATURES =
    listOf(
        StructureFeature("H1 FUNDING RATE") { it.fundingRate },
        StructureFeature("H2 OPEN INTEREST") { it.openInterest },
        StructureFeature("H3 BASIS (mark vs index)") { it.basisPercent },
    )

private val STRUCTURE_PRODUCTS =
    listOf(
        "BTCEUR" to "BTC-PERP-INTX",
        "ETHEUR" to "ETH-PERP-INTX",
        "SOLEUR" to "SOL-PERP-INTX",
        "XRPEUR" to "XRP-PERP-INTX",
    )

private const val STRUCTURE_PERCENT = 100.0
private const val STRUCTURE_MIN_T = 2.0
private const val STRUCTURE_MIN_SAMPLE = 60
private const val MIN_SIDE_SAMPLE = 30
