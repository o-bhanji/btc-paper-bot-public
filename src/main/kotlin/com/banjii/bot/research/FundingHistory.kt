package com.banjii.bot.research

import java.io.File
import java.time.Instant

/** One instrument's hourly funding and mark price, ordered oldest first. */
class FundingHistory(
    val instrument: String,
    val times: List<Instant>,
    val rates: List<Double>,
    val marks: List<Double>,
) {
    val hours: Int get() = rates.size
}

/**
 * Reads the JSONL written by `runResearchFundingHistoryBackfill`.
 *
 * Shared rather than copied a third time. The rows are written by our own backfill with no nesting or
 * escaping, so substring extraction is both sufficient and considerably faster than a document parser
 * over 1.5 million lines.
 */
object FundingHistoryFile {
    fun load(file: File): Map<String, FundingHistory> {
        if (!file.exists()) return emptyMap()
        val raw = HashMap<String, MutableList<Triple<Instant, Double, Double>>>()
        file.forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            val instrument = line.text("instrument") ?: return@forEachLine
            val eventTime = line.text("eventTime")?.let(Instant::parse) ?: return@forEachLine
            val rate = line.decimal("fundingRate") ?: return@forEachLine
            val mark = line.decimal("markPrice") ?: return@forEachLine
            raw.getOrPut(instrument) { mutableListOf() } += Triple(eventTime, rate, mark)
        }
        return raw.mapValues { (instrument, rows) ->
            val sorted = rows.sortedBy { it.first }
            FundingHistory(instrument, sorted.map { it.first }, sorted.map { it.second }, sorted.map { it.third })
        }
    }

    private fun String.text(name: String): String? {
        val marker = "\"$name\":\""
        val start = indexOf(marker).takeIf { it >= 0 }?.plus(marker.length) ?: return null
        val end = indexOf('"', start).takeIf { it >= 0 } ?: return null
        return substring(start, end)
    }

    private fun String.decimal(name: String): Double? {
        val marker = "\"$name\":"
        val start = indexOf(marker).takeIf { it >= 0 }?.plus(marker.length) ?: return null
        var end = start
        while (end < length && this[end] != ',' && this[end] != '}') end++
        return substring(start, end).trim().toDoubleOrNull()
    }
}
