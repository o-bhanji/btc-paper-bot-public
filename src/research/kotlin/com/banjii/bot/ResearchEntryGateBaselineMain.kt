package com.banjii.bot

import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.ScanRequest
import java.time.Instant
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * What would the bot have done with **no entry-confidence layer at all**?
 *
 * The number this system has never had. Four generations of scorer feed one boolean veto, and the
 * question "does the scoring help?" has been unanswerable because there was nothing to compare against.
 * This supplies the comparison: every risk-approved signal, traded, with no confidence gate.
 *
 * Three arms, from the same records:
 *
 * - **BASELINE** — every risk-approved signal. What deleting the whole stack would do.
 * - **ALLOWED** — the signals the gate let through. What the deployed system actually selects.
 * - **BLOCKED** — the signals it threw away, identified by `ENTRY_CONFIDENCE_V3_GATE_BLOCKED`.
 *
 * If ALLOWED does not beat BLOCKED, the largest filter in the system is discarding candidates no worse
 * than the ones it keeps. If neither beats zero after costs, the entry signal has no edge and no
 * arrangement of scorers on top of it will create one.
 *
 * **Returns are signal-aligned**: a buy scores the forward move, a sell scores its negative, so both
 * sides read as "did the signal's direction pay". Observations are spaced a full horizon apart, because
 * overlapping windows inflated a t-statistic roughly fivefold in earlier work on this system.
 *
 * Read-only. Scans decisions, joins them to prices from the same records, reports.
 *
 * Usage: ./gradlew runResearchEntryGateBaseline
 */
fun main() {
    println("=== ENTRY GATE — BASELINE WITHOUT THE CONFIDENCE LAYER ===")
    println("Signal-aligned, one observation per horizon per symbol")
    println("Round-trip cost charged: ${"%.3f".format(GB_ROUND_TRIP)}% (maker entry, taker exit)")
    println()

    val rows = scanDecisions()
    if (rows.isEmpty()) {
        println("  BLOCKED: no decision records read.")
        return
    }
    val decisions = rows.mapNotNull { it.toDecision() }.sortedBy { it.at }
    println("  ${rows.size} records, ${decisions.size} usable")

    val prices = decisions.groupBy { it.symbol }.mapValues { (_, list) -> list.map { it.at to it.price } }
    val approved = decisions.filter { it.riskApproved && it.directional }
    println("  ${approved.size} risk-approved directional signals across ${prices.size} symbols")
    val blockedCount = approved.count { it.blockedByGate }
    val share = if (approved.isEmpty()) 0.0 else blockedCount.toDouble() / approved.size
    println("  $blockedCount of them blocked by the confidence apparatus (${"%.1f".format(share * GB_PCT)}%)")
    approved.filter { it.blockedByGate }.groupingBy { it.blockReason.orEmpty() }.eachCount()
        .toList().sortedByDescending { it.second }
        .forEach { (reason, count) -> println("      %-46s %5d".format(reason.take(46), count)) }
    println()

    GB_HORIZONS.forEach { horizon ->
        val observations = space(approved.mapNotNull { outcome(it, prices, horizon) }, horizon)
        println("  ===== HORIZON ${horizon}h =====")
        if (observations.size < GB_MIN_OBSERVATIONS) {
            println("      too few observations (${observations.size}) to report")
            println()
            return@forEach
        }
        report("BASELINE — every approved signal", observations)
        report("ALLOWED — what the gate kept", observations.filterNot { it.blocked })
        report("BLOCKED — what the gate discarded", observations.filter { it.blocked })
        compare(observations)
        println()
    }
}

private class Decision(
    val at: Instant,
    val symbol: String,
    val price: Double,
    val riskApproved: Boolean,
    val isBuy: Boolean,
    val directional: Boolean,
    val blockedByGate: Boolean,
    val blockReason: String?,
)

private class Outcome(
    val at: Instant,
    val symbol: String,
    val alignedPercent: Double,
    val blocked: Boolean,
)

private fun scanDecisions(): List<Map<String, AttributeValue>> {
    val client = DynamoDbClient.create()
    val collected = mutableListOf<Map<String, AttributeValue>>()
    var startKey: Map<String, AttributeValue>? = null
    do {
        val request =
            ScanRequest.builder().tableName(GB_TABLE)
                .apply { startKey?.let { exclusiveStartKey(it) } }
                .build()
        val response = runCatching { client.scan(request) }.getOrNull() ?: break
        collected += response.items()
        startKey = response.lastEvaluatedKey()?.takeIf { it.isNotEmpty() }
    } while (startKey != null)
    return collected
}

private fun Map<String, AttributeValue>.toDecision(): Decision? {
    val at = runCatching { Instant.parse(this["timestamp"]?.s()) }.getOrNull() ?: return null
    val price = this["latestPrice"]?.n()?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: return null
    val signal = this["tradeSignal"]?.s().orEmpty()
    return Decision(
        at = at,
        symbol = this["symbol"]?.s() ?: return null,
        price = price,
        riskApproved = this["riskApproved"]?.bool() ?: false,
        isBuy = signal == GB_BUY,
        directional = signal == GB_BUY || signal == GB_SELL,
        blockedByGate =
            this["futuresLifecycleExitReason"]?.s()?.let { reason ->
                GB_GATE_REASONS.any { reason.startsWith(it) }
            } ?: false,
        blockReason = this["futuresLifecycleExitReason"]?.s(),
    )
}

/**
 * The signal's own direction applied to the forward move, so buys and sells are comparable.
 *
 * The forward price comes from the decision records themselves — the bot stored `latestPrice` every
 * cycle, so the series is the system's own view of the market rather than a re-fetch that might not
 * match what it saw.
 */
private fun outcome(
    decision: Decision,
    prices: Map<String, List<Pair<Instant, Double>>>,
    horizonHours: Double,
): Outcome? {
    val series = prices[decision.symbol] ?: return null
    val target = decision.at.plusSeconds((horizonHours * GB_SECONDS_PER_HOUR).toLong())
    val later =
        series.firstOrNull { (at, _) -> !at.isBefore(target) }
            ?.takeIf { (at, _) -> at.isBefore(target.plusSeconds(GB_TOLERANCE_SECONDS)) }
            ?: return null
    val forward = (later.second - decision.price) / decision.price * GB_PCT
    return Outcome(decision.at, decision.symbol, if (decision.isBuy) forward else -forward, decision.blockedByGate)
}

/**
 * One observation per horizon **per symbol**, so no two share a forward window on the same asset.
 *
 * Spacing globally would have been wrong: BTC and XRP signals an hour apart do not share an outcome, and
 * thinning across symbols discarded roughly three quarters of the sample for no methodological gain.
 * Assets are correlated, so these are not fully independent either — that is a limit on the t-statistic,
 * not a reason to throw the observations away.
 */
private fun space(
    observations: List<Outcome>,
    horizonHours: Double,
): List<Outcome> =
    observations.groupBy { it.symbol }.values.flatMap { perSymbol ->
        val kept = mutableListOf<Outcome>()
        var cutoff = Instant.MIN
        perSymbol.sortedBy { it.at }.forEach { observation ->
            if (!observation.at.isBefore(cutoff)) {
                kept += observation
                cutoff = observation.at.plusSeconds((horizonHours * GB_SECONDS_PER_HOUR).toLong())
            }
        }
        kept
    }

private fun report(
    label: String,
    observations: List<Outcome>,
) {
    if (observations.size < 2) {
        println("  %-38s n=%d — too few to report".format(label, observations.size))
        return
    }
    val values = observations.map { it.alignedPercent }
    val mean = values.average()
    val variance = values.sumOf { (it - mean) * (it - mean) } / (values.size - 1)
    val standardError = sqrt(variance / values.size)
    val t = if (standardError > 0.0) mean / standardError else 0.0
    val net = mean - GB_ROUND_TRIP
    val win = values.count { it > 0.0 }.toDouble() / values.size
    val line = "  %-38s n=%4d  gross %+.4f%%  net %+.4f%%  t=%+5.2f  win %.1f%%"
    println(line.format(label, values.size, mean, net, t, win * GB_PCT))
}

/** The comparison the whole study exists for. */
private fun compare(observations: List<Outcome>) {
    val allowed = observations.filterNot { it.blocked }.map { it.alignedPercent }
    val blocked = observations.filter { it.blocked }.map { it.alignedPercent }
    if (allowed.size < 2 || blocked.size < 2) {
        println()
        println("  Not enough in both arms to compare.")
        return
    }
    val meanAllowed = allowed.average()
    val meanBlocked = blocked.average()
    val varianceOf = { values: List<Double> ->
        val m = values.average()
        values.sumOf { (it - m) * (it - m) } / (values.size - 1)
    }
    val standardError = sqrt(varianceOf(allowed) / allowed.size + varianceOf(blocked) / blocked.size)
    val difference = meanAllowed - meanBlocked
    val t = if (standardError > 0.0) difference / standardError else 0.0

    println()
    println("  DOES THE GATE KEEP BETTER TRADES THAN IT DISCARDS?")
    val summary = "      kept   %+.4f%%   discarded %+.4f%%   difference %+.4f%% (t=%+.2f)"
    println(summary.format(meanAllowed, meanBlocked, difference, t))
    println()
    val verdict =
        when {
            difference > 0.0 && abs(t) >= GB_SIGNIFICANT -> "      The gate helps, and the difference is significant."
            difference > 0.0 -> "      The gate leans helpful, but the difference is inside the noise."
            else -> "      The gate keeps candidates NO BETTER than the ones it discards. It is not selecting."
        }
    println(verdict)
}

private const val GB_TABLE = "paper-bot-decisions"

/**
 * Every reason the confidence apparatus rejected an entry.
 *
 * The first version matched only the V3 gate, so signals the archetype policy rejected landed in the
 * ALLOWED arm despite never trading — which measured one gate while quietly miscounting another.
 */
private val GB_GATE_REASONS =
    listOf(
        "ENTRY_CONFIDENCE_V3_GATE_BLOCKED",
        "ENTRY_CONFIDENCE_V2_GATE_BLOCKED",
        "ENTRY_ARCHETYPE_POLICY_BLOCKED",
    )
private const val GB_BUY = "WOULD_BUY"
private const val GB_SELL = "WOULD_SELL"
private const val GB_PCT = 100.0
private const val GB_SECONDS_PER_HOUR = 3_600L
private const val GB_MIN_OBSERVATIONS = 30

/**
 * Swept because mean reversion is a **fast** effect and 4h may simply be the wrong question.
 *
 * "Price fell to the bottom of its range, so it should bounce" claims to operate over minutes to a
 * couple of hours. By four hours the bounce can have happened and reversed, which would read as no edge
 * whether or not one exists. The reason is a mechanism, fixed before running, not a search for a
 * horizon that flatters the result — and every horizon is reported, not just the best.
 */
private val GB_HORIZONS = listOf(0.5, 1.0, 2.0, 4.0, 12.0)
private const val GB_TOLERANCE_SECONDS = 3_600L
private const val GB_SIGNIFICANT = 1.96

/** Measured: 0.015% maker entry plus 0.030% taker exit on perps at VIP 1. */
private const val GB_ROUND_TRIP = 0.045
