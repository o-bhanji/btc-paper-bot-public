package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.model.Candle
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import kotlin.random.Random

/**
 * Is the bot's value in *when* it holds a position, rather than which one it holds?
 *
 * **Pre-registered in `plans/exposure-timing-permutation-v1.md` before this file existed.**
 *
 * Per-trade selection has failed seven pre-registered tests, yet the same system beat buy-and-hold
 * over the sample. Both can only be true if the value is in exposure timing — and nothing has tested
 * that, because every previous study conditions on a trade existing and so cannot see the decision to
 * stay flat.
 *
 * **Why permutation.** Hold windows overlap, which inflated one earlier set of t-statistics roughly
 * 5x. Rather than correct for it, this removes it: take the real positions and drop them at random
 * start times inside the same period, keeping count, duration, side and asset fixed. Only *when*
 * changes. A thousand draws give the distribution of luck, and the real result is reported as a
 * percentile of it.
 *
 * Randomising inside the same calendar period means both arms live through the same falling market,
 * so it cannot flatter the bot — and equally cannot say anything about a different market.
 *
 * **Two measurements, deliberately kept apart:**
 *  - `TIMING` — a fixed short over the bot's windows against random windows. Was it exposed at the
 *    right moments, ignoring which way it bet?
 *  - `DIRECTION` — the bot's real sides against a fixed short over those same windows. Given
 *    exposure, did it choose the right way?
 *
 * **Read-only.**
 *
 * Usage: SINCE=2026-05-01T00:00:00Z ./gradlew runResearchExposureTiming
 */
fun main() {
    val since =
        System.getenv("SINCE")?.ifBlank { null }?.let(Instant::parse)
            ?: Instant.parse("2026-05-01T00:00:00Z")
    val draws = System.getenv("DRAWS")?.toIntOrNull() ?: DEFAULT_DRAWS
    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireExposureEnv("COINBASE_API_KEY"),
            rawSecret = requireExposureEnv("COINBASE_API_SECRET"),
        )
    val mapper = jacksonObjectMapper()

    println("=== EXPOSURE TIMING ===")
    println("Same trades, same durations, same sides — only the start times are reshuffled.")
    println("Since: $since. Draws: $draws.")
    println()

    val episodes =
        EXPOSURE_PRODUCTS.flatMap { (symbol, productId) ->
            val fills =
                runCatching { client.fetchAllHistoricalOrdersRaw(productId, since) }
                    .getOrElse { emptyList() }
                    .flatMap { page -> parseFills(mapper.readTree(page)["orders"]) }
                    .sortedBy { it.at }
            reconstructPositions(fills).map { position ->
                Episode(
                    symbol = symbol,
                    isShort = position.side == "SHORT",
                    openedAt = position.openedAt,
                    holdSeconds = position.closedAt.epochSecond - position.openedAt.epochSecond,
                )
            }
        }
    if (episodes.isEmpty()) {
        println("No closed positions.")
        return
    }

    val windowStart = episodes.minOf { it.openedAt }
    val windowEnd = episodes.maxOf { it.openedAt.plusSeconds(it.holdSeconds) }
    val series =
        EXPOSURE_PRODUCTS.associate { (symbol, productId) ->
            symbol to
                runCatching {
                    client.fetchCandlesBetween(
                        productId = productId,
                        granularity = "ONE_HOUR",
                        startTime = windowStart.minusSeconds(SECONDS_PER_HOUR),
                        endTime = windowEnd.plusSeconds(SECONDS_PER_HOUR),
                    )
                }.getOrNull().orEmpty().sortedBy { it.closeTime }
        }

    val usable = episodes.filter { series[it.symbol]?.isNotEmpty() == true }
    val spanSeconds = windowEnd.epochSecond - windowStart.epochSecond
    val exposedSeconds = usable.sumOf { it.holdSeconds }
    println("  episodes            %d of %d usable".format(usable.size, episodes.size))
    println("  span                %.1f days".format(spanSeconds / SECONDS_PER_DAY.toDouble()))
    println(
        "  exposure fraction   %.1f%% (summed across assets, so it can exceed 100%%)".format(
            PERCENT * exposedSeconds / spanSeconds,
        ),
    )
    println()

    // TIMING strips the direction call out by betting the same way every time, so only placement can
    // move the number. DIRECTION then adds the real sides back over the identical windows.
    report(
        label = "TIMING    (fixed short, real windows vs random windows)",
        actual = usable.sumOf { scoreShort(it.symbol, it.openedAt, it.holdSeconds, series) },
        draws = draws,
        drawScore = { random ->
            usable.sumOf { episode ->
                scoreShort(episode.symbol, randomStart(episode, windowStart, spanSeconds, random), episode.holdSeconds, series)
            }
        },
    )
    report(
        label = "DIRECTION (real sides vs fixed short, same windows)",
        actual =
            usable.sumOf { episode ->
                val short = scoreShort(episode.symbol, episode.openedAt, episode.holdSeconds, series)
                if (episode.isShort) short else -short
            },
        draws = draws,
        drawScore = { random ->
            usable.sumOf { episode ->
                val short = scoreShort(episode.symbol, episode.openedAt, episode.holdSeconds, series)
                if (random.nextBoolean()) short else -short
            }
        },
    )

    println()
    println("A result inside the 5th-95th percentile on both is the registered kill: exposure timing")
    println("is not the edge either, and this system has no demonstrated edge of any kind.")
}

private fun report(
    label: String,
    actual: Double,
    draws: Int,
    drawScore: (Random) -> Double,
) {
    val random = Random(SEED)
    val scores = List(draws) { drawScore(random) }.sorted()
    val below = scores.count { it < actual }
    val percentile = PERCENT * below / scores.size
    val verdict =
        when {
            percentile >= UPPER_BAND -> "ABOVE the 95th percentile"
            percentile <= LOWER_BAND -> "BELOW the 5th percentile"
            else -> "inside the middle — indistinguishable from luck"
        }
    println("--- $label ---")
    println("  actual            %+.2f%% (summed over episodes)".format(actual))
    println("  random median     %+.2f%%".format(scores[scores.size / 2]))
    println(
        "  random 5th / 95th %+.2f%% / %+.2f%%".format(scores[scores.size / LOWER_INDEX], scores[scores.size * UPPER_INDEX / PERCENT_INT]),
    )
    println("  percentile        %.1f  → %s".format(percentile, verdict))
}

/** Return of a short held for [holdSeconds] from [start], in percent. */
private fun scoreShort(
    symbol: String,
    start: Instant,
    holdSeconds: Long,
    series: Map<String, List<Candle>>,
): Double {
    val candles = series[symbol] ?: return 0.0
    val open = candles.priceAtOrBefore(start) ?: return 0.0
    val close = candles.priceAtOrBefore(start.plusSeconds(holdSeconds)) ?: return 0.0
    if (open <= 0.0) return 0.0
    return ((open - close) / open) * PERCENT
}

/** A start drawn uniformly from the sample, leaving room for the episode's own duration. */
private fun randomStart(
    episode: Episode,
    windowStart: Instant,
    spanSeconds: Long,
    random: Random,
): Instant {
    val latest = (spanSeconds - episode.holdSeconds).coerceAtLeast(1L)
    return windowStart.plusSeconds(random.nextLong(latest))
}

private fun List<Candle>.priceAtOrBefore(at: Instant): Double? = lastOrNull { it.closeTime <= at.toEpochMilli() }?.close?.toDouble()

private data class Episode(
    val symbol: String,
    val isShort: Boolean,
    val openedAt: Instant,
    val holdSeconds: Long,
)

private fun requireExposureEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("Missing required environment variable: $name")

private val EXPOSURE_PRODUCTS =
    listOf(
        "BTC" to "BTC-PERP-INTX",
        "ETH" to "ETH-PERP-INTX",
        "SOL" to "SOL-PERP-INTX",
        "XRP" to "XRP-PERP-INTX",
    )

/** Fixed so the run is reproducible; the registered plan reads the result once. */
private const val SEED = 20260815L
private const val DEFAULT_DRAWS = 1000
private const val SECONDS_PER_HOUR = 3600L
private const val SECONDS_PER_DAY = 86_400L
private const val PERCENT = 100.0
private const val PERCENT_INT = 100
private const val UPPER_BAND = 95.0
private const val LOWER_BAND = 5.0
private const val LOWER_INDEX = 20
private const val UPPER_INDEX = 95
