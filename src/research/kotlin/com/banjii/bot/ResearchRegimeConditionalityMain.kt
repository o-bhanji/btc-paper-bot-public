package com.banjii.bot

import com.banjii.bot.research.MarketExposureFit
import com.banjii.bot.research.OutcomeStatistics
import com.banjii.bot.research.PriceSeries
import com.banjii.bot.research.PriceSeriesBenchmark
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.io.File
import java.time.Instant

/**
 * Is the bot's edge conditional on a falling market?
 *
 * The bot returned +13.09% while buy-and-hold lost 12.66% — but across 71 days in which the market
 * only ever fell. A strategy that leans short and a strategy with genuine skill produce identical
 * numbers in that sample; they disagree only when the market rises, which here it barely did.
 *
 * So this asks the question no per-trade statistic can: regress the bot's period returns on the
 * market's. **Beta** is how much of the result is simply a market position — near −1 means a short
 * in disguise. **Alpha** is what survives after that exposure is priced out.
 *
 * Periods include those in which the bot did not trade. Sitting flat while the market moves is a
 * return of zero, and dropping those periods would silently select for the ones it liked.
 *
 * Usage: NEUTRAL_INPUT=/path/to/neutral_input.json ./gradlew runResearchRegimeConditionality
 */
object ResearchRegimeConditionalityMain {
    data class TripRow(
        val symbol: String,
        val side: String,
        val openedAt: Long,
        val closedAt: Long,
        val netPercent: Double,
        val kind: String,
    )

    data class Input(val trips: List<TripRow>, val series: Map<String, PriceSeries>)

    data class Period(
        val start: Instant,
        val end: Instant,
        val marketReturn: Double,
        val botReturn: Double,
        val trips: Int,
    )

    @JvmStatic
    fun main(args: Array<String>) {
        val path = System.getenv("NEUTRAL_INPUT") ?: args.firstOrNull()
        require(!path.isNullOrBlank()) { "Set NEUTRAL_INPUT to the prepared research JSON" }
        val input: Input = jacksonObjectMapper().readValue(File(path))
        val prices = PriceSeriesBenchmark(input.series, roundTripCostPercent = 0.0)

        println("=== IS THE EDGE CONDITIONAL ON A FALLING MARKET? ===")
        println()
        listOf("daily" to SECONDS_PER_DAY, "weekly" to SECONDS_PER_DAY * DAYS_PER_WEEK)
            .forEach { (label, seconds) -> report(label, buildPeriods(input, prices, seconds)) }
    }

    private fun buildPeriods(
        input: Input,
        prices: PriceSeriesBenchmark,
        periodSeconds: Long,
    ): List<Period> {
        val first = input.trips.minOf { it.openedAt }
        val last = input.trips.maxOf { it.closedAt }

        return generateSequence(first) { it + periodSeconds }
            .takeWhile { it < last }
            .map { startEpoch ->
                val start = Instant.ofEpochSecond(startEpoch)
                val end = Instant.ofEpochSecond(startEpoch + periodSeconds)
                Period(
                    start = start,
                    end = end,
                    marketReturn = marketReturn(input.series.keys, prices, start, end),
                    // Attributed on close: that is when the P&L became real.
                    botReturn =
                        input.trips
                            .filter { it.closedAt >= startEpoch && it.closedAt < startEpoch + periodSeconds }
                            .sumOf { it.netPercent },
                    trips = input.trips.count { it.closedAt >= startEpoch && it.closedAt < startEpoch + periodSeconds },
                )
            }
            .filter { it.marketReturn.isFinite() }
            .toList()
    }

    /** Equal-weight across whichever assets were recording then; assets onboarded on different dates. */
    private fun marketReturn(
        symbols: Set<String>,
        prices: PriceSeriesBenchmark,
        start: Instant,
        end: Instant,
    ): Double {
        val moves = symbols.mapNotNull { prices.moveOver(it, start, end, "LONG") }
        return if (moves.isEmpty()) Double.NaN else moves.average()
    }

    private fun report(
        label: String,
        periods: List<Period>,
    ) {
        val fit =
            MarketExposureFit.fit(periods.map { it.botReturn }, periods.map { it.marketReturn })
                ?: return

        println("--- $label periods ---")
        println("  " + fit.describe(label))
        println("  " + interpretation(fit))
        fit.periodsNeededForAlpha()?.takeIf { fit.alphaUnderpowered }?.let { needed ->
            println(
                "  to prove this alpha would take about %,d $label periods; you have %d"
                    .format(needed, fit.n),
            )
        }
        println()
        printDirectionSplit(periods)
        println()
    }

    /**
     * States the reading rather than leaving a beta to be eyeballed, because the whole point is that
     * the two explanations look identical in the totals.
     */
    private fun interpretation(fit: MarketExposureFit.Fit): String =
        when {
            fit.betaT > -SIGNIFICANCE_T -> "beta not distinguishable from zero: not a disguised market position"
            fit.beta < MOSTLY_SHORT_BETA -> "beta strongly negative: this is substantially a short position"
            else -> "beta negative: partly a short position, partly something else"
        }

    private fun printDirectionSplit(periods: List<Period>) {
        val up = periods.filter { it.marketReturn > 0.0 }
        val down = periods.filter { it.marketReturn <= 0.0 }

        println("  %-22s %6s %12s %12s".format("market direction", "n", "bot mean", "bot total"))
        listOf("market UP" to up, "market DOWN" to down).forEach { (name, subset) ->
            val summary = OutcomeStatistics.summarise(subset.map { it.botReturn })
            println(
                "  %-22s %6d %11.3f%% %11.2f%%%s".format(
                    name,
                    subset.size,
                    summary?.mean ?: 0.0,
                    subset.sumOf { it.botReturn },
                    if (summary?.underpowered == true) "  [unresolved]" else "",
                ),
            )
        }
        println("  %-22s %6d periods with no trade at all".format("(flat)", periods.count { it.trips == 0 }))
    }

    private const val SIGNIFICANCE_T = 1.96
    private const val MOSTLY_SHORT_BETA = -0.5
    private const val SECONDS_PER_DAY = 86_400L
    private const val DAYS_PER_WEEK = 7L
}
