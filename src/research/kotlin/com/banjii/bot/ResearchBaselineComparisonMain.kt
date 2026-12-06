package com.banjii.bot

import com.banjii.bot.research.PriceSeries
import com.banjii.bot.research.PriceSeriesBenchmark
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.io.File
import java.time.Instant

/**
 * Was running the bot better than not running it?
 *
 * Every study so far has asked whether one trade beat another. None has asked the question an owner
 * actually cares about: against the obvious alternatives, did any of this machinery earn its keep?
 *
 * Four columns, all as simple percent of a fixed notional so they are directly comparable:
 *
 *  - **bot** — what the real trades netted, fees already paid
 *  - **long same windows** — being simply long during exactly the hours the bot chose to be exposed.
 *    Isolates direction and exit choice from timing: same exposure, no opinion about which way.
 *  - **buy and hold** — one entry at the start, one exit at the end, exposed the whole time
 *  - **flat** — zero, by definition, and it never loses a fee
 *
 * All four are unlevered. Leverage multiplies the bot column in both directions and leaves buy and
 * hold alone, so it changes the magnitude of any gap here, never its sign.
 *
 * Usage: NEUTRAL_INPUT=/path/to/neutral_input.json ./gradlew runResearchBaselines
 */
object ResearchBaselineComparisonMain {
    data class TripRow(
        val symbol: String,
        val side: String,
        val openedAt: Long,
        val closedAt: Long,
        val netPercent: Double,
        val kind: String,
    ) {
        val opened: Instant get() = Instant.ofEpochSecond(openedAt)
        val closed: Instant get() = Instant.ofEpochSecond(closedAt)
        val heldHours: Double get() = (closedAt - openedAt) / SECONDS_PER_HOUR
    }

    data class Input(val trips: List<TripRow>, val series: Map<String, PriceSeries>)

    data class AssetResult(
        val symbol: String,
        val trips: Int,
        val windowDays: Double,
        val timeInMarketPercent: Double,
        val bot: Double,
        val longSameWindows: Double?,
        val shortSameWindows: Double?,
        val buyAndHold: Double?,
        val feesPaid: Double,
    )

    @JvmStatic
    fun main(args: Array<String>) {
        val path = System.getenv("NEUTRAL_INPUT") ?: args.firstOrNull()
        require(!path.isNullOrBlank()) { "Set NEUTRAL_INPUT to the prepared research JSON" }
        val input: Input = jacksonObjectMapper().readValue(File(path))
        val benchmark = PriceSeriesBenchmark(input.series, roundTripCostPercent)

        val results =
            input.trips.groupBy { it.symbol }.toSortedMap()
                .map { (symbol, trips) -> evaluate(symbol, trips, benchmark) }

        printTable(results)
        printTotals(results, input.trips)
    }

    private fun evaluate(
        symbol: String,
        trips: List<TripRow>,
        benchmark: PriceSeriesBenchmark,
    ): AssetResult {
        val start = trips.minOf { it.opened }
        val end = trips.maxOf { it.closed }
        val windowHours = (end.epochSecond - start.epochSecond) / SECONDS_PER_HOUR
        val heldHours = trips.sumOf { it.heldHours }

        // Same windows, same fees, one fixed directional opinion. These are the honest controls:
        // they hold the bot's timing constant and vary only the direction call.
        val longSameWindows = sameWindows(symbol, trips, benchmark, "LONG")
        val shortSameWindows = sameWindows(symbol, trips, benchmark, "SHORT")

        return AssetResult(
            symbol = symbol,
            trips = trips.size,
            windowDays = windowHours / HOURS_PER_DAY,
            timeInMarketPercent = PERCENT * heldHours / windowHours,
            bot = trips.sumOf { it.netPercent },
            longSameWindows = longSameWindows,
            shortSameWindows = shortSameWindows,
            buyAndHold = benchmark.moveOver(symbol, start, end, "LONG"),
            feesPaid = trips.size * roundTripCostPercent,
        )
    }

    private fun sameWindows(
        symbol: String,
        trips: List<TripRow>,
        benchmark: PriceSeriesBenchmark,
        side: String,
    ): Double? =
        trips.mapNotNull { benchmark.moveOver(symbol, it.opened, it.closed, side) }
            .takeIf { it.size == trips.size }
            ?.sum()

    private fun printTable(results: List<AssetResult>) {
        println("=== DID RUNNING THE BOT BEAT NOT RUNNING IT? ===")
        println("Unlevered, simple percent of a fixed notional. Fees paid by every column that trades.")
        println()
        println(
            "  %-8s %6s %7s %8s %10s %10s %10s %10s".format(
                "asset",
                "trips",
                "days",
                "in mkt",
                "BOT",
                "long same",
                "short same",
                "buy+hold",
            ),
        )
        results.forEach { println(row(it)) }
    }

    private fun row(result: AssetResult): String =
        "  %-8s %6d %7.1f %7.1f%% %+9.2f%% %s %s %s".format(
            result.symbol,
            result.trips,
            result.windowDays,
            result.timeInMarketPercent,
            result.bot,
            percentOrDash(result.longSameWindows),
            percentOrDash(result.shortSameWindows),
            percentOrDash(result.buyAndHold),
        )

    private fun percentOrDash(value: Double?): String = value?.let { "%+9.2f%%".format(it) } ?: "%10s".format("-")

    private fun printTotals(
        results: List<AssetResult>,
        trips: List<TripRow>,
    ) {
        val bot = results.sumOf { it.bot }
        val fees = results.sumOf { it.feesPaid }
        val longSame = results.mapNotNull { it.longSameWindows }.sum()
        val shortSame = results.mapNotNull { it.shortSameWindows }.sum()
        val hold = results.mapNotNull { it.buyAndHold }.sum()

        println()
        println("=== TOTALS ACROSS ALL FOUR ASSETS ===")
        println(
            "  bot                  %+8.2f%%   (%d trips, %.2f%% paid in fees)"
                .format(bot, trips.size, fees),
        )
        println("  long, same windows   %+8.2f%%   bot's timing, always long".format(longSame))
        println("  short, same windows  %+8.2f%%   bot's timing, always short".format(shortSame))
        println("  buy and hold         %+8.2f%%   one entry, one exit, exposed throughout".format(hold))
        println("  flat                 %+8.2f%%   never traded, never paid a fee".format(0.0))
        println()
        println("  bot minus buy+hold   %+8.2f%%".format(bot - hold))
        println("  bot minus long-same  %+8.2f%%".format(bot - longSame))
        println(
            "  bot minus short-same %+8.2f%%   <- the real test: beating a fixed short with the same timing"
                .format(bot - shortSame),
        )
        println(
            "  gross before fees    %+8.2f%%   fees were %.0f%% of it"
                .format(bot + fees, PERCENT * fees / (bot + fees)),
        )
        printExecutionCaveat(trips.size, bot, shortSame)
    }

    /**
     * The same-window controls are reconstructed from candle prices, and candles are not fills. A
     * strategy actually trading those 189 windows would pay entry and exit slippage on every one of
     * them, which the reconstruction never charges. Buy-and-hold escapes this almost entirely — it
     * trades once — so it is the more trustworthy comparison of the three.
     */
    private fun printExecutionCaveat(
        trips: Int,
        bot: Double,
        shortSame: Double,
    ) {
        val drag = trips * RECONSTRUCTION_BIAS_PERCENT
        println()
        println("  The same-window controls are candle-based and never slip. Measured against real")
        println(
            "  fills, reconstruction runs %+.3f%% per trade optimistic, so trading those %d"
                .format(RECONSTRUCTION_BIAS_PERCENT, trips),
        )
        println("  windows for real would cost roughly %.1f%% more than shown.".format(drag))
        println(
            "  Adjusted, short-same lands near %+.2f%% and the bot's margin over it near %+.2f%%."
                .format(shortSame - drag, bot - (shortSame - drag)),
        )
        println("  This is an estimate applied to a hypothetical, not a measurement. Buy-and-hold")
        println("  trades once and is barely affected, which makes it the soundest baseline here.")
    }

    /** Account-specific historical notes omitted from the public source. */
    private val roundTripCostPercent: Double =
        System.getenv("ROUND_TRIP_COST_PERCENT")?.toDoubleOrNull() ?: MEASURED_ROUND_TRIP_COST_PERCENT

    /** From runResearchHoldTrajectory: candle-reconstructed exits beat realised P&L by this much. */
    private const val RECONSTRUCTION_BIAS_PERCENT = 0.116
    private const val MEASURED_ROUND_TRIP_COST_PERCENT = 0.0598
    private const val PERCENT = 100.0
    private const val SECONDS_PER_HOUR = 3600.0
    private const val HOURS_PER_DAY = 24.0
}
