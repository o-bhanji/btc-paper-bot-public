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

/**
 * Do the three range-bias buckets actually behave differently, and is the one the gate permits the
 * worst of them?
 *
 * Every long the system has ever taken — 183 of 183 — was a `RANGE_BEARISH_DRIFT` buy, a dip bought
 * into a downward drift. The 2,311 neutral-condition buys and 936 buys in rising conditions have
 * never been allowed to trade: `EC_RN_BUY` is false on the BTC block the other four Lambdas inherit.
 * So "longs lose money" may be a fact about one bucket rather than about longs.
 *
 * Two questions at once. If the buckets differ, the gate is choosing the wrong one and the bias is
 * carrying real information — worth keeping, since the regime detector reports RANGE 96.2% of the
 * time and is the system's broken trend sensor, not this. If they do not differ, the bias is
 * complexity for nothing and should collapse.
 *
 * **This measures signal quality, not P&L.** These candidates never traded, so they have no real
 * exits, and the exit model is the one primitive still unfinished. A fixed horizon is the wrong
 * ruler for money — median error 0.433% against realised P&L — but it is applied identically to
 * every bucket, so the comparison between them survives what the absolute levels do not. Three
 * horizons are reported; a difference that only appears at one of them is noise.
 *
 * Usage: BIAS_INPUT=/path/to/bias_input.json ./gradlew runResearchRangeBias
 */
object ResearchRangeBiasMain {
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
        require(!path.isNullOrBlank()) { "Set BIAS_INPUT to the prepared bias JSON" }
        val input: Input = jacksonObjectMapper().readValue(File(path))
        val benchmark = PriceSeriesBenchmark(input.series, roundTripCostPercent)

        val tradeable = filterTradeable(input)

        println("=== DO THE RANGE-BIAS BUCKETS DIFFER? ===")
        println("Market-neutralised, tradeable population only, fees charged. Signal quality, not P&L.")
        println()

        listOf("WOULD_BUY", "WOULD_SELL").forEach { side ->
            println("--- $side ---")
            printBuckets(tradeable.filter { it.side == side }, benchmark)
            println()
        }
        printGateComparison(tradeable, benchmark)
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
        val result =
            TradeablePopulationFilter.filter(
                candidates = input.candidates.filter { it.bias != "MISSING" },
                positions = positions,
                symbolOf = { it.symbol },
                timeOf = { it.at },
            )
        println(result.describe())
        println()
        return result.tradeable
    }

    private fun printBuckets(
        candidates: List<CandidateRow>,
        benchmark: PriceSeriesBenchmark,
    ) {
        println("  %-22s %5s %s".format("bias", "n", HORIZON_MINUTES.joinToString("") { "%18s".format("${it}min") }))
        candidates.map { it.bias }.distinct().sorted().forEach { bias ->
            val bucket = candidates.filter { it.bias == bias }
            val cells =
                HORIZON_MINUTES.joinToString("") { minutes ->
                    summarise(bucket, benchmark, minutes)
                        ?.let { "  %+7.3f%% (t%+5.2f)".format(it.mean, it.tStatistic) }
                        ?: "%18s".format("-")
                }
            println("  %-22s %5d %s".format(bias, bucket.size, cells))
        }
    }

    private fun summarise(
        candidates: List<CandidateRow>,
        benchmark: PriceSeriesBenchmark,
        horizonMinutes: Long,
    ): OutcomeStatistics.Summary? {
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
        val neutralised = MarketNeutralOutcome.neutralise(observations, benchmark).neutralised
        return OutcomeStatistics.summarise(neutralised.map { it.neutralOutcome })
    }

    /**
     * The decision the gate actually makes: it permits bearish-drift buys and forbids the other two.
     * If the forbidden buckets are better, the gate is the defect rather than the long side.
     */
    private fun printGateComparison(
        candidates: List<CandidateRow>,
        benchmark: PriceSeriesBenchmark,
    ) {
        val buys = candidates.filter { it.side == "WOULD_BUY" }
        val permitted = buys.filter { it.bias == PERMITTED_BUY_BIAS }
        val forbidden = buys.filter { it.bias != PERMITTED_BUY_BIAS }

        println("=== THE GATE'S ACTUAL CHOICE: bearish-drift buys vs everything it forbids ===")
        HORIZON_MINUTES.forEach { minutes ->
            val a = outcomes(forbidden, benchmark, minutes)
            val b = outcomes(permitted, benchmark, minutes)
            OutcomeStatistics.compare(a, b)
                ?.let { println("  " + it.describe("forbidden minus permitted, ${minutes}min")) }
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

    /** Kept below the 4h thinning interval so fixed-horizon windows never overlap. */
    private val HORIZON_MINUTES = listOf(60L, 120L, 240L)

    private const val PERMITTED_BUY_BIAS = "RANGE_BEARISH_DRIFT"

    private val roundTripCostPercent: Double =
        System.getenv("ROUND_TRIP_COST_PERCENT")?.toDoubleOrNull() ?: MEASURED_ROUND_TRIP_COST_PERCENT

    private const val MEASURED_ROUND_TRIP_COST_PERCENT = 0.0598
}
