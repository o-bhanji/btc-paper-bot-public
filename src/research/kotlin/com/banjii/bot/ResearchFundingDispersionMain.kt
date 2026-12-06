package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient

/**
 * Is there enough spread in funding rates across the perp universe to rank on at all?
 *
 * The mechanism worth testing is crowding: funding is a cash payment from longs to shorts, so an
 * extreme positive rate means a crowd is long with borrowed money and paying to stay there. Crowded
 * leverage is fragile. That is a reason money should change hands, not a pattern someone found.
 *
 * **It cannot be backtested.** Coinbase exposes funding as a *current snapshot* on the product
 * endpoint and no history; the local `paper-bot-futures-funding-rate-snapshots` table covers only the
 * four traded assets. Testing the mechanism properly therefore needs history that does not exist yet.
 *
 * Before committing to collect that history for months, this asks the cheap question that could close
 * the idea today: **do the rates actually differ across products?** If every perp funds at roughly the
 * same rate, there is nothing to rank and no amount of waiting will help.
 *
 * A single snapshot cannot show whether dispersion *persists* — only whether it exists at a moment.
 * That is exactly the limit of what one read can establish, and the reason this is a gate rather than
 * a study.
 *
 * **Read-only.**
 *
 * Usage: ./gradlew runResearchFundingDispersion
 */
fun main() {
    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireFundingEnv("COINBASE_API_KEY"),
            rawSecret = requireFundingEnv("COINBASE_API_SECRET"),
        )

    println("=== FUNDING DISPERSION ===")
    println("One snapshot. Asks only whether rates differ enough across products to rank on.")
    println()

    val perps =
        runCatching {
            client.listProductSummaries(
                limit = FUNDING_PRODUCT_LIMIT,
                productType = "FUTURE",
                contractExpiryType = "PERPETUAL",
            )
        }.getOrElse { emptyList() }
            .map { it.productId }
            .filter { it.endsWith(FUNDING_PERP_SUFFIX) }
            .sorted()

    val rates =
        perps.mapNotNull { productId ->
            runCatching { client.fetchFuturesFundingSnapshot(productId) }
                .getOrNull()
                ?.let { productId to it.fundingRatePercentPerHour }
        }
    if (rates.size < MIN_FUNDING_UNIVERSE) {
        println("  only ${rates.size} products returned a funding rate — too few to judge dispersion")
        return
    }

    // The reversal result an hour ago was entirely illiquid names. Funding extremes plausibly live in
    // the same tail — meme and micro-cap perps fund hardest — so the spread is re-measured inside
    // liquid subsets before it is believed. Turnover from 24h of hourly candles.
    val turnover =
        rates.mapNotNull { (productId, _) ->
            val candles =
                runCatching {
                    client.fetchCandlesBetween(
                        productId = productId,
                        granularity = "ONE_HOUR",
                        startTime = java.time.Instant.now().minusSeconds(TURNOVER_LOOKBACK_SECONDS),
                        endTime = java.time.Instant.now(),
                    )
                }.getOrNull().orEmpty()
            if (candles.isEmpty()) {
                null
            } else {
                productId to candles.map { it.close.toDouble() * it.volume.toDouble() }.sorted()[candles.size / 2]
            }
        }.toMap()

    LIQUID_TIERS.forEach { tier ->
        val universe =
            turnover.entries.sortedByDescending { it.value }.take(tier).map { it.key }.toSet()
        val subset = rates.filter { it.first in universe }.sortedByDescending { it.second }
        if (subset.size < MIN_FUNDING_UNIVERSE) {
            println("  most liquid %-3d — only %d with funding, too few".format(tier, subset.size))
            return@forEach
        }
        val slice = (subset.size / FUNDING_BASKET_DIVISOR).coerceAtLeast(1)
        val gap = subset.take(slice).map { it.second }.average() - subset.takeLast(slice).map { it.second }.average()
        println(
            "  most liquid %-3d  min turnover %,10.0f/h   funding spread %+.4f%% per 24h".format(
                tier,
                universe.minOf { turnover.getValue(it) },
                gap * HOURS_PER_DAY,
            ),
        )
    }
    println()

    val sorted = rates.sortedByDescending { it.second }
    val values = sorted.map { it.second }
    val basket = (values.size / FUNDING_BASKET_DIVISOR).coerceAtLeast(1)
    val topMean = values.take(basket).average()
    val bottomMean = values.takeLast(basket).average()

    println("  %d products with a funding rate".format(rates.size))
    println("  median      %+.6f%% per hour".format(values[values.size / 2]))
    println("  top %d mean  %+.6f%% per hour".format(basket, topMean))
    println("  bottom %d   %+.6f%% per hour".format(basket, bottomMean))
    println("  spread      %+.6f%% per hour  =  %+.4f%% per 24h".format(topMean - bottomMean, (topMean - bottomMean) * HOURS_PER_DAY))
    println()
    println("  highest:")
    sorted.take(EXTREME_SAMPLE).forEach { (productId, rate) -> println("    %-24s %+.6f%%/h".format(productId, rate)) }
    println("  lowest:")
    sorted.takeLast(EXTREME_SAMPLE).forEach { (productId, rate) -> println("    %-24s %+.6f%%/h".format(productId, rate)) }
    println()
    println("Read the 24h spread against the ~0.09% it costs to hold both legs of a ranked pair.")
    println("Funding accrues while the position is open, so a spread far below that cannot pay for itself.")
}

private fun requireFundingEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("Missing required environment variable: $name")

private const val FUNDING_PERP_SUFFIX = "-PERP-INTX"
private const val FUNDING_PRODUCT_LIMIT = 500
private const val MIN_FUNDING_UNIVERSE = 20
private const val FUNDING_BASKET_DIVISOR = 5
private const val EXTREME_SAMPLE = 5
private const val HOURS_PER_DAY = 24.0
private val LIQUID_TIERS = listOf(25, 50, 100)
private const val TURNOVER_LOOKBACK_SECONDS = 86_400L
