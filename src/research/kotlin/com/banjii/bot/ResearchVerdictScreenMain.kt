package com.banjii.bot

import com.banjii.bot.research.MarketNeutralOutcome
import com.banjii.bot.research.OutcomeStatistics
import com.banjii.bot.research.PriceSeries
import com.banjii.bot.research.PriceSeriesBenchmark
import com.banjii.bot.research.TradeablePopulationFilter
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.io.File
import java.time.Duration
import java.time.Instant

/** Account-specific historical notes omitted from the public source. */
object ResearchVerdictScreenMain {
    data class CandidateRow(
        val symbol: String,
        val side: String,
        val timestamp: Long,
        val bias: String,
        val verdict: String,
    ) {
        val at: Instant get() = Instant.ofEpochSecond(timestamp)
    }

    data class PositionRow(val symbol: String, val openedAt: Long, val closedAt: Long?)

    data class Input(
        val candidates: List<CandidateRow>,
        val positions: List<PositionRow>,
        val series: Map<String, PriceSeries>,
    )

    @JvmStatic
    fun main(args: Array<String>) {
        val path = System.getenv("BIAS_INPUT") ?: args.firstOrNull()
        require(!path.isNullOrBlank()) { "Set BIAS_INPUT to the prepared candidate JSON" }
        val input: Input = jacksonObjectMapper().readValue(File(path))
        val benchmark = PriceSeriesBenchmark(input.series, roundTripCostPercent)
        val tradeable = filterTradeable(input)

        println("=== DOES THE V3 VERDICT KEEP BETTER CANDIDATES THAN IT DISCARDS? ===")
        println("Market-neutral, tradeable population, fees charged. Signal quality, not P&L.")
        println("Prediction fixed before running: kept minus discarded is positive.")
        println()

        listOf("WOULD_BUY", "WOULD_SELL").forEach { side ->
            val rows = tradeable.filter { it.side == side }
            println("--- $side, n=${rows.size} ---")
            printVerdicts(rows, benchmark)
            println()
            printComparisons(rows, benchmark)
            println()
        }
    }

    private fun filterTradeable(input: Input): List<CandidateRow> {
        val positions =
            input.positions.map {
                TradeablePopulationFilter.PositionInterval(
                    symbol = it.symbol,
                    openedAt = Instant.ofEpochSecond(it.openedAt),
                    closedAt = it.closedAt?.let(Instant::ofEpochSecond),
                )
            }
        return TradeablePopulationFilter.filter(
            candidates = input.candidates,
            positions = positions,
            symbolOf = { it.symbol },
            timeOf = { it.at },
        ).tradeable
    }

    private fun printVerdicts(
        rows: List<CandidateRow>,
        benchmark: PriceSeriesBenchmark,
    ) {
        println(
            "  %-32s %5s %s".format(
                "verdict",
                "n",
                HORIZON_MINUTES.joinToString("") { "%20s".format("${it}min") },
            ),
        )
        rows.map { it.verdict }.distinct().sortedBy { it }.forEach { verdict ->
            val bucket = rows.filter { it.verdict == verdict }
            val cells =
                HORIZON_MINUTES.joinToString("") { minutes ->
                    OutcomeStatistics.summarise(outcomes(bucket, benchmark, minutes))
                        ?.let { "  %+8.3f%% (t%+5.2f)".format(it.mean, it.tStatistic) }
                        ?: "%20s".format("-")
                }
            println("  %-32s %5d %s".format(verdict, bucket.size, cells))
        }
    }

    /** The decision the gate makes: what it kept against each thing it threw away. */
    private fun printComparisons(
        rows: List<CandidateRow>,
        benchmark: PriceSeriesBenchmark,
    ) {
        val kept = rows.filter { it.verdict == KEPT_VERDICT }
        if (kept.isEmpty()) {
            println("  no $KEPT_VERDICT candidates on this side")
            return
        }
        rows.map { it.verdict }.distinct().filter { it != KEPT_VERDICT }.sorted().forEach { discarded ->
            val bucket = rows.filter { it.verdict == discarded }
            HORIZON_MINUTES.forEach { minutes ->
                OutcomeStatistics.compare(outcomes(kept, benchmark, minutes), outcomes(bucket, benchmark, minutes))
                    ?.let { println("  " + it.describe("kept minus $discarded @${minutes}min")) }
            }
        }
    }

    private fun outcomes(
        candidates: List<CandidateRow>,
        benchmark: PriceSeriesBenchmark,
        horizonMinutes: Long,
    ): List<Double> {
        val observations =
            candidates.mapNotNull { candidate ->
                val end = candidate.at.plus(Duration.ofMinutes(horizonMinutes))
                benchmark.moveOver(candidate.symbol, candidate.at, end, candidate.side)?.let { own ->
                    MarketNeutralOutcome.Observation(
                        item = candidate,
                        symbol = candidate.symbol,
                        windowStart = candidate.at,
                        windowEnd = end,
                        side = candidate.side,
                        rawOutcome = own,
                    )
                }
            }
        return MarketNeutralOutcome.neutralise(observations, benchmark).neutralised.map { it.neutralOutcome }
    }

    private const val KEPT_VERDICT = "TRADE_CLEAN"

    /** Below the 4h thinning applied upstream, so fixed-horizon windows never overlap. */
    private val HORIZON_MINUTES = listOf(60L, 120L, 240L)

    private val roundTripCostPercent: Double =
        System.getenv("ROUND_TRIP_COST_PERCENT")?.toDoubleOrNull() ?: MEASURED_ROUND_TRIP_COST_PERCENT

    private const val MEASURED_ROUND_TRIP_COST_PERCENT = 0.0598
}
