package com.banjii.bot

import com.banjii.bot.research.MarketNeutralOutcome
import com.banjii.bot.research.OutcomeStatistics
import com.banjii.bot.research.PriceFeatures
import com.banjii.bot.research.PriceSeries
import com.banjii.bot.research.PriceSeriesBenchmark
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.io.File
import java.time.Instant

/**
 * Does 72-hour drift at entry separate the trades that actually made money?
 *
 * The pre-registered screen asked this of *candidates* — signals that mostly never traded, scored by
 * forward price move. It failed, though every sign pointed the predicted way at roughly +0.04%. This
 * asks the same question of the 189 round trips that really happened, using realised P&L.
 *
 * **This is exploratory and must not be read as confirmation.** The pre-registered test already ran
 * and failed; a second look at a different population after seeing that result is exactly the
 * forking path that manufactures findings. With ~30 trips per tercile it cannot be significant
 * anyway. What it can do is agree or disagree in sign with the candidate study, and disagreement
 * would be genuinely informative — real exits behave differently from fixed horizons, and that gap
 * is the one thing the candidate study structurally cannot see.
 *
 * Usage: TRAJECTORY_INPUT=/path/to/trajectory_input.json ./gradlew runResearchRealTripFeature
 */
object ResearchRealTripFeatureMain {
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

    data class Featured(val trip: TripRow, val drift: Double, val neutral: Double?)

    @JvmStatic
    fun main(args: Array<String>) {
        val path = System.getenv("TRAJECTORY_INPUT") ?: args.firstOrNull()
        require(!path.isNullOrBlank()) { "Set TRAJECTORY_INPUT to the prepared trajectory JSON" }
        val input: Input = jacksonObjectMapper().readValue(File(path))
        val benchmark = PriceSeriesBenchmark(input.series, roundTripCostPercent)

        println("=== 72h DRIFT AT ENTRY vs REAL REALISED P&L ===")
        println("Exploratory. The pre-registered test on candidates already ran and failed; this is a")
        println("second look at a different population and cannot confirm anything on its own.")
        println()

        val featured = feature(input, benchmark)
        listOf("LONG", "SHORT").forEach { side ->
            report(side, featured.filter { it.trip.side == side })
            println()
        }
    }

    private fun feature(
        input: Input,
        benchmark: PriceSeriesBenchmark,
    ): List<Featured> {
        val neutralByTrip =
            MarketNeutralOutcome.neutralise(
                input.trips.map {
                    MarketNeutralOutcome.Observation(
                        item = it,
                        symbol = it.symbol,
                        windowStart = it.opened,
                        windowEnd = it.closed,
                        side = it.side,
                        rawOutcome = it.netPercent,
                    )
                },
                benchmark,
            ).neutralised.associate { it.item to it.neutralOutcome }

        return input.trips.mapNotNull { trip ->
            input.series[trip.symbol]
                ?.let { PriceFeatures.driftPercent(it, trip.opened, LONG_DRIFT_HOURS) }
                ?.let { Featured(trip, it, neutralByTrip[trip]) }
        }
    }

    private fun report(
        side: String,
        rows: List<Featured>,
    ) {
        if (rows.size < MIN_ROWS) {
            println("--- $side --- too few trips (${rows.size})")
            return
        }
        val sorted = rows.sortedBy { it.drift }
        val cut = sorted.size / TERCILES

        println("--- $side --- %d trips with 72h history".format(rows.size))
        println(
            "  %-26s %5s %10s %10s %8s %11s"
                .format("72h drift at entry", "n", "mean P&L", "total", "win%", "neutral"),
        )
        listOf(
            "bottom tercile (downtrend)" to sorted.take(cut),
            "middle tercile" to sorted.drop(cut).dropLast(cut),
            "top tercile (uptrend)" to sorted.takeLast(cut),
        ).forEach { (label, bucket) -> printBucket(label, bucket) }

        println()
        printComparison(sorted, cut)
    }

    private fun printBucket(
        label: String,
        bucket: List<Featured>,
    ) {
        val raw = OutcomeStatistics.summarise(bucket.map { it.trip.netPercent })
        val neutral = OutcomeStatistics.summarise(bucket.mapNotNull { it.neutral })
        println(
            "  %-26s %5d %+9.3f%% %+9.2f%% %7.1f%% %+10.3f%%".format(
                label,
                bucket.size,
                raw?.mean ?: 0.0,
                bucket.sumOf { it.trip.netPercent },
                raw?.winRatePercent ?: 0.0,
                neutral?.mean ?: 0.0,
            ),
        )
    }

    /** The pre-registered prediction was top minus bottom, positive. Same statistic, real money. */
    private fun printComparison(
        sorted: List<Featured>,
        cut: Int,
    ) {
        val top = sorted.takeLast(cut)
        val bottom = sorted.take(cut)
        OutcomeStatistics.compare(top.map { it.trip.netPercent }, bottom.map { it.trip.netPercent })
            ?.let { println("  " + it.describe("top minus bottom, realised")) }
        OutcomeStatistics.compare(top.mapNotNull { it.neutral }, bottom.mapNotNull { it.neutral })
            ?.let { println("  " + it.describe("top minus bottom, neutral")) }
    }

    private const val LONG_DRIFT_HOURS = 72L
    private const val TERCILES = 3
    private const val MIN_ROWS = 9

    private val roundTripCostPercent: Double =
        System.getenv("ROUND_TRIP_COST_PERCENT")?.toDoubleOrNull() ?: MEASURED_ROUND_TRIP_COST_PERCENT

    private const val MEASURED_ROUND_TRIP_COST_PERCENT = 0.0598
}
