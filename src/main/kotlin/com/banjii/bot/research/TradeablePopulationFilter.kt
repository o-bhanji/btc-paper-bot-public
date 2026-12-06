package com.banjii.bot.research

import java.time.Instant

/**
 * Excludes candidates that could never have become trades.
 *
 * The system holds at most one position per symbol: a same-direction entry is hard-skipped by
 * `shouldSkipNormalEntryForSameDirectionPosition`, and an opposite-direction signal becomes a
 * `LIFECYCLE_CLOSE` rather than a new entry. So any candidate raised while a position was already
 * open on that symbol was never actionable, whatever the entry gate decided about it.
 *
 * Measured on 2026-08-09, **17.3% of the distinct opportunities** used in every passed-vs-blocked
 * study were contaminated this way — 34.7% on ETH — silently diluting both sides of every
 * comparison. See `plans/research-method-invalidation-v1.md`.
 *
 * Deliberately reports what it dropped rather than only what it kept: a filter that silently
 * shrinks a population is how the original defect went unnoticed.
 */
object TradeablePopulationFilter {
    /** @property closedAt null means still open, so everything after [openedAt] is contaminated. */
    data class PositionInterval(
        val symbol: String,
        val openedAt: Instant,
        val closedAt: Instant?,
    ) {
        fun covers(instant: Instant): Boolean {
            if (instant.isBefore(openedAt)) return false
            return closedAt?.let { instant.isBefore(it) } ?: true
        }
    }

    data class Result<T>(
        val tradeable: List<T>,
        val excluded: List<T>,
        val excludedBySymbol: Map<String, Int>,
        val totalBySymbol: Map<String, Int>,
    ) {
        val contaminationPercent: Double
            get() {
                val total = tradeable.size + excluded.size
                return if (total == 0) 0.0 else PERCENT * excluded.size / total
            }

        fun describe(): String =
            buildString {
                append(
                    "tradeable %d, excluded %d (%.1f%% contaminated)".format(
                        tradeable.size,
                        excluded.size,
                        contaminationPercent,
                    ),
                )
                totalBySymbol.keys.sorted().forEach { symbol ->
                    val total = totalBySymbol.getValue(symbol)
                    val dropped = excludedBySymbol[symbol] ?: 0
                    append(
                        "\n  %-10s %4d of %4d dropped (%.1f%%)".format(
                            symbol,
                            dropped,
                            total,
                            if (total == 0) 0.0 else PERCENT * dropped / total,
                        ),
                    )
                }
            }
    }

    /**
     * @param symbolOf and [timeOf] keep this usable for any candidate type — shadow rows, decision
     *   records, or a test double — without this module depending on any of them.
     */
    fun <T> filter(
        candidates: List<T>,
        positions: List<PositionInterval>,
        symbolOf: (T) -> String,
        timeOf: (T) -> Instant,
    ): Result<T> {
        val bySymbol = positions.groupBy { it.symbol }.mapValues { (_, v) -> v.sortedBy { it.openedAt } }
        val tradeable = mutableListOf<T>()
        val excluded = mutableListOf<T>()
        val excludedBySymbol = mutableMapOf<String, Int>()
        val totalBySymbol = mutableMapOf<String, Int>()

        candidates.forEach { candidate ->
            val symbol = symbolOf(candidate)
            totalBySymbol[symbol] = (totalBySymbol[symbol] ?: 0) + 1
            val open = bySymbol[symbol]?.any { it.covers(timeOf(candidate)) } ?: false
            if (open) {
                excluded += candidate
                excludedBySymbol[symbol] = (excludedBySymbol[symbol] ?: 0) + 1
            } else {
                tradeable += candidate
            }
        }

        return Result(
            tradeable = tradeable,
            excluded = excluded,
            excludedBySymbol = excludedBySymbol,
            totalBySymbol = totalBySymbol,
        )
    }

    private const val PERCENT = 100.0
}
