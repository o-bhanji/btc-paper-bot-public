package com.banjii.bot

import com.banjii.bot.research.MarketNeutralOutcome
import com.banjii.bot.research.OutcomeStatistics
import com.banjii.bot.research.PriceSeries
import com.banjii.bot.research.PriceSeriesBenchmark
import com.banjii.bot.research.TradeablePopulationFilter
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.io.File
import java.time.Instant

/**
 * Acceptance test for the rebuilt research layer (step 3 of `plans/research-layer-rebuild-v1.md`).
 *
 * Two jobs. First, reproduce a fact already established by direct counting — the 17.3% population
 * contamination — because a measurement layer that cannot reproduce a known count is wrong. Second,
 * re-run the most consequential surviving conclusion through the new primitives: that shorts earn
 * and longs do not.
 *
 * That second one is exactly the shape of claim a market-wide move fabricates. If crypto fell across
 * the sample, every short profits and every long bleeds regardless of whether the entry logic chose
 * well, and the raw numbers cannot tell the two apart.
 *
 * Usage: NEUTRAL_INPUT=/path/to/neutral_input.json ./gradlew runResearchAcceptance
 */
object ResearchAcceptanceMain {
    data class PositionRow(val symbol: String, val openedAt: Long, val closedAt: Long?)

    data class CandidateRow(val symbol: String, val side: String, val timestamp: Long, val verdict: String?)

    data class TripRow(
        val symbol: String,
        val side: String,
        val openedAt: Long,
        val closedAt: Long,
        val netPercent: Double,
        val kind: String,
    )

    data class Input(
        val positions: List<PositionRow>,
        val candidates: List<CandidateRow>,
        val trips: List<TripRow>,
        val series: Map<String, PriceSeries>,
    )

    @JvmStatic
    fun main(args: Array<String>) {
        val path = System.getenv("NEUTRAL_INPUT") ?: args.firstOrNull()
        require(!path.isNullOrBlank()) { "Set NEUTRAL_INPUT to the prepared research JSON" }
        val input: Input = jacksonObjectMapper().readValue(File(path))

        reportContamination(input)
        println()
        reportMarketNeutralTrips(input)
    }

    /**
     * Primitive 2 against the population every prior passed-vs-blocked study used. The expected
     * answer is known independently: 17.3% overall, 34.7% on ETH.
     */
    private fun reportContamination(input: Input) {
        val positions =
            input.positions.map {
                TradeablePopulationFilter.PositionInterval(
                    symbol = it.symbol,
                    openedAt = Instant.ofEpochSecond(it.openedAt),
                    closedAt = it.closedAt?.let(Instant::ofEpochSecond),
                )
            }

        println("=== POPULATION CONTAMINATION (primitive 2) ===")
        println(
            TradeablePopulationFilter.filter(
                candidates = input.candidates,
                positions = positions,
                symbolOf = { it.symbol },
                timeOf = { Instant.ofEpochSecond(it.timestamp) },
            ).describe(),
        )
    }

    /**
     * Primitive 3 against real round trips: real entries, real exits, real P&L. Nothing here is
     * simulated, so the only question is whether the earnings were selection or the market.
     */
    private fun reportMarketNeutralTrips(input: Input) {
        val observations =
            input.trips.map {
                MarketNeutralOutcome.Observation(
                    item = it,
                    symbol = it.symbol,
                    windowStart = Instant.ofEpochSecond(it.openedAt),
                    windowEnd = Instant.ofEpochSecond(it.closedAt),
                    side = it.side,
                    rawOutcome = it.netPercent,
                )
            }

        val result = MarketNeutralOutcome.neutralise(observations, PriceSeriesBenchmark(input.series, roundTripCostPercent))

        println("=== REAL ROUND TRIPS, MARKET-NEUTRALISED (primitive 3) ===")
        println(result.describe())
        println()
        println("Raw is what the trade earned. Benchmark is what the same directional bet on the")
        println(
            "other assets earned over the same window, net of the same %.3f%% round-trip cost."
                .format(roundTripCostPercent),
        )
        println("Neutral is the difference — what the entry selection added over the market.")
        println()
        reportExcluded(result.droppedWithoutPeers)
        println()

        val rows = result.neutralised
        bySide(rows) { it.item.side }.forEach { (label, subset) -> printSide(label, subset) }

        println()
        printSideComparison(rows)
    }

    /**
     * The excluded set is reported with its own performance because the exclusion is *not* random:
     * assets came online at different dates, so trips predating the second asset have no peer to be
     * measured against. If the effect under test happens to live in there, the study cannot see it,
     * and that has to be visible rather than inferred from a retention percentage.
     */
    private fun reportExcluded(dropped: List<MarketNeutralOutcome.Observation<TripRow>>) {
        if (dropped.isEmpty()) return
        println("EXCLUDED FOR LACK OF PEER DATA — cannot be neutralised, shown raw:")
        val bySymbol = dropped.groupingBy { it.symbol }.eachCount().toSortedMap()
        println("  by asset: $bySymbol")
        bySide(dropped) { it.side }.forEach { (label, subset) ->
            OutcomeStatistics.summarise(subset.map { it.rawOutcome })
                ?.let { println("  " + it.describe("$label raw (unverifiable)")) }
        }
    }

    /** Every breakdown in this report is the same three cuts; keep them defined in one place. */
    private fun <T> bySide(
        rows: List<T>,
        sideOf: (T) -> String,
    ): List<Pair<String, List<T>>> =
        listOf(
            "ALL" to rows,
            "LONG" to rows.filter { sideOf(it) == "LONG" },
            "SHORT" to rows.filter { sideOf(it) == "SHORT" },
        )

    private fun printSide(
        label: String,
        rows: List<MarketNeutralOutcome.Neutralised<TripRow>>,
    ) {
        val raw = OutcomeStatistics.summarise(rows.map { it.rawOutcome }) ?: return
        val neutral = OutcomeStatistics.summarise(rows.map { it.neutralOutcome }) ?: return
        val benchmark = rows.map { it.benchmark }.average()

        println(raw.describe("$label raw"))
        println(neutral.describe("$label neutral"))
        println(
            "%-34s %+7.3f%%  (what the rest of the market gave this side for free)"
                .format("$label benchmark", benchmark),
        )
        println()
    }

    /** The claim under test: shorts beat longs. Asked of raw outcomes and then of selection alone. */
    private fun printSideComparison(rows: List<MarketNeutralOutcome.Neutralised<TripRow>>) {
        val shorts = rows.filter { it.item.side == "SHORT" }
        val longs = rows.filter { it.item.side == "LONG" }

        println("=== SHORT MINUS LONG ===")
        OutcomeStatistics.compare(shorts.map { it.rawOutcome }, longs.map { it.rawOutcome })
            ?.let { println(it.describe("raw")) }
        OutcomeStatistics.compare(shorts.map { it.neutralOutcome }, longs.map { it.neutralOutcome })
            ?.let { println(it.describe("neutral")) }
    }

    /** Account-specific historical notes omitted from the public source. */
    private val roundTripCostPercent: Double =
        System.getenv("ROUND_TRIP_COST_PERCENT")?.toDoubleOrNull() ?: MEASURED_ROUND_TRIP_COST_PERCENT

    private const val MEASURED_ROUND_TRIP_COST_PERCENT = 0.0598
}
