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
 * Where inside a hold does a trade stand against the market?
 *
 * Measuring only at exit cannot separate two very different diagnoses, and the whole entry-versus-
 * exit question turns on which one is true:
 *
 *  - the trades are never ahead of the market — entry has no edge, and no exit change rescues it
 *  - the trades go ahead and give it back — entry is fine and the exit is destroying the edge
 *
 * Every earlier attempt at this was unanswerable because the ruler was a fixed 4h horizon whose
 * median error against real P&L was 0.433%, larger than the effects being sought. The market-neutral
 * benchmark resolves 0.116%, so the question is now askable.
 *
 * Two checkpoint families, both keeping the population fixed so rows are comparable:
 *  - **elapsed fractions** — the same relative point of every hold, short trades and long ones alike
 *  - **fixed horizons, capped at exit** — literally "what if this had been closed by then"
 *
 * Deliberately no "best point during the hold" statistic: the maximum over a path is biased upward
 * by construction and would invent a give-back that is not there.
 *
 * Usage: TRAJECTORY_INPUT=/path/to/trajectory_input.json ./gradlew runResearchHoldTrajectory
 */
object ResearchHoldTrajectoryMain {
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
        val heldSeconds: Long get() = closedAt - openedAt
    }

    data class Input(val trips: List<TripRow>, val series: Map<String, PriceSeries>)

    /** @property at resolves the checkpoint instant for a given trip. */
    data class Checkpoint(val label: String, val at: (TripRow) -> Instant)

    @JvmStatic
    fun main(args: Array<String>) {
        val path = System.getenv("TRAJECTORY_INPUT") ?: args.firstOrNull()
        require(!path.isNullOrBlank()) { "Set TRAJECTORY_INPUT to the prepared trajectory JSON" }
        val input: Input = jacksonObjectMapper().readValue(File(path))
        val benchmark = PriceSeriesBenchmark(input.series, roundTripCostPercent)

        val checkpoints = elapsedFractionCheckpoints() + fixedHorizonCheckpoints()
        val trips = input.trips.filter { trip -> checkpoints.all { resolvable(trip, it, benchmark) } }

        printHeader(input.trips.size, trips.size)
        printReconciliation(trips, benchmark)

        println("=== ELAPSED FRACTION OF HOLD ===")
        printTable(trips, elapsedFractionCheckpoints(), benchmark)
        println()
        println("=== FIXED HORIZON, CAPPED AT ACTUAL EXIT ===")
        printTable(trips, fixedHorizonCheckpoints(), benchmark)
        println()
        printBySide(trips, benchmark)
    }

    private fun elapsedFractionCheckpoints(): List<Checkpoint> =
        HOLD_FRACTIONS.map { fraction ->
            Checkpoint("%.0f%% of hold".format(fraction * PERCENT)) { trip ->
                trip.opened.plusSeconds((trip.heldSeconds * fraction).toLong())
            }
        }

    private fun fixedHorizonCheckpoints(): List<Checkpoint> =
        HORIZON_MINUTES.map { minutes ->
            Checkpoint("%3dmin or exit".format(minutes)) { trip ->
                minOf(trip.opened.plus(Duration.ofMinutes(minutes)), trip.closed)
            }
        } + Checkpoint("exit") { it.closed }

    private fun resolvable(
        trip: TripRow,
        checkpoint: Checkpoint,
        benchmark: PriceSeriesBenchmark,
    ): Boolean =
        ownReturn(trip, checkpoint, benchmark) != null &&
            benchmark.over(trip.opened, checkpoint.at(trip), trip.symbol, trip.side).isNotEmpty()

    /**
     * Reconstructed from the recorded series at both ends rather than from the entry fill, so the
     * traded asset and its peers are measured the same way. [printReconciliation] quantifies what
     * that costs against the real fills.
     */
    private fun ownReturn(
        trip: TripRow,
        checkpoint: Checkpoint,
        benchmark: PriceSeriesBenchmark,
    ): Double? = benchmark.moveOver(trip.symbol, trip.opened, checkpoint.at(trip), trip.side)

    private fun neutralAt(
        trips: List<TripRow>,
        checkpoint: Checkpoint,
        benchmark: PriceSeriesBenchmark,
    ): MarketNeutralOutcome.Result<TripRow> {
        val observations =
            trips.mapNotNull { trip ->
                ownReturn(trip, checkpoint, benchmark)?.let { own ->
                    MarketNeutralOutcome.Observation(
                        item = trip,
                        symbol = trip.symbol,
                        windowStart = trip.opened,
                        windowEnd = checkpoint.at(trip),
                        side = trip.side,
                        rawOutcome = own,
                    )
                }
            }
        return MarketNeutralOutcome.neutralise(observations, benchmark)
    }

    private fun printHeader(
        total: Int,
        retained: Int,
    ) {
        println("=== WITHIN-HOLD MARKET-NEUTRAL TRAJECTORY ===")
        println("$retained of $total trips resolve at every checkpoint; the population is identical")
        println("on every row below, so the rows are directly comparable.")
        println()
    }

    /**
     * The series reconstruction is not the real trade: entries fill at a price, not at a candle. If
     * the reconstructed exit disagrees badly with realised P&L, the trajectory describes something
     * other than what happened, and the whole study is void.
     */
    private fun printReconciliation(
        trips: List<TripRow>,
        benchmark: PriceSeriesBenchmark,
    ) {
        val exit = Checkpoint("exit") { it.closed }
        val errors =
            trips.mapNotNull { trip ->
                ownReturn(trip, exit, benchmark)?.let { it - trip.netPercent }
            }
        val summary = OutcomeStatistics.summarise(errors) ?: return
        println("RECONCILIATION — reconstructed exit minus realised P&L")
        println(
            "  mean %+.3f%%  sd %.3f%%".format(summary.mean, summary.standardDeviation),
        )
        println("  Candle prices are not fill prices, so the reconstruction is optimistic by this")
        println("  much at every checkpoint. Subtract it to read absolute levels: the exit row then")
        println("  lands on the realised-P&L figure. What this study establishes is the SHAPE across")
        println("  rows, which the bias shifts but does not tilt — assuming exiting early would have")
        println("  cost similar slippage, which is reasonable and unverifiable.")
        println()
    }

    private fun printTable(
        trips: List<TripRow>,
        checkpoints: List<Checkpoint>,
        benchmark: PriceSeriesBenchmark,
    ) {
        println(
            "  %-16s %5s %9s %9s %9s %7s %8s"
                .format("checkpoint", "n", "raw", "benchmark", "neutral", "t", "beat mkt"),
        )
        checkpoints.forEach { checkpoint ->
            val rows = neutralAt(trips, checkpoint, benchmark).neutralised
            val neutral = OutcomeStatistics.summarise(rows.map { it.neutralOutcome }) ?: return@forEach
            val raw = rows.map { it.rawOutcome }.average()
            val mark = rows.map { it.benchmark }.average()
            println(
                "  %-16s %5d %+8.3f%% %+8.3f%% %+8.3f%% %+7.2f %7.1f%%".format(
                    checkpoint.label,
                    neutral.n,
                    raw,
                    mark,
                    neutral.mean,
                    neutral.tStatistic,
                    neutral.winRatePercent,
                ),
            )
        }
    }

    private fun printBySide(
        trips: List<TripRow>,
        benchmark: PriceSeriesBenchmark,
    ) {
        listOf("LONG", "SHORT").forEach { side ->
            println("=== $side ONLY, FIXED HORIZON ===")
            printTable(trips.filter { it.side == side }, fixedHorizonCheckpoints(), benchmark)
            println()
        }
    }

    /** Account-specific historical notes omitted from the public source. */
    private val roundTripCostPercent: Double =
        System.getenv("ROUND_TRIP_COST_PERCENT")?.toDoubleOrNull() ?: MEASURED_ROUND_TRIP_COST_PERCENT

    /** The same relative point of every hold, so a 20-minute trade and a two-day one line up. */
    private val HOLD_FRACTIONS = listOf(0.10, 0.25, 0.50, 0.75, 1.00)

    /** Clock horizons spanning the 2.31h median hold, capped at each trade's real exit. */
    private val HORIZON_MINUTES = listOf(15L, 30L, 60L, 120L, 240L)

    private const val MEASURED_ROUND_TRIP_COST_PERCENT = 0.0598
    private const val PERCENT = 100.0
}
