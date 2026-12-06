package com.banjii.bot

import com.banjii.bot.research.MarketNeutralOutcome
import com.banjii.bot.research.OutcomeStatistics
import com.banjii.bot.research.PriceFeatures
import com.banjii.bot.research.PriceSeries
import com.banjii.bot.research.PriceSeriesBenchmark
import com.banjii.bot.research.TradeablePopulationFilter
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * Tests the two features the system computes but never consults: 72-hour drift and range width.
 *
 * Runs exactly the protocol fixed in `plans/feature-screen-preregistration-v1.md`, which was
 * committed before any result existed. Predicted signs, bucketing, the primary test and the decision
 * rule all come from that document; nothing here is chosen after seeing a number.
 *
 * **H1 — 72h drift.** The longest window the system acts on is 12 hours, so a dip inside a three-day
 * uptrend and a dip inside a three-day downtrend are the same thing to it. Both are
 * `RANGE_BEARISH_DRIFT`, both get bought. Predicted: buys in the top tercile of 72h drift beat buys
 * in the bottom tercile.
 *
 * **H2 — range width.** The stop is fixed at 1.5%. When ordinary movement is wider than the stop,
 * trades are stopped by noise regardless of entry quality. Predicted: entries in the bottom tercile
 * of range width beat those in the top.
 *
 * Features are computed from recorded price series, mirroring `TrendContextTelemetryCalculator` —
 * the telemetry fields exist but were only added on 2026-08-09 and have no history. One deviation,
 * stated because it matters: the series carries closes only, so range width uses the high and low of
 * closes over 20 candles rather than true candle highs and lows, which understates it slightly.
 *
 * Usage: BIAS_INPUT=/path/to/bias_input.json ./gradlew runResearchFeatureScreen
 */
object ResearchFeatureScreenMain {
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

    data class Featured(val candidate: CandidateRow, val value: Double)

    /** @property predictedPositive the sign fixed in the pre-registration, before any result. */
    data class Hypothesis(
        val name: String,
        val description: String,
        val sides: Set<String>,
        val predictedPositive: Boolean,
        val highLabel: String,
        val lowLabel: String,
    )

    @JvmStatic
    fun main(args: Array<String>) {
        val path = System.getenv("BIAS_INPUT") ?: args.firstOrNull()
        require(!path.isNullOrBlank()) { "Set BIAS_INPUT to the prepared bias JSON" }
        val input: Input = jacksonObjectMapper().readValue(File(path))
        val benchmark = PriceSeriesBenchmark(input.series, roundTripCostPercent)
        val tradeable = filterTradeable(input)

        println("=== PRE-REGISTERED FEATURE SCREEN ===")
        println("Protocol fixed in plans/feature-screen-preregistration-v1.md before any result.")
        println()

        evaluate(
            Hypothesis(
                name = "H1: 72-hour drift",
                description = "dip in a 3-day uptrend vs dip in a 3-day downtrend",
                sides = setOf("WOULD_BUY"),
                predictedPositive = true,
                highLabel = "top tercile (uptrend)",
                lowLabel = "bottom tercile (downtrend)",
            ),
            tradeable,
            input.series,
            benchmark,
        ) { series, candidate ->
            series[candidate.symbol]?.let { PriceFeatures.driftPercent(it, candidate.at, LONG_DRIFT_HOURS) }
        }

        evaluate(
            Hypothesis(
                name = "H2: range width",
                description = "quiet conditions vs movement wider than the stop",
                sides = setOf("WOULD_BUY", "WOULD_SELL"),
                // Predicted bottom-minus-top, so the tested statistic is inverted below.
                predictedPositive = true,
                highLabel = "bottom tercile (quiet)",
                lowLabel = "top tercile (wide)",
            ),
            tradeable,
            input.series,
            benchmark,
        ) { series, candidate ->
            series[candidate.symbol]
                ?.let { PriceFeatures.rangeWidthPercent(it, candidate.at, RANGE_WIDTH_CANDLES) }
                ?.unaryMinus()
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

    private fun evaluate(
        hypothesis: Hypothesis,
        candidates: List<CandidateRow>,
        series: Map<String, PriceSeries>,
        benchmark: PriceSeriesBenchmark,
        feature: (Map<String, PriceSeries>, CandidateRow) -> Double?,
    ) {
        val eligible = candidates.filter { it.side in hypothesis.sides }
        val featured = eligible.mapNotNull { c -> feature(series, c)?.let { Featured(c, it) } }

        println("--- ${hypothesis.name} — ${hypothesis.description} ---")
        println("  %d of %d candidates have the history to compute it".format(featured.size, eligible.size))

        val sorted = featured.sortedBy { it.value }
        val cut = sorted.size / TERCILES
        val low = sorted.take(cut).map { it.candidate }
        val high = sorted.takeLast(cut).map { it.candidate }
        println("  %s n=%d, %s n=%d".format(hypothesis.highLabel, high.size, hypothesis.lowLabel, low.size))
        println()

        printHorizons(high, low, benchmark)
        println()
        printVerdict(hypothesis, high, low, benchmark)
        println()
    }

    private fun printHorizons(
        high: List<CandidateRow>,
        low: List<CandidateRow>,
        benchmark: PriceSeriesBenchmark,
    ) {
        HORIZON_MINUTES.forEach { minutes ->
            val comparison =
                OutcomeStatistics.compare(outcomes(high, benchmark, minutes), outcomes(low, benchmark, minutes))
            println("  " + (comparison?.describe("${minutes}min high-minus-low") ?: "${minutes}min: too few"))
        }
    }

    /** Applies the three pre-registered hurdles literally, with no room to reinterpret a miss. */
    private fun printVerdict(
        hypothesis: Hypothesis,
        high: List<CandidateRow>,
        low: List<CandidateRow>,
        benchmark: PriceSeriesBenchmark,
    ) {
        val primary =
            OutcomeStatistics.compare(
                outcomes(high, benchmark, PRIMARY_HORIZON_MINUTES),
                outcomes(low, benchmark, PRIMARY_HORIZON_MINUTES),
            )
        if (primary == null) {
            println("  VERDICT: FAIL — primary test could not be computed")
            return
        }

        val rightDirection = (primary.difference > 0.0) == hypothesis.predictedPositive
        val significant = primary.significant && rightDirection
        val signs =
            HORIZON_MINUTES.mapNotNull { minutes ->
                OutcomeStatistics.compare(outcomes(high, benchmark, minutes), outcomes(low, benchmark, minutes))
                    ?.difference?.let { it > 0.0 }
            }
        val horizonsAgree = signs.distinct().size == 1
        val halvesAgree = halvesAgree(high, low, benchmark)

        listOf(
            "significant in predicted direction" to significant,
            "all three horizons agree in sign  " to horizonsAgree,
            "both time halves agree in sign    " to halvesAgree,
        ).forEachIndexed { index, (name, held) ->
            println("  hurdle %d, %s : %s".format(index + 1, name, if (held) "pass" else "FAIL"))
        }
        println("  VERDICT: %s".format(if (significant && horizonsAgree && halvesAgree) "PASS" else "FAIL"))
    }

    private fun halvesAgree(
        high: List<CandidateRow>,
        low: List<CandidateRow>,
        benchmark: PriceSeriesBenchmark,
    ): Boolean {
        val all = (high + low).sortedBy { it.timestamp }
        if (all.isEmpty()) return false
        val median = all[all.size / 2].timestamp
        val signs =
            listOf<(CandidateRow) -> Boolean>({ it.timestamp < median }, { it.timestamp >= median })
                .mapNotNull { half ->
                    OutcomeStatistics.compare(
                        outcomes(high.filter(half), benchmark, PRIMARY_HORIZON_MINUTES),
                        outcomes(low.filter(half), benchmark, PRIMARY_HORIZON_MINUTES),
                    )?.difference?.let { it > 0.0 }
                }
        return signs.size == 2 && signs.distinct().size == 1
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

    /** Straddles the 2.31h real median hold; all below the 4h thinning, so windows never overlap. */
    private val HORIZON_MINUTES = listOf(60L, 120L, 240L)

    private const val PRIMARY_HORIZON_MINUTES = 120L
    private const val LONG_DRIFT_HOURS = 72L
    private const val RANGE_WIDTH_CANDLES = 20
    private const val TERCILES = 3
    private const val PERCENT = 100.0

    private val roundTripCostPercent: Double =
        System.getenv("ROUND_TRIP_COST_PERCENT")?.toDoubleOrNull() ?: MEASURED_ROUND_TRIP_COST_PERCENT

    private const val MEASURED_ROUND_TRIP_COST_PERCENT = 0.0598
}
