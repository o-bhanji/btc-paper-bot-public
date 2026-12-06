package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.model.Candle
import java.time.Instant
import kotlin.math.sqrt

/**
 * Is the gap between the strongest and weakest perps big enough to pay for trading it?
 *
 * **Pre-registered here before the first run.** A cross-sectional strategy ranks the universe, buys
 * the leaders and shorts the laggards. Its appeal is that the market's own direction cancels, which
 * is the question this project could never resolve about the current system. Its cost is **two**
 * round trips per rebalance instead of one — roughly **0.09%** of notional at maker-in/taker-out.
 *
 * So there is one number that decides whether any of it is worth building: **does the top-minus-bottom
 * basket move more than 0.09% over a holding period, reliably?** Everything else is detail.
 *
 * **Registered before running:**
 *  1. **The bar.** Mean spread per rebalance must exceed **0.09%** with |t| >= 2. Below the bar it is
 *     a losing trade before it starts, however elegant.
 *  2. **Direction is not assumed.** Momentum (buy winners) and reversal (buy losers) are the same
 *     measurement with opposite sign, so both are reported. Six lookback/hold cells are examined and
 *     **all six are printed** — no cell is chosen after the fact.
 *  3. **The kill.** If no cell clears the bar, the wider-universe idea is closed on cost grounds
 *     before a line of strategy code is written.
 *
 * **Windows are non-overlapping by construction** — rebalances are spaced by the holding period.
 * Overlapping windows inflated t-statistics ~5x elsewhere in this project and are the single most
 * repeated methodological error in its history.
 *
 * **What this does not test:** whether the ranking is *stable*, what slippage on illiquid perps costs,
 * or whether the universe is tradeable at size. Those matter and come later; none of them matters at
 * all if the spread is smaller than the fees.
 *
 * **Read-only.**
 *
 * Usage: SINCE=2026-05-01T00:00:00Z ./gradlew runResearchCrossSectionalSpread
 */
fun main() {
    val since =
        System.getenv("SINCE")?.ifBlank { null }?.let(Instant::parse)
            ?: Instant.parse("2026-05-01T00:00:00Z")
    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireSpreadEnv("COINBASE_API_KEY"),
            rawSecret = requireSpreadEnv("COINBASE_API_SECRET"),
        )

    println("=== CROSS-SECTIONAL SPREAD ===")
    println("Bar to clear: %.2f%% per rebalance — two round trips, not one. Since: %s".format(FEE_BAR, since))
    println()

    val listed =
        runCatching {
            client.listProductSummaries(
                limit = PRODUCT_LIMIT,
                productType = "FUTURE",
                contractExpiryType = "PERPETUAL",
            )
        }
            .onFailure { println("  product listing failed: ${it.message}") }
            .getOrElse { emptyList() }
    val perps = listed.map { it.productId }.filter { it.endsWith(PERP_SUFFIX) }.sorted()
    println("  %d products listed, %d perpetual".format(listed.size, perps.size))
    if (perps.isEmpty() && listed.isNotEmpty()) {
        // A silent zero here would read as "no perps exist" when the real cause is a filter or a
        // permissions scope. Print what the venue actually returned so the difference is visible.
        println("  product types seen: ${listed.mapNotNull { it.productType }.distinct().take(TYPE_SAMPLE)}")
        println("  first ids: ${listed.take(ID_SAMPLE).map { it.productId }}")
    }

    val series =
        perps.mapNotNull { productId ->
            val candles =
                runCatching {
                    client.fetchCandlesBetween(
                        productId = productId,
                        granularity = "ONE_HOUR",
                        startTime = since,
                        endTime = Instant.now(),
                    )
                }.getOrNull().orEmpty().sortedBy { it.closeTime }
            if (candles.size < MIN_CANDLES) null else productId to candles
        }.toMap()
    println("  %d with a usable hourly history".format(series.size))
    if (series.size < MIN_UNIVERSE) {
        println("Universe too small to rank. Nothing to measure.")
        return
    }
    println()

    // Cross-sectional reversal is famously an illiquidity effect: the extreme movers are the thin
    // names, whose quoted prices are not prices you can trade at. If the result only exists in the
    // long tail it is not an edge, it is a spread you would pay. Ranking by median hourly turnover
    // and re-running on progressively more liquid subsets is the cheapest way to find out.
    val turnover =
        series.mapValues { (_, candles) ->
            candles.map { it.close.toDouble() * it.volume.toDouble() }.sorted().let { it[it.size / 2] }
        }
    LIQUIDITY_TIERS.forEach { tier ->
        val universe =
            if (tier >= series.size) {
                series
            } else {
                turnover.entries.sortedByDescending { it.value }.take(tier).associate { it.key to series.getValue(it.key) }
            }
        println(
            "--- most liquid %d products (median hourly turnover >= %,.0f) ---".format(
                universe.size,
                universe.keys.minOf { turnover.getValue(it) },
            ),
        )
        LOOKBACK_HOURS.forEach { lookback ->
            HOLD_HOURS.forEach { hold -> report(lookback, hold, universe) }
        }
        println()
    }
    println()
    println("Momentum is the printed number; reversal is the same figure with the sign flipped.")
    println("No cell above the bar in either direction is the registered kill for the whole idea.")
}

private fun report(
    lookbackHours: Long,
    holdHours: Long,
    series: Map<String, List<Candle>>,
) {
    val start = series.values.minOf { it.first().closeTime } + lookbackHours * MILLIS_PER_HOUR
    val end = series.values.maxOf { it.last().closeTime }
    val spreads = mutableListOf<Double>()

    // Step by the holding period so no two observations share an hour of price history.
    var at = start
    while (at + holdHours * MILLIS_PER_HOUR <= end) {
        val ranked =
            series.mapNotNull { (productId, candles) ->
                val past = candles.priceAt(at - lookbackHours * MILLIS_PER_HOUR) ?: return@mapNotNull null
                val now = candles.priceAt(at) ?: return@mapNotNull null
                val future = candles.priceAt(at + holdHours * MILLIS_PER_HOUR) ?: return@mapNotNull null
                if (past <= 0.0 || now <= 0.0) null else Ranked(productId, (now - past) / past, (future - now) / now)
            }
        if (ranked.size >= MIN_UNIVERSE) {
            val sorted = ranked.sortedByDescending { it.trailingReturn }
            val basket = (sorted.size / BASKET_DIVISOR).coerceAtLeast(1)
            val winners = sorted.take(basket).map { it.forwardReturn }.average()
            val losers = sorted.takeLast(basket).map { it.forwardReturn }.average()
            spreads += (winners - losers) * PERCENT
        }
        at += holdHours * MILLIS_PER_HOUR
    }

    if (spreads.size < MIN_OBSERVATIONS) {
        println("  rank %2dh / hold %2dh   n=%-4d too few rebalances to report".format(lookbackHours, holdHours, spreads.size))
        return
    }
    val mean = spreads.average()
    val sd = sqrt(spreads.sumOf { (it - mean) * (it - mean) } / spreads.size)
    val t = if (sd == 0.0) 0.0 else mean / (sd / sqrt(spreads.size.toDouble()))
    val verdict =
        when {
            mean > FEE_BAR && t >= T_BAR -> "MOMENTUM clears the bar"
            mean < -FEE_BAR && t <= -T_BAR -> "REVERSAL clears the bar"
            else -> "below the bar"
        }
    println(
        "  rank %2dh / hold %2dh   n=%-4d spread %+.4f%%  sd %.3f  t=%+.2f  → %s".format(
            lookbackHours,
            holdHours,
            spreads.size,
            mean,
            sd,
            t,
            verdict,
        ),
    )
}

/** Last close at or before [atMillis]; null when the series does not reach that far back. */
private fun List<Candle>.priceAt(atMillis: Long): Double? = lastOrNull { it.closeTime <= atMillis }?.close?.toDouble()

private data class Ranked(
    val productId: String,
    val trailingReturn: Double,
    val forwardReturn: Double,
)

private fun requireSpreadEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("Missing required environment variable: $name")

private val LIQUIDITY_TIERS = listOf(10, 25, 50, 1000)
private val LOOKBACK_HOURS = listOf(12L, 24L)
private val HOLD_HOURS = listOf(4L, 12L, 24L)

/** Maker in, taker out, twice — one round trip on the long leg and one on the short. */
private const val FEE_BAR = 0.09
private const val T_BAR = 2.0
private const val PERP_SUFFIX = "-PERP-INTX"
private const val TYPE_SAMPLE = 5
private const val ID_SAMPLE = 8
private const val PRODUCT_LIMIT = 500
private const val MIN_CANDLES = 500
private const val MIN_UNIVERSE = 8
private const val MIN_OBSERVATIONS = 30
private const val BASKET_DIVISOR = 5
private const val MILLIS_PER_HOUR = 3_600_000L
private const val PERCENT = 100.0
