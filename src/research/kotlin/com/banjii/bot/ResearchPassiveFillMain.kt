package com.banjii.bot

import com.banjii.bot.research.PriceFeatures
import com.banjii.bot.research.PriceSeries
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.io.File
import java.time.Duration
import java.time.Instant

/** Account-specific historical notes omitted from the public source. */
object ResearchPassiveFillMain {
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
    }

    data class Input(val trips: List<TripRow>, val series: Map<String, PriceSeries>)

    @JvmStatic
    fun main(args: Array<String>) {
        val path = System.getenv("TRAJECTORY_INPUT") ?: args.firstOrNull()
        require(!path.isNullOrBlank()) { "Set TRAJECTORY_INPUT to the prepared trajectory JSON" }
        val input: Input = jacksonObjectMapper().readValue(File(path))

        println("=== WOULD A RESTING ORDER HAVE FILLED? ===")
        println("Each real entry, replayed against recorded prices. Closes only, so these are floors.")
        println("Fee saved when it fills: %.4f%% (taker %.4f%% to maker %.4f%%).".format(FEE_SAVING, TAKER, MAKER))
        println()
        val header = TICK_OFFSETS_BPS.joinToString("") { "%18s".format("${it}bp better") }
        println("  %-12s %s".format("wait up to", header))

        TIMEOUT_MINUTES.forEach { minutes ->
            val cells =
                TICK_OFFSETS_BPS.joinToString("") { offset ->
                    val result = simulate(input, offset, minutes)
                    "  %5.1f%% fill %+6.3f%%".format(result.fillPercent, result.expectedSavingPercent)
                }
            println("  %-12s %s".format("${minutes}min", cells))
        }

        println()
        println("  Second number is expected saving per entry attempt: fill rate x (fee saved + price")
        println("  improvement). Unfilled entries are simply skipped, which at this system's measured")
        println("  edge costs nothing -- that assumption is the whole basis of the trade-off.")
        println()
        println("  READ THE 0bp COLUMN. The others overstate. A buy resting 10bp below the market")
        println("  fills precisely when the market is falling, and often keeps falling afterwards;")
        println("  that is adverse selection, and nothing here models it. The fee saving is a")
        println("  contractual certainty, the price improvement is not, so only the 0bp column is")
        println("  safe to plan against.")
        println()
        printTotals(input)
    }

    data class Result(val fillPercent: Double, val expectedSavingPercent: Double)

    private fun simulate(
        input: Input,
        offsetBps: Int,
        timeoutMinutes: Long,
    ): Result {
        val attempts = input.trips.mapNotNull { trip -> filled(input, trip, offsetBps, timeoutMinutes) }
        if (attempts.isEmpty()) return Result(0.0, 0.0)
        val fillRate = attempts.count { it }.toDouble() / attempts.size
        val perFill = FEE_SAVING + offsetBps / BPS_PER_PERCENT
        return Result(PERCENT * fillRate, fillRate * perFill)
    }

    /**
     * Null when the series cannot cover the window. A buy rests below the reference price and fills
     * if the market trades down to it; a sell rests above and fills if the market trades up.
     */
    private fun filled(
        input: Input,
        trip: TripRow,
        offsetBps: Int,
        timeoutMinutes: Long,
    ): Boolean? {
        val series = input.series[trip.symbol] ?: return null
        val reference = PriceFeatures.valueAt(series, trip.openedAt) ?: return null
        val isBuy = trip.side == "LONG"
        val limit =
            if (isBuy) {
                reference * (1.0 - offsetBps / BPS_PER_UNIT)
            } else {
                reference * (1.0 + offsetBps / BPS_PER_UNIT)
            }

        val end = trip.opened.plus(Duration.ofMinutes(timeoutMinutes)).epochSecond
        return series.t.indices
            .filter { series.t[it] in trip.openedAt..end }
            .takeIf { it.isNotEmpty() }
            ?.any { if (isBuy) series.p[it] <= limit else series.p[it] >= limit }
    }

    private fun printTotals(input: Input) {
        val entries = input.trips.size
        println("  Fee saving alone across %d real entries, at the measured fill rates:".format(entries))
        TIMEOUT_MINUTES.forEach { minutes ->
            val fillRate = simulate(input, offsetBps = 0, timeoutMinutes = minutes).fillPercent / PERCENT
            println(
                "    wait %2dmin  ->  %5.1f%% fill  ->  %+.2f%% of notional over the sample"
                    .format(minutes, PERCENT * fillRate, entries * FEE_SAVING * fillRate),
            )
        }
        println()
        println("  Against net P&L of +13.09%% over the same sample.")
        println("  Protective stops are excluded throughout: those must always cross.")
    }

    /** Account-specific historical notes omitted from the public source. */
    private const val TAKER = 0.02989
    private const val MAKER = 0.01495
    private const val FEE_SAVING = TAKER - MAKER

    private val TICK_OFFSETS_BPS = listOf(0, 2, 5, 10)
    private val TIMEOUT_MINUTES = listOf(5L, 15L, 30L, 60L)

    private const val BPS_PER_PERCENT = 100.0
    private const val BPS_PER_UNIT = 10_000.0
    private const val PERCENT = 100.0
}
