package com.banjii.bot

import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.ScanRequest
import kotlin.math.sqrt

/**
 * Which parts of the decision layer are actually alive?
 *
 * Step 1 of `plans/decision-layer-v2.md`, and deliberately the first thing built. Four components were
 * dead for months — the regime detector reporting RANGE on 97.1% of cycles, a trend term structurally
 * zero on 99.19%, 35% of the scoring weight pinned constant, and a gate rejecting 97% of what reached it.
 * Every one of those is a **distribution**, visible in an afternoon to anyone who looked. Nobody looked,
 * because there was nothing that looked.
 *
 * So this asks nothing clever and assumes nothing about which fields matter. It reads every attribute the
 * venue-side shadow record carries and reports, per attribute, how often it is present and how much it
 * varies. A field that is always absent, or always the same value, cannot be influencing a decision
 * whatever the code around it suggests.
 *
 * The input is `paper-bot-entry-confidence-shadow-events`: ~22k rows, one per decision cycle, carrying
 * the full scoring breakdown across every generation of the scorer. It has been written since the shadow
 * recorder was added and **never read** — the repository has a `save` and no query at all.
 *
 * Read-only. Scans, does not write.
 *
 * Usage: ./gradlew runResearchDecisionLiveness
 */
fun main() {
    val table = System.getenv(LV_TABLE_ENV)?.ifBlank { null } ?: LV_TABLE
    val limit = System.getenv(LV_LIMIT_ENV)?.toIntOrNull()

    println("=== DECISION LAYER — COMPONENT LIVENESS ===")
    println("Table: $table${limit?.let { "  (sampling $it rows)" } ?: ""}")
    println()

    val rows = scanAll(table, limit)
    if (rows.isEmpty()) {
        println("  BLOCKED: no rows read.")
        return
    }
    println("  ${rows.size} decision records")
    println()

    val stats = summarise(rows)
    report(stats, rows.size)
}

private fun scanAll(
    table: String,
    limit: Int?,
): List<Map<String, AttributeValue>> {
    val client = DynamoDbClient.create()
    val collected = mutableListOf<Map<String, AttributeValue>>()
    var startKey: Map<String, AttributeValue>? = null
    do {
        val request =
            ScanRequest.builder().tableName(table)
                .apply { startKey?.let { exclusiveStartKey(it) } }
                .build()
        val response = runCatching { client.scan(request) }.getOrNull() ?: break
        collected += response.items()
        startKey = response.lastEvaluatedKey()?.takeIf { it.isNotEmpty() }
        if (limit != null && collected.size >= limit) return collected.take(limit)
    } while (startKey != null)
    return collected
}

/** What one attribute did across every record: how often it appeared, and how much it moved. */
private class FieldStat(val name: String) {
    var present = 0

    // Counts, not a set: the mode's share is the whole point, and a set of distinct values throws away
    // exactly the number that says whether a field is pinned.
    private val counts = mutableMapOf<String, Int>()
    private val numbers = mutableListOf<Double>()
    private var overflowed = false

    fun observe(value: AttributeValue) {
        present++
        val rendered = render(value)
        if (counts.size < LV_DISTINCT_CAP || rendered in counts) {
            counts[rendered] = (counts[rendered] ?: 0) + 1
        } else {
            overflowed = true
        }
        value.n()?.toDoubleOrNull()?.let { numbers += it }
    }

    val distinctCount: Int get() = if (overflowed) LV_DISTINCT_CAP else counts.size
    val isNumeric: Boolean get() = numbers.isNotEmpty()
    val mean: Double get() = if (numbers.isEmpty()) 0.0 else numbers.average()

    val stdDev: Double
        get() {
            if (numbers.size < 2) return 0.0
            val m = mean
            return sqrt(numbers.sumOf { (it - m) * (it - m) } / numbers.size)
        }

    /** The single most common value and the share of records holding it. */
    fun modeShare(): Pair<String, Double> {
        val top = counts.maxByOrNull { it.value } ?: return "-" to 0.0
        return top.key to (if (present > 0) top.value.toDouble() / present else 0.0)
    }

    private fun render(value: AttributeValue): String =
        value.s() ?: value.n() ?: value.bool()?.toString() ?: value.l()?.size?.let { "list[$it]" } ?: "?"
}

private fun summarise(rows: List<Map<String, AttributeValue>>): List<FieldStat> {
    val stats = linkedMapOf<String, FieldStat>()
    rows.forEach { row ->
        row.forEach { (name, value) ->
            stats.getOrPut(name) { FieldStat(name) }.observe(value)
        }
    }
    return stats.values.sortedBy { it.name }
}

/**
 * Three verdicts, and only the first two are safe to act on.
 *
 * ALWAYS ABSENT and CONSTANT are structural: whatever the surrounding code does, a value that never
 * changes cannot be moving a decision. NEAR-CONSTANT is a warning rather than a finding — a field
 * legitimately can sit at one value most of the time and still matter when it moves.
 */
private fun classify(
    stat: FieldStat,
    total: Int,
): String {
    val fill = stat.present.toDouble() / total
    val (_, share) = stat.modeShare()
    return when {
        stat.present == 0 -> "ALWAYS ABSENT"
        stat.distinctCount <= 1 -> "CONSTANT — dead"
        stat.isNumeric && stat.stdDev == 0.0 -> "CONSTANT — dead"
        fill < LV_SPARSE_FILL -> "SPARSE (${fmtPct(fill)} filled)"
        share >= LV_NEAR_CONSTANT -> "NEAR-CONSTANT (${fmtPct(share)} one value)"
        else -> "live"
    }
}

private fun report(
    stats: List<FieldStat>,
    total: Int,
) {
    val verdicts = stats.map { it to classify(it, total) }
    val dead = verdicts.filter { it.second.startsWith("CONSTANT") || it.second == "ALWAYS ABSENT" }
    val nearDead = verdicts.filter { it.second.startsWith("NEAR-CONSTANT") || it.second.startsWith("SPARSE") }
    val live = verdicts.filter { it.second == "live" }

    println("  ${stats.size} attributes: ${live.size} live, ${nearDead.size} near-dead, ${dead.size} dead")
    println()

    listOf("DEAD — cannot be influencing anything" to dead, "NEAR-DEAD — worth questioning" to nearDead)
        .forEach { (title, group) ->
            if (group.isEmpty()) return@forEach
            println("  $title")
            group.sortedBy { it.first.name }.forEach { (stat, verdict) ->
                val (mode, share) = stat.modeShare()
                val line = "      %-52s %-30s mode %s (%s)"
                println(line.format(stat.name, verdict, mode.take(LV_VALUE_WIDTH), fmtPct(share)))
            }
            println()
        }

    println("  LIVE — varies, so it can matter")
    live.sortedByDescending { it.first.stdDev }.forEach { (stat, _) ->
        val (mode, share) = stat.modeShare()
        val line = "      %-52s fill %5s  distinct %4d  mode %s (%s)"
        println(
            line.format(
                stat.name,
                fmtPct(stat.present.toDouble() / total),
                stat.distinctCount,
                mode.take(LV_VALUE_WIDTH),
                fmtPct(share),
            ),
        )
    }
}

private fun fmt(v: Double) = if (v == v.toLong().toDouble()) v.toLong().toString() else "%.4f".format(v)

private fun fmtPct(v: Double) = "%.1f%%".format(v * LV_PCT)

private const val LV_TABLE = "paper-bot-entry-confidence-shadow-events"
private const val LV_TABLE_ENV = "LIVENESS_TABLE"
private const val LV_LIMIT_ENV = "LIVENESS_LIMIT"
private const val LV_PCT = 100.0
private const val LV_DISTINCT_CAP = 200
private const val LV_VALUE_WIDTH = 22

/** A field present on under a tenth of records is reported separately rather than judged as live. */
private const val LV_SPARSE_FILL = 0.10

/** One value on 95% of records: not proof of death, but the shape every known defect had. */
private const val LV_NEAR_CONSTANT = 0.95
