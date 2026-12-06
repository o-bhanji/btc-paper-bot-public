package com.banjii.bot

import com.banjii.bot.research.FundingHistoryFile
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.BatchWriteItemRequest
import software.amazon.awssdk.services.dynamodb.model.PutRequest
import software.amazon.awssdk.services.dynamodb.model.WriteRequest
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Loads the backfilled funding history into the perp funding universe table.
 *
 * The backfill writes a file because a million rows through DynamoDB buys nothing for analysis — every
 * consumer wants the whole series in memory. But the file lives under `build/`, which `gradlew clean`
 * deletes without warning, and it took an hour to download. The table is durable storage, not an
 * analysis path.
 *
 * **Two reconciliations with the live collector:**
 *
 * 1. **Product id.** The collector keys on the Advanced Trade id (`BTC-PERP-INTX`); the backfill uses
 *    the International id (`BTC-PERP`). The suffix is added here so one asset has one key format.
 * 2. **Cutoff.** Rows at or after the collector's earliest hour are skipped. Collector rows carry open
 *    interest and index price that this data does not have, and `BatchWriteItem` cannot express a
 *    condition, so an overlapping write would silently destroy the richer row.
 *
 * Backfilled rows are tagged `source=BACKFILL` so a partial row is never mistaken for a collector row.
 *
 * Usage:
 *   CUTOFF_HOUR=2026-08-15T09 ./gradlew runResearchFundingHistoryTableLoad
 *   DRY_RUN=true ./gradlew runResearchFundingHistoryTableLoad
 */
fun main() {
    val file = File(System.getenv("FUNDING_FILE")?.ifBlank { null } ?: LOAD_INPUT)
    val cutoff = System.getenv("CUTOFF_HOUR")?.ifBlank { null } ?: DEFAULT_CUTOFF
    val dryRun = System.getenv("DRY_RUN").toBoolean()
    val tableName = System.getenv("PFU_TABLE")?.ifBlank { null } ?: LOAD_TABLE

    println("=== FUNDING HISTORY -> TABLE ===")
    println("  file $file, table $tableName, cutoff hour $cutoff, dryRun=$dryRun")

    val series = FundingHistoryFile.load(file)
    if (series.isEmpty()) {
        println("  No data at $file.")
        return
    }

    val items =
        series.flatMap { (instrument, history) ->
            history.times.indices.mapNotNull { index ->
                val hourBucket = history.times[index].toString().take(HOUR_BUCKET_CHARS)
                if (hourBucket >= cutoff) return@mapNotNull null
                itemOf(instrument, hourBucket, history.times[index].toString(), history.rates[index], history.marks[index])
            }
        }
    println("  ${series.size} instruments, ${items.size} rows below the cutoff")
    if (dryRun || items.isEmpty()) {
        println("  Dry run — nothing written.")
        return
    }

    val client = DynamoDbClient.create()
    val written = AtomicInteger()
    val failed = AtomicInteger()
    val pool = Executors.newFixedThreadPool(WRITER_THREADS)
    items.chunked(BATCH_SIZE).forEach { batch ->
        pool.submit {
            runCatching { writeBatch(client, tableName, batch) }
                .onSuccess {
                    val done = written.addAndGet(batch.size)
                    if (done % PROGRESS_EVERY < BATCH_SIZE) println("    %,d written".format(done))
                }.onFailure { failed.addAndGet(batch.size) }
        }
    }
    pool.shutdown()
    pool.awaitTermination(TERMINATION_MINUTES, TimeUnit.MINUTES)
    println()
    println("  written %,d, failed %,d".format(written.get(), failed.get()))
}

private fun itemOf(
    instrument: String,
    hourBucket: String,
    capturedAt: String,
    rate: Double,
    mark: Double,
): Map<String, AttributeValue> =
    mapOf(
        "hourBucket" to AttributeValue.builder().s(hourBucket).build(),
        "productId" to AttributeValue.builder().s("$instrument$INTX_TAIL").build(),
        "capturedAt" to AttributeValue.builder().s(capturedAt).build(),
        "fundingRatePercentPerHour" to AttributeValue.builder().n((rate * PERCENT_SCALE).toString()).build(),
        "rawFundingRate" to AttributeValue.builder().s(rate.toString()).build(),
        "markPrice" to AttributeValue.builder().n(mark.toString()).build(),
        "source" to AttributeValue.builder().s("BACKFILL").build(),
    )

/** Retries the venue's unprocessed items, which a throttled batch returns rather than failing. */
private fun writeBatch(
    client: DynamoDbClient,
    tableName: String,
    batch: List<Map<String, AttributeValue>>,
) {
    var pending =
        batch.map { WriteRequest.builder().putRequest(PutRequest.builder().item(it).build()).build() }
    var attempt = 0
    while (pending.isNotEmpty() && attempt < MAX_ATTEMPTS) {
        val response =
            client.batchWriteItem(
                BatchWriteItemRequest.builder().requestItems(mapOf(tableName to pending)).build(),
            )
        pending = response.unprocessedItems()[tableName].orEmpty()
        if (pending.isNotEmpty()) {
            attempt++
            Thread.sleep(BACKOFF_MILLIS * attempt)
        }
    }
    check(pending.isEmpty()) { "batch still unprocessed after $MAX_ATTEMPTS attempts" }
}

private const val LOAD_INPUT = "build/research/funding-history.jsonl"
private const val LOAD_TABLE = "paper-bot-perp-funding-universe"
private const val DEFAULT_CUTOFF = "2026-08-15T09"
private const val HOUR_BUCKET_CHARS = 13
private const val INTX_TAIL = "-INTX"
private const val PERCENT_SCALE = 100.0
private const val BATCH_SIZE = 25
private const val WRITER_THREADS = 16
private const val PROGRESS_EVERY = 100_000
private const val MAX_ATTEMPTS = 6
private const val BACKOFF_MILLIS = 120L
private const val TERMINATION_MINUTES = 90L
