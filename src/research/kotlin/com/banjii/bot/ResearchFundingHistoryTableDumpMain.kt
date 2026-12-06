package com.banjii.bot

import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.ScanRequest
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dumps the perp funding universe table back out to the JSONL every carry study reads.
 *
 * The inverse of `runResearchFundingHistoryTableLoad`, and the half that was missing:
 * `DynamoDbPerpFundingUniverseRepository` only ever had `save`. Data went into the table and nothing
 * could read it back, so the analysis path stayed the file under `build/` — which `gradlew clean`
 * deletes, and which costs over an hour to re-download from the venue one page at a time.
 *
 * The table is the durable copy and holds **1.5M rows spanning a full year**, including the funding
 * history of contracts that have since been delisted. Re-downloading gets today's catalogue; this gets
 * what was actually observed, which is the difference between a survivor-biased study and an honest one.
 *
 * Two reconciliations, mirroring the loader:
 *
 * 1. **Product id.** The table keys on the Advanced Trade id (`BTC-PERP-INTX`); every study speaks the
 *    International id (`BTC-PERP`). The suffix is stripped here so one asset has one key format.
 * 2. **Event time.** Taken from `hourBucket`, never `capturedAt`. For collector rows `capturedAt` is the
 *    moment of the database write — 40 minutes past the hour in current data — while `hourBucket` is the
 *    settlement hour the rate actually belongs to.
 *
 * Read-only against DynamoDB. Writes one local file and touches nothing else.
 *
 * Usage:
 *   ./gradlew runResearchFundingHistoryTableDump
 *   OUTPUT=build/research/funding-history.jsonl SEGMENTS=8 ./gradlew runResearchFundingHistoryTableDump
 */
fun main() {
    val outputPath = System.getenv("OUTPUT")?.ifBlank { null } ?: DUMP_OUTPUT
    val tableName = System.getenv("PFU_TABLE")?.ifBlank { null } ?: DUMP_TABLE
    val segments = System.getenv("SEGMENTS")?.toIntOrNull() ?: DEFAULT_SEGMENTS

    println("=== FUNDING UNIVERSE TABLE -> FILE ===")
    println("  table $tableName, $segments parallel segments, output $outputPath")

    val output = File(outputPath)
    output.parentFile?.mkdirs()
    output.writeText("")

    val client = DynamoDbClient.create()
    val written = AtomicInteger()
    val skipped = AtomicInteger()
    val lock = Any()
    val pool = Executors.newFixedThreadPool(segments)

    (0 until segments).forEach { segment ->
        pool.submit {
            runCatching { dumpSegment(client, tableName, segment, segments, output, lock, written, skipped) }
                .onFailure { println("  segment $segment FAILED: ${it.message}") }
        }
    }
    pool.shutdown()
    pool.awaitTermination(TIMEOUT_MINUTES, TimeUnit.MINUTES)

    println()
    println("  %,d rows written, %,d skipped for missing funding or mark".format(written.get(), skipped.get()))
    println("  Studies read this with FundingHistoryFile.load — no further conversion needed.")
}

@Suppress("LongParameterList")
private fun dumpSegment(
    client: DynamoDbClient,
    tableName: String,
    segment: Int,
    segments: Int,
    output: File,
    lock: Any,
    written: AtomicInteger,
    skipped: AtomicInteger,
) {
    var startKey: Map<String, AttributeValue>? = null
    do {
        val request =
            ScanRequest.builder()
                .tableName(tableName)
                .segment(segment)
                .totalSegments(segments)
                // Only the four fields a funding study reads. Open interest and index price are richer
                // but no consumer wants them, and paying to scan them would double the bytes moved.
                .projectionExpression("productId, hourBucket, rawFundingRate, markPrice")
                .apply { startKey?.let { exclusiveStartKey(it) } }
                .build()
        val response = client.scan(request)

        val lines = StringBuilder()
        var kept = 0
        response.items().forEach { item ->
            val line = item.toJsonLine()
            if (line == null) {
                skipped.incrementAndGet()
            } else {
                lines.append(line).append('\n')
                kept++
            }
        }
        if (kept > 0) {
            // Whole batches under one lock: partial lines from interleaved appends would be unparseable.
            synchronized(lock) { output.appendText(lines.toString()) }
            val total = written.addAndGet(kept)
            if (total % PROGRESS_EVERY < kept) println("  %,d rows...".format(total))
        }
        startKey = response.lastEvaluatedKey().takeIf { it.isNotEmpty() }
    } while (startKey != null)
}

/** The exact shape `runResearchFundingHistoryBackfill` writes, so downstream readers are unchanged. */
private fun Map<String, AttributeValue>.toJsonLine(): String? {
    val product = this["productId"]?.s()?.removeSuffix(INTX_SUFFIX) ?: return null
    val hour = this["hourBucket"]?.s() ?: return null
    val rate = this["rawFundingRate"]?.s()?.toDoubleOrNull() ?: return null
    val mark = this["markPrice"]?.n()?.toDoubleOrNull() ?: return null
    return """{"instrument":"$product","eventTime":"$hour:00:00Z",""" +
        """"fundingRate":$rate,"markPrice":$mark}"""
}

private const val DUMP_OUTPUT = "build/research/funding-history.jsonl"
private const val DUMP_TABLE = "paper-bot-perp-funding-universe"
private const val INTX_SUFFIX = "-INTX"
private const val DEFAULT_SEGMENTS = 8
private const val TIMEOUT_MINUTES = 30L
private const val PROGRESS_EVERY = 100_000
