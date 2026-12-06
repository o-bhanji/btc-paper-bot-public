package com.banjii.bot

import com.banjii.bot.research.OutcomeStatistics
import com.banjii.bot.research.PriceFeatures
import com.banjii.bot.research.PriceSeries
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * Does the asset that has been strongest lately keep outperforming the others?
 *
 * The system currently runs four independent bots. When it decides on BTC it cannot see what ETH,
 * SOL and XRP are doing at that instant, so a 1% BTC drop looks the same whether the whole market
 * fell or BTC alone did. Those are different situations and only the second carries information.
 *
 * Every feature tested so far is a transformation of one asset's own price series, and all of them
 * failed. This is the first candidate drawn from a different source: the *relationship between*
 * assets. It is also free — all four feeds are already fetched every cycle.
 *
 * The trade it describes: rank the assets by how much each has beaten the others recently, buy the
 * strongest, sell the weakest, equal size. Whatever the market does next cancels between the two
 * legs, leaving only the difference between the assets.
 *
 * **Predicted sign, fixed before running: positive** — cross-sectional momentum, the standard prior.
 * Reversal is reported too but was not predicted, so a negative result is exploratory only.
 *
 * Sampling steps by the holding horizon so no two measurement windows overlap, since overlap is what
 * has repeatedly inflated results in this project. Both legs are charged a full round trip.
 *
 * Usage: CROSS_ASSET_INPUT=/path/to/neutral_input.json ./gradlew runResearchCrossAssetStrength
 */
object ResearchCrossAssetStrengthMain {
    data class Input(val series: Map<String, PriceSeries>)

    data class Ranked(val symbol: String, val past: Double, val forward: Double)

    @JvmStatic
    fun main(args: Array<String>) {
        val path = System.getenv("CROSS_ASSET_INPUT") ?: args.firstOrNull()
        require(!path.isNullOrBlank()) { "Set CROSS_ASSET_INPUT to a JSON file carrying a series map" }
        val input: Input = jacksonObjectMapper().readValue(File(path))

        printCoverage(input.series)
        println("=== DOES THE STRONGEST ASSET KEEP OUTPERFORMING? ===")
        println("Buy the strongest, sell the weakest, equal size. Market moves cancel between legs.")
        println("Predicted sign fixed before running: positive. Both legs charged a round trip.")
        println()
        println(
            "  %-10s %-10s %6s %11s %11s %8s %9s %8s".format(
                "lookback",
                "hold",
                "n",
                "gross",
                "net of cost",
                "t",
                "MDE",
                "hit%",
            ),
        )
        LOOKBACK_HOURS.forEach { lookback ->
            HOLD_HOURS.forEach { hold -> printRow(input.series, lookback, hold) }
        }
        println()
        println("  n counts non-overlapping periods in which at least %d assets had prices at".format(MIN_ASSETS))
        println("  both ends. Cost is %.4f%% per period: two legs, one round trip each.".format(costPerPeriod()))
    }

    private fun printCoverage(series: Map<String, PriceSeries>) {
        println("=== COVERAGE ===")
        series.toSortedMap().forEach { (symbol, row) ->
            println(
                "  %-8s %s .. %s".format(
                    symbol,
                    Instant.ofEpochSecond(row.t.first()),
                    Instant.ofEpochSecond(row.t.last()),
                ),
            )
        }
        val starts = series.values.map { it.t.first() }.sorted()
        println("  all %d coexist from %s".format(series.size, Instant.ofEpochSecond(starts.last())))
        println(
            "  at least %d coexist from %s  <- the window actually used"
                .format(MIN_ASSETS, Instant.ofEpochSecond(starts[MIN_ASSETS - 1])),
        )
        println()
    }

    private fun printRow(
        series: Map<String, PriceSeries>,
        lookbackHours: Long,
        holdHours: Long,
    ) {
        val spreads = spreads(series, lookbackHours, holdHours)
        val summary = OutcomeStatistics.summarise(spreads)
        val label = "%dh".format(lookbackHours) to "%dh".format(holdHours)
        if (summary == null) {
            println("  %-10s %-10s %6d  (too few)".format(label.first, label.second, spreads.size))
            return
        }
        println(
            "  %-10s %-10s %6d %+10.3f%% %+10.3f%% %+8.2f %8.3f%% %7.1f%%".format(
                label.first,
                label.second,
                summary.n,
                summary.mean + costPerPeriod(),
                summary.mean,
                summary.tStatistic,
                summary.minimumDetectableEffect,
                summary.winRatePercent,
            ),
        )
    }

    /**
     * One observation per non-overlapping period: the forward relative return of the strongest asset
     * minus that of the weakest, net of the cost of holding both legs.
     */
    private fun spreads(
        series: Map<String, PriceSeries>,
        lookbackHours: Long,
        holdHours: Long,
    ): List<Double> {
        // Earliest moment MIN_ASSETS feeds exist, not the moment the last one starts: keying off
        // the latest asset silently discarded every three-asset period, which is most of the sample.
        val minimumFeedStart = series.values.map { it.t.first() }.sorted()[MIN_ASSETS - 1]
        val start = minimumFeedStart + lookbackHours * SECONDS_PER_HOUR
        val end = series.values.minOf { it.t.last() } - holdHours * SECONDS_PER_HOUR
        val step = holdHours * SECONDS_PER_HOUR

        return generateSequence(start) { it + step }
            .takeWhile { it <= end }
            .mapNotNull { at -> spreadAt(series, Instant.ofEpochSecond(at), lookbackHours, holdHours) }
            .toList()
    }

    private fun spreadAt(
        series: Map<String, PriceSeries>,
        at: Instant,
        lookbackHours: Long,
        holdHours: Long,
    ): Double? {
        val ranked =
            series.mapNotNull { (symbol, row) ->
                val past = PriceFeatures.driftPercent(row, at, lookbackHours)
                val forward = forwardPercent(row, at, holdHours)
                if (past == null || forward == null) null else Ranked(symbol, past, forward)
            }
        if (ranked.size < MIN_ASSETS) return null

        // Relative, not absolute: subtracting the cross-section mean is what removes the market.
        val meanForward = ranked.map { it.forward }.average()
        val strongest = ranked.maxBy { it.past }
        val weakest = ranked.minBy { it.past }
        return (strongest.forward - meanForward) - (weakest.forward - meanForward) - costPerPeriod()
    }

    private fun forwardPercent(
        row: PriceSeries,
        at: Instant,
        holdHours: Long,
    ): Double? {
        val now = PriceFeatures.valueAt(row, at.epochSecond)
        val later = PriceFeatures.valueAt(row, at.plus(Duration.ofHours(holdHours)).epochSecond)
        return if (now == null || later == null || now <= 0.0) null else PERCENT * (later - now) / now
    }

    private fun costPerPeriod(): Double = LEGS * roundTripCostPercent

    private val LOOKBACK_HOURS = listOf(4L, 12L, 24L, 72L)
    private val HOLD_HOURS = listOf(4L, 12L, 24L)

    private const val LEGS = 2.0
    private const val MIN_ASSETS = 3
    private const val SECONDS_PER_HOUR = 3600L
    private const val PERCENT = 100.0

    private val roundTripCostPercent: Double =
        System.getenv("ROUND_TRIP_COST_PERCENT")?.toDoubleOrNull() ?: MEASURED_ROUND_TRIP_COST_PERCENT

    private const val MEASURED_ROUND_TRIP_COST_PERCENT = 0.0598
}
