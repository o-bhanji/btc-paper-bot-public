package com.banjii.bot

import com.banjii.bot.research.MarketNeutralOutcome
import com.banjii.bot.research.OutcomeStatistics
import com.banjii.bot.research.PriceSeries
import com.banjii.bot.research.PriceSeriesBenchmark
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * Do the entries the bot already made get better if they are simply held longer?
 *
 * The median hold is 2.31 hours. Over that window typical movement is 0.87%, the round trip costs
 * 0.0598%, and every edge measured today has been near 0.04% — the cost is larger than the edge,
 * which is why fees consumed 46% of gross P&L.
 *
 * If prices move roughly randomly, noise grows with the square root of elapsed time while a genuine
 * directional edge grows closer to linearly. So holding longer should improve signal against noise
 * and shrink cost to a rounding error. Whether that is true here is measurable with real entries and
 * recorded prices, no simulation: take each real entry and ask what it was worth at 2h, 4h, ... 72h,
 * ignoring where the bot actually exited.
 *
 * **Overlap is the trap.** At long horizons consecutive entries share most of their window, so
 * t-statistics computed over all entries are inflated — the same defect that once exaggerated a
 * result roughly fivefold. Two tables are printed for that reason: the first holds the population
 * fixed so effect sizes compare across rows, and the second thins entries per symbol so no two
 * windows overlap, which costs sample size but makes the significance honest.
 *
 * Usage: TRAJECTORY_INPUT=/path/to/trajectory_input.json ./gradlew runResearchHoldingPeriod
 */
object ResearchHoldingPeriodMain {
    data class TripRow(
        val symbol: String,
        val side: String,
        val openedAt: Long,
        val closedAt: Long,
        val netPercent: Double,
        val kind: String,
        val entryPrice: Double?,
    ) {
        val opened: Instant get() = Instant.ofEpochSecond(openedAt)
        val closed: Instant get() = Instant.ofEpochSecond(closedAt)
    }

    data class Input(val trips: List<TripRow>, val series: Map<String, PriceSeries>)

    @JvmStatic
    fun main(args: Array<String>) {
        val path = System.getenv("TRAJECTORY_INPUT") ?: args.firstOrNull()
        require(!path.isNullOrBlank()) { "Set TRAJECTORY_INPUT to the prepared trajectory JSON" }
        val input: Input = jacksonObjectMapper().readValue(File(path))
        val benchmark = PriceSeriesBenchmark(input.series, roundTripCostPercent)

        val resolvable = input.trips.filter { trip -> HORIZON_HOURS.all { held(trip, it, benchmark) != null } }

        println("=== WOULD HOLDING LONGER HAVE HELPED? ===")
        println(
            "Real entries, recorded prices, actual exits ignored. %d of %d entries reach every"
                .format(resolvable.size, input.trips.size),
        )
        println("horizon; the n below is those that also have a peer to neutralise against.")
        println()
        printActualExits(resolvable, benchmark)
        println()

        println("--- fixed population: effect sizes comparable across rows, t inflated by overlap ---")
        printTable(benchmark) { resolvable }
        println()
        println("--- non-overlapping entries only: fewer trades, honest significance ---")
        printTable(benchmark) { horizon -> thin(resolvable, horizon) }
    }

    /** What the bot actually earned on these same entries, as the line any change must beat. */
    private fun printActualExits(
        trips: List<TripRow>,
        benchmark: PriceSeriesBenchmark,
    ) {
        val observations =
            trips.map {
                MarketNeutralOutcome.Observation(
                    item = it,
                    symbol = it.symbol,
                    windowStart = it.opened,
                    windowEnd = it.closed,
                    side = it.side,
                    rawOutcome = it.netPercent,
                )
            }
        val neutral = MarketNeutralOutcome.neutralise(observations, benchmark).neutralised
        OutcomeStatistics.summarise(neutral.map { it.neutralOutcome })
            ?.let { println("  " + it.describe("what the bot actually did")) }
    }

    private fun printTable(
        benchmark: PriceSeriesBenchmark,
        select: (Long) -> List<TripRow>,
    ) {
        println("  %-14s %5s %10s %11s %8s %9s".format("held for", "n", "raw", "neutral", "t", "MDE"))
        HORIZON_HOURS.forEach { hours ->
            val subset = select(hours)
            val rows = neutralAt(subset, hours, benchmark)
            val summary = OutcomeStatistics.summarise(rows.map { it.neutralOutcome })
            if (summary == null) {
                println("  %-14s %5d  (too few)".format(label(hours), subset.size))
            } else {
                println(
                    "  %-14s %5d %+9.3f%% %+10.3f%% %+8.2f %8.3f%%".format(
                        label(hours),
                        summary.n,
                        rows.map { it.rawOutcome }.average(),
                        summary.mean,
                        summary.tStatistic,
                        summary.minimumDetectableEffect,
                    ),
                )
            }
        }
    }

    private fun neutralAt(
        trips: List<TripRow>,
        hours: Long,
        benchmark: PriceSeriesBenchmark,
    ): List<MarketNeutralOutcome.Neutralised<TripRow>> {
        val observations =
            trips.mapNotNull { trip ->
                held(trip, hours, benchmark)?.let { own ->
                    MarketNeutralOutcome.Observation(
                        item = trip,
                        symbol = trip.symbol,
                        windowStart = trip.opened,
                        windowEnd = trip.opened.plus(Duration.ofHours(hours)),
                        side = trip.side,
                        rawOutcome = own,
                    )
                }
            }
        return MarketNeutralOutcome.neutralise(observations, benchmark).neutralised
    }

    private fun held(
        trip: TripRow,
        hours: Long,
        benchmark: PriceSeriesBenchmark,
    ): Double? = benchmark.moveOver(trip.symbol, trip.opened, trip.opened.plus(Duration.ofHours(hours)), trip.side)

    /**
     * Greedily keeps entries whose windows do not overlap, per symbol. Without this, a 72h horizon
     * sampled every few hours reuses the same price move dozens of times and the t-statistic
     * measures the sampling rate rather than the effect.
     */
    private fun thin(
        trips: List<TripRow>,
        hours: Long,
    ): List<TripRow> {
        val horizonSeconds = hours * SECONDS_PER_HOUR
        return trips.groupBy { it.symbol }.values.flatMap { bySymbol ->
            // Nullable rather than a sentinel: epoch minus Long.MIN_VALUE overflows and silently
            // rejects every candidate, which is how an earlier run produced empty buckets.
            var lastKept: Long? = null
            bySymbol.sortedBy { it.openedAt }.filter { trip ->
                val keep = lastKept?.let { trip.openedAt - it >= horizonSeconds } ?: true
                if (keep) lastKept = trip.openedAt
                keep
            }
        }
    }

    private fun label(hours: Long): String = if (hours < HOURS_PER_DAY) "${hours}h" else "${hours / HOURS_PER_DAY}d"

    private val HORIZON_HOURS = listOf(2L, 4L, 8L, 12L, 24L, 48L, 72L)

    private const val SECONDS_PER_HOUR = 3600L
    private const val HOURS_PER_DAY = 24L

    private val roundTripCostPercent: Double =
        System.getenv("ROUND_TRIP_COST_PERCENT")?.toDoubleOrNull() ?: MEASURED_ROUND_TRIP_COST_PERCENT

    private const val MEASURED_ROUND_TRIP_COST_PERCENT = 0.0598
}
