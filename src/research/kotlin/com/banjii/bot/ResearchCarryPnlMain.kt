package com.banjii.bot

import com.banjii.bot.carry.config.CarryCredentials
import com.banjii.bot.carry.persistence.DynamoDbCarryPositionRepository
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Reports carry funding and mark-to-market components using venue and funding history data.
 */
fun main() {
    val credentials = CarryCredentials.fromEnvironment()
    val intx =
        CoinbaseReadOnlyClient(
            apiKey = credentials.perpetualsApiKey,
            rawSecret = credentials.perpetualsApiSecret,
        )
    val portfolioUuid = intx.fetchKeyPermissions().portfolioUuid ?: error("key has no INTX portfolio")

    val positions = readPositions(intx, portfolioUuid)
    println("=== CARRY P&L ===")
    println()
    if (positions.isEmpty()) {
        println("  no open perp positions")
        return
    }

    val header = arrayOf("coin", "side", "size", "entry", "mark", "realised", "mark P&L", "exp/hr")
    println("  %-10s %-6s %10s %10s %10s %11s %10s %10s".format(*header))
    positions.forEach { p ->
        val row =
            arrayOf<Any>(
                p.asset,
                p.side,
                p.size,
                p.marks.entryVwap,
                p.marks.markPrice,
                p.funding,
                p.unrealised,
                hourlyFunding(p.asset) * p.marks.notional,
            )
        println("  %-10s %-6s %10.2f %10.5f %10.5f %11.4f %10.4f %10.5f".format(*row))
    }

    val realised = positions.sumOf { it.funding }
    val unrealised = positions.sumOf { it.unrealised }
    val notional = positions.sumOf { it.marks.notional }
    val expectedPerHour = positions.sumOf { hourlyFunding(it.asset) * it.marks.notional }
    println()
    println("  REALISED           %+10.4f   aggregated_pnl - unrealized_pnl".format(realised))
    println("  MARK-TO-MARKET     %+10.4f   noise on a hedged pair; the spot side offsets it".format(unrealised))
    println("  ---------------------------------")
    println("  perp total         %+10.4f".format(realised + unrealised))
    println()
    println("  open notional      %10.2f".format(notional))
    println("  funding per hour   %10.5f   from the venue's current rates, at this notional".format(expectedPerHour))
    if (expectedPerHour > 0.0) {
        println("  realised / hourly  %10.1f   how many hours of funding the realised column implies".format(realised / expectedPerHour))
    }
    println()
    println("  `realised` is NOT funding. Coinbase settles perp P&L into USDC every 5 minutes, so `vwap`")
    println("  is the last settlement price: unrealized_pnl runs from it, aggregated_pnl runs from entry,")
    println("  and the difference is price P&L already paid into the balance. Funding lands in that same")
    println("  balance, which is why it cannot be separated by watching cash and is reconstructed below.")
    println()
    reportFunding(positions)
}

private const val FUNDING_TABLE = "paper-bot-perp-funding-universe"
private const val INTX_SUFFIX = "-PERP-INTX"

/**
 * Funding actually earned, hour by hour, from the rate and mark the collector recorded at the time.
 *
 * Reconstructed rather than read, because the venue reports no accrued-funding field on a position.
 * Both inputs are stored: `rawFundingRate` and `markPrice` per hour per product, so each settlement is
 * `rate x size x mark` — exact, rather than today's notional applied backwards over a moving price.
 *
 * The book supplies the open time. An hour is only counted once the position existed for it, so opening
 * at 17:30 earns nothing for the 17:00 settlement, which is the trap in comparing a balance against a
 * headline rate.
 */
private fun reportFunding(positions: List<CarryPerpPosition>) {
    val opened = runCatching { DynamoDbCarryPositionRepository().loadAll() }.getOrNull()
    if (opened == null) {
        println("  FUNDING: the carry book is unreadable, so there is no open time to measure from")
        return
    }
    val dynamo = DynamoDbClient.create()
    val now = Instant.now()
    var total = 0.0
    var settlements = 0

    println("  %-10s %8s %14s %12s".format("coin", "hours", "settlements", "funding"))
    positions.forEach { position ->
        val since = opened[position.asset]?.openedAt
        if (since == null) {
            println("  %-10s %8s %14s %12s".format(position.asset, "-", "-", "no book row"))
            return@forEach
        }
        val hours = hourBuckets(since, now)
        val earned =
            hours.sumOf { bucket ->
                val row = fundingRow(dynamo, bucket, position.asset) ?: return@sumOf 0.0
                val rate = row["rawFundingRate"]?.s()?.toDoubleOrNull() ?: return@sumOf 0.0
                val mark = row["markPrice"]?.n()?.toDoubleOrNull() ?: return@sumOf 0.0
                rate * position.size * mark
            }
        val counted = hours.count { fundingRow(dynamo, it, position.asset) != null }
        total += earned
        settlements += counted
        println(
            "  %-10s %8.1f %14d %12.4f".format(
                position.asset,
                Duration.between(since, now).toMinutes() / MINUTES_PER_HOUR,
                counted,
                earned,
            ),
        )
    }
    println()
    println("  FUNDING EARNED     %+10.4f across %d settlements".format(total, settlements))
    println()
    println("  A settlement missing from the table reads as zero, so this is a floor, not an estimate.")
    println("  Compare `settlements` against `hours`: they should match once the collector has caught up.")
}

private const val MINUTES_PER_HOUR = 60.0

/** Whole funding hours the position was open for. The opening hour is excluded — it settled before we held. */
private fun hourBuckets(
    since: Instant,
    now: Instant,
): List<String> {
    val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH").withZone(ZoneOffset.UTC)
    val first = since.plus(Duration.ofHours(1)).truncatedTo(java.time.temporal.ChronoUnit.HOURS)
    return generateSequence(first) { it.plus(Duration.ofHours(1)) }
        .takeWhile { !it.isAfter(now) }
        .map { formatter.format(it) }
        .toList()
}

private fun fundingRow(
    dynamo: DynamoDbClient,
    hourBucket: String,
    asset: String,
): Map<String, AttributeValue>? =
    runCatching {
        dynamo.getItem(
            GetItemRequest.builder()
                .tableName(FUNDING_TABLE)
                .key(
                    mapOf(
                        "hourBucket" to AttributeValue.builder().s(hourBucket).build(),
                        "productId" to AttributeValue.builder().s("$asset$INTX_SUFFIX").build(),
                    ),
                )
                .build(),
        ).item()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

/** The three prices a perp position is valued against, grouped so the position itself stays readable. */
private class PerpMarks(
    val entryVwap: Double,
    val markPrice: Double,
    val notional: Double,
)

private class CarryPerpPosition(
    val asset: String,
    val side: String,
    val size: Double,
    val marks: PerpMarks,
    /** Settled price P&L, NOT funding — see the note printed under the table. */
    val funding: Double,
    val unrealised: Double,
)

private fun readPositions(
    client: CoinbaseReadOnlyClient,
    portfolioUuid: String,
): List<CarryPerpPosition> {
    val body = client.fetchIntxPositionsRaw(portfolioUuid)
    val positions = jacksonObjectMapper().readTree(body)["positions"]?.toList().orEmpty()
    return positions.mapNotNull { position ->
        val symbol = position["symbol"]?.asString() ?: return@mapNotNull null
        val aggregated = position.money("aggregated_pnl")
        val unrealised = position.money("unrealized_pnl")
        CarryPerpPosition(
            asset = symbol.substringBefore('-'),
            // Reported explicitly rather than inferred from the sign of net_size, which is positive for
            // both sides — the discriminator is this field, not the quantity.
            side = position["position_side"]?.asString()?.removePrefix("POSITION_SIDE_") ?: "?",
            size = position["net_size"]?.asString()?.toDoubleOrNull() ?: 0.0,
            marks =
                PerpMarks(
                    entryVwap = position.money("entry_vwap"),
                    markPrice = position.money("mark_price"),
                    notional = position.money("position_notional"),
                ),
            funding = aggregated - unrealised,
            unrealised = unrealised,
        )
    }.sortedBy { it.asset }
}

/** INTX wraps every amount as `{"value":"...","currency":"USDC"}` rather than a bare number. */
private fun JsonNode.money(field: String): Double = this[field]?.get("value")?.asString()?.toDoubleOrNull() ?: 0.0

/**
 * The venue's current hourly funding rate for a coin's perp, as a fraction of notional.
 *
 * Read from the public product catalogue rather than the stored history, so the figure is what applies
 * to the *next* settlement rather than an average of past ones — which is what makes it a usable check
 * against a column that is supposed to grow by exactly this much each hour.
 */
private fun hourlyFunding(asset: String): Double {
    val url = "https://api.coinbase.com/api/v3/brokerage/market/products/$asset-PERP-INTX"
    val body =
        runCatching {
            java.net.http.HttpClient.newHttpClient().send(
                java.net.http.HttpRequest.newBuilder(java.net.URI(url)).GET().build(),
                java.net.http.HttpResponse.BodyHandlers.ofString(),
            ).body()
        }.getOrNull() ?: return 0.0
    val node = jacksonObjectMapper().readTree(body)
    return node["future_product_details"]?.get("perpetual_details")?.get("funding_rate")
        ?.asString()?.toDoubleOrNull() ?: 0.0
}
