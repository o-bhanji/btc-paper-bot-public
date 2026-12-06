package com.banjii.bot

import com.banjii.bot.model.PositionOutcome
import com.banjii.bot.persistence.DynamoDbPositionOutcomeRepository

/**
 * How much of a favourable move each position gave back before it closed.
 *
 * The question behind a live config decision: the pre-TP1 profit lock is switched off for
 * RANGE_BEARISH_DRIFT shorts, the archetype that does most of the trading, and nothing in the stored
 * data said whether that costs anything. The guardian tracked the peak of every position and then
 * overwrote it on the next trade.
 *
 * **This report describes. It does not decide.** Turning a giveback figure into a config change
 * needs its own pre-registered prediction and kill condition — see
 * `plans/position-giveback-measurement-v1.md`. Reading a number here and acting on it directly is
 * the error that made a year of earlier studies uninterpretable.
 *
 * Usage: ./gradlew runPositionGiveback
 */
fun main() {
    val outcomes = DynamoDbPositionOutcomeRepository().findAll()

    println("=== POSITION GIVEBACK ===")
    println()
    if (outcomes.isEmpty()) {
        println("No closed positions recorded yet. The guardian writes one row per position when it")
        println("first sees it flat, so the first appears after the next trade closes.")
        return
    }

    println("--- every position ---")
    println(
        "  %-8s %-6s %-20s %9s %9s %9s %7s %-12s".format(
            "symbol",
            "side",
            "closed",
            "peak%",
            "stop%",
            "give%",
            "updates",
            "source",
        ),
    )
    outcomes.forEach { outcome ->
        println(
            "  %-8s %-6s %-20s %9s %9s %9s %7d %-12s".format(
                outcome.symbol,
                outcome.side,
                outcome.closedAt.take(TIMESTAMP_WIDTH),
                pct(outcome.favorableExcursionPercent),
                pct(outcome.stopPercentFromEntry),
                pct(outcome.givebackPercent),
                outcome.stopUpdateCount,
                outcome.source,
            ),
        )
    }

    val backfilled = outcomes.count { it.source == PositionOutcome.SOURCE_LOG_BACKFILL }
    if (backfilled > 0) {
        println()
        println("  $backfilled of ${outcomes.size} rows were reconstructed from CloudWatch tick logs rather")
        println("  than recorded live. The peak comes from the same ticks the guardian was writing at")
        println("  the time, so it is no weaker — but a position the guardian never adopted has no stop")
        println("  to recover, and those rows show no giveback at all rather than a small one.")
    }

    summarise("by asset", outcomes.groupBy { it.symbol })
    summarise("by side", outcomes.groupBy { it.side })

    val neverTrailed = outcomes.count { it.stopUpdateCount == 0 }
    println()
    println("--- did the guardian act? ---")
    println("  positions                 %d".format(outcomes.size))
    println("  never trailed at all      %d".format(neverTrailed))
    println("  trailed at least once     %d".format(outcomes.size - neverTrailed))
    println()
    println("  'peak%' is the furthest the trade ever went our way. 'stop%' is where the stop")
    println("  finished. 'give%' is the difference — what the position reached and did not keep.")
    println("  Percentages are of entry price and signed so positive always means in our favour.")
    println()
    println("  Exit prices are NOT recorded here: the guardian ticks once a minute and sees a mark,")
    println("  not a fill. Nothing in this report is a euro figure, and none of it is realised P&L.")
    println("  For money, use ./gradlew runEquityCurve.")
}

/**
 * Prints medians per group, and refuses on groups too small to mean anything.
 *
 * A confident median on four positions is precisely how earlier work here produced findings that
 * did not survive. The threshold is arbitrary but the refusal is not.
 */
private fun summarise(
    title: String,
    groups: Map<String, List<PositionOutcome>>,
) {
    println()
    println("--- $title ---")
    println("  %-10s %5s %11s %11s %11s %9s".format("group", "n", "med peak%", "med stop%", "med give%", "trailed"))
    groups.entries.sortedBy { it.key }.forEach { (key, group) ->
        val trailed = group.count { it.stopUpdateCount > 0 }
        if (group.size < MIN_GROUP) {
            println("  %-10s %5d   too few to summarise (need %d)".format(key, group.size, MIN_GROUP))
            return@forEach
        }
        println(
            "  %-10s %5d %11s %11s %11s %9s".format(
                key,
                group.size,
                pct(median(group.mapNotNull { it.favorableExcursionPercent })),
                pct(median(group.mapNotNull { it.stopPercentFromEntry })),
                pct(median(group.mapNotNull { it.givebackPercent })),
                "$trailed/${group.size}",
            ),
        )
    }
}

private fun median(values: List<Double>): Double? {
    if (values.isEmpty()) return null
    val sorted = values.sorted()
    val middle = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2.0
}

private fun pct(value: Double?): String = value?.let { "%+.3f".format(it) } ?: "-"

private const val TIMESTAMP_WIDTH = 19

/**
 * Below this a median is noise dressed as a finding. Roughly 30 positions a month across four
 * assets, so a per-asset read is weeks away and a per-archetype one longer.
 */
private const val MIN_GROUP = 8
