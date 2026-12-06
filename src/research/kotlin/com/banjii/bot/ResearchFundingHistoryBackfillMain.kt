package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Downloads hourly funding and mark-price history for the perpetual universe into a local file.
 *
 * Coinbase International publishes this openly — no key, no signing — going back to 2023-10-08 for
 * BTC, roughly 25,000 hourly points. Because each row carries **both** the funding rate and the mark
 * price, carry and the price drift against it come from one source with no alignment problem between
 * two datasets.
 *
 * **Written to a file, not a table.** A full backfill is over a million rows; pushing that through
 * DynamoDB would take hours and buy nothing, since every consumer wants the whole series in memory
 * anyway. The hourly collector still owns the live table — it captures open interest and index price,
 * which this endpoint does not return.
 *
 * Output is JSONL, one point per line, appended in instrument order:
 * `{"instrument":"BTC-PERP","eventTime":"...","fundingRate":0.000004,"markPrice":62981.8}`
 *
 * Needs no credentials at all — universe and history are both public.
 *
 * Usage:
 *   SINCE=2025-08-15T00:00:00Z ./gradlew runResearchFundingHistoryBackfill
 *   MAX_PRODUCTS=25 SINCE=... ./gradlew runResearchFundingHistoryBackfill
 *   INSTRUMENTS=MATIC-PERP,FTM-PERP APPEND=true SINCE=... ./gradlew runResearchFundingHistoryBackfill
 */
fun main() {
    val since =
        System.getenv("SINCE")?.ifBlank { null }?.let(Instant::parse)
            ?: Instant.now().minus(DEFAULT_LOOKBACK_DAYS, ChronoUnit.DAYS)
    val maxProducts = System.getenv("MAX_PRODUCTS")?.toIntOrNull() ?: Int.MAX_VALUE
    val outputPath = System.getenv("OUTPUT")?.ifBlank { null } ?: DEFAULT_OUTPUT

    val publicClient = CoinbaseInternationalPublicClient()

    println("=== FUNDING HISTORY BACKFILL ===")
    println("Since: $since. Output: $outputPath")
    println()

    // The universe comes from the public instruments endpoint, NOT the signed Advanced Trade client.
    // Advanced Trade lists only what is tradeable today — 151 of the 264 perps that existed over the
    // past year — so building the universe from it drops every contract that was delisted during the
    // window. Those 113 have funding history ending at scattered dates inside the study period and are
    // exactly the population a carry study must not be blind to.
    val catalogue = publicClient.perpetualInstruments()
    val requested = System.getenv("INSTRUMENTS")?.ifBlank { null }?.split(",")?.map { it.trim() }?.toSet()
    val instruments =
        catalogue.map { it.symbol }
            .filter { requested == null || it in requested }
            .sorted()
            .take(maxProducts)
    val delisted = catalogue.count { it.isDelisted }
    println("  ${instruments.size} instruments to fetch (catalogue: ${catalogue.size}, $delisted delisted)")

    val output = File(outputPath)
    output.parentFile?.mkdirs()
    val append = System.getenv("APPEND").toBoolean()
    if (append) {
        println("  Appending to existing output.")
    } else {
        output.writeText("")
    }

    var totalPoints = 0
    var covered = 0
    instruments.forEachIndexed { index, instrument ->
        val points =
            runCatching { publicClient.fundingHistory(instrument, notBefore = since) }
                .getOrElse { error ->
                    println("  %-22s FAILED: %s".format(instrument, error.message))
                    return@forEachIndexed
                }
        if (points.isEmpty()) {
            println("  %-22s no history in window".format(instrument))
            return@forEachIndexed
        }
        output.appendText(
            points.joinToString(separator = "\n", postfix = "\n") { point ->
                """{"instrument":"${point.instrument}","eventTime":"${point.eventTime}",""" +
                    """"fundingRate":${point.fundingRate},"markPrice":${point.markPrice}}"""
            },
        )
        totalPoints += points.size
        covered++
        println(
            "  [%3d/%3d] %-22s %5d points  %s -> %s".format(
                index + 1,
                instruments.size,
                instrument,
                points.size,
                points.first().eventTime.toString().take(DATE_CHARS),
                points.last().eventTime.toString().take(DATE_CHARS),
            ),
        )
    }

    println()
    println("  %d instruments with history, %,d points written to %s".format(covered, totalPoints, outputPath))
    println("  Each point carries funding AND mark price, so carry and drift share one source.")
}

private const val DEFAULT_LOOKBACK_DAYS = 365L
private const val DEFAULT_OUTPUT = "build/research/funding-history.jsonl"
private const val DATE_CHARS = 16
