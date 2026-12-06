package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import java.io.File

/**
 * Downloads daily traded notional per perpetual, so liquidity can be measured **as it was**, not as it
 * is today.
 *
 * The carry study's one declared weakness was that the only universe-wide liquidity measure available
 * was open interest observed today, which selects instruments partly for having survived and grown.
 * This endpoint removes that for the recent window: it is public, it reports notional per instrument
 * per day, and it covers delisted contracts too.
 *
 * **It retains roughly 91 days and no more.** `time_from` and `result_offset` were both tested and
 * neither reaches further back, so this cannot screen the full year — it makes the last quarter
 * look-ahead-free and leaves the rest on the static proxy.
 *
 * Output is JSONL: `{"instrument":"BTC-PERP","day":"2026-08-15T00:00:00Z","notional":265340520.28}`
 *
 * Usage:
 *   ./gradlew runResearchDailyVolumeBackfill
 */
fun main() {
    val outputPath = System.getenv("OUTPUT")?.ifBlank { null } ?: DEFAULT_VOLUME_OUTPUT
    val client = CoinbaseInternationalPublicClient()

    println("=== DAILY VOLUME BACKFILL ===")
    val catalogue = client.perpetualInstruments()
    println("  ${catalogue.size} perps in catalogue (${catalogue.count { it.isDelisted }} delisted)")

    val volumes = client.dailyVolumes(catalogue.map { it.symbol })
    if (volumes.isEmpty()) {
        println("  No volume returned.")
        return
    }

    val output = File(outputPath)
    output.parentFile?.mkdirs()
    output.writeText(
        volumes.joinToString(separator = "\n", postfix = "\n") { volume ->
            """{"instrument":"${volume.instrument}","day":"${volume.day}","notional":${volume.notional}}"""
        },
    )

    val days = volumes.map { it.day }.distinct().sorted()
    println(
        "  %,d rows, %d instruments, %d days: %s -> %s".format(
            volumes.size,
            volumes.map { it.instrument }.distinct().size,
            days.size,
            days.first(),
            days.last(),
        ),
    )
    println("  Written to $outputPath")
}

private const val DEFAULT_VOLUME_OUTPUT = "build/research/daily-volume.jsonl"
