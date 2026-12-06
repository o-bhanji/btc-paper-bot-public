package com.banjii.bot

import com.banjii.bot.backtest.FuturesExitReplayHarness
import com.banjii.bot.config.FuturesTpSlConfig
import com.banjii.bot.config.FuturesTpSlMode
import com.banjii.bot.execution.futures.FuturesTpSlPolicyEngine
import com.banjii.bot.model.MarketRegime
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Fidelity gate for [FuturesExitReplayHarness]: replays real round trips through the deployed exit
 * path and compares the replayed P&L to what those trades actually earned.
 *
 * The gate exists because every prior futures conclusion in this repo came from a hand-written
 * approximation of the exit geometry that was never checked against fills. The harness is only
 * usable for research if it clears this.
 *
 * Input is a JSON array produced by the prep step, each element carrying the real entry price, the
 * realised percent, the recorded price path, and the entry regime/range bias.
 *
 * Usage: REPLAY_INPUT=/path/to/replay_input.json ./gradlew runFuturesExitFidelity
 */
object FuturesExitFidelityMain {
    data class Trip(
        val sym: String,
        val side: String,
        val entryPrice: Double,
        val realisedPercent: Double,
        val hours: Double,
        val kind: String,
        val regime: String,
        val rangeBias: String?,
        val prices: List<Double>,
    )

    /** Mirrors the FUTURES_TPSL_* block in infra/lambda.tf, not the library defaults. */
    private val deployedConfig =
        FuturesTpSlConfig(
            enabled = true,
            mode = FuturesTpSlMode.RUNNER_ONLY,
            tp1TriggerPercent = 1.2,
            partialTpFractionPercent = 50.0,
            preTp1ProfitLockTriggerPercent = 0.30,
            preTp1ProfitLockStopOffsetPercent = 0.08,
            rangeNeutralPreTp1ProfitLockEnabled = true,
            rangeNeutralPreTp1ProfitLockTriggerPercent = 0.35,
            rangeDriftContinuationPreTp1ProfitLockEnabled = true,
            rangeDriftContinuationPreTp1ProfitLockTriggerPercent = 0.30,
            rangeDriftReversalPreTp1ProfitLockEnabled = true,
            rangeDriftReversalPreTp1ProfitLockTriggerPercent = 0.30,
            rangeDriftPreRunnerProfitLockEnabled = true,
            rangeDriftPreRunnerProfitLockTriggerPercent = 0.60,
            rangeDriftPreRunnerProfitLockStopPercent = 0.25,
        )

    /** Account-specific historical notes omitted from the public source. */
    private val stopPercent: Double = System.getenv("STOP_PERCENT")?.toDoubleOrNull() ?: DEPLOYED_BASE_STOP_PERCENT

    @JvmStatic
    fun main(args: Array<String>) {
        val path = System.getenv("REPLAY_INPUT") ?: args.firstOrNull()
        require(!path.isNullOrBlank()) { "Set REPLAY_INPUT to the prepared replay JSON" }

        val trips: List<Trip> = jacksonObjectMapper().readValue(File(path))
        val harness = FuturesExitReplayHarness()

        val rows =
            trips.map { trip ->
                val result =
                    harness.replay(
                        entry =
                            FuturesExitReplayHarness.Entry(
                                side =
                                    if (trip.side == "LONG") {
                                        FuturesTpSlPolicyEngine.Side.LONG
                                    } else {
                                        FuturesTpSlPolicyEngine.Side.SHORT
                                    },
                                regime =
                                    runCatching { MarketRegime.valueOf(trip.regime) }
                                        .getOrDefault(MarketRegime.RANGE),
                                entryPrice = trip.entryPrice,
                                positionSize = 1.0,
                                initialStopPercent = stopPercent,
                                entryRangeBias = trip.rangeBias,
                            ),
                        prices = trip.prices,
                        config = deployedConfig,
                    )
                trip to result
            }

        printBreakdowns(rows)
        worstDisagreements(rows)
    }

    private fun printBreakdowns(rows: List<Pair<Trip, FuturesExitReplayHarness.Result>>) {
        report("ALL TRIPS", rows)
        println()
        listOf("LONG", "SHORT").forEach { side ->
            report("side = $side", rows.filter { it.first.side == side })
        }
        println()
        rows.map { it.first.sym }.distinct().sorted().forEach { sym ->
            report("asset = $sym", rows.filter { it.first.sym == sym })
        }
        println()
        rows.map { it.second.exitReason }.distinct().sorted().forEach { reason ->
            report("replayed exit = $reason", rows.filter { it.second.exitReason == reason })
        }
        println()
        rows.map { it.first.kind }.distinct().sorted().forEach { kind ->
            report("real exit kind = $kind", rows.filter { it.first.kind == kind })
        }
        println()
        // Range bias gates the trailing policies, so a trip that reached replay without one cannot
        // trail. Split on it to separate a real exit-model gap from missing harness input.
        rows.map { it.first.rangeBias }.distinct().sortedBy { it ?: "" }.forEach { bias ->
            report("entryRangeBias = ${bias ?: "MISSING"}", rows.filter { it.first.rangeBias == bias })
        }
        println()
        listOf("protection-stop", "trailing-stop").forEach { exit ->
            val subset = rows.filter { it.second.exitReason == exit }
            val missing = subset.count { it.first.rangeBias == null }
            println("$exit: $missing of ${subset.size} had no entryRangeBias")
        }
        println()
    }

    @Suppress("LongMethod")
    private fun report(
        label: String,
        rows: List<Pair<Trip, FuturesExitReplayHarness.Result>>,
    ) {
        if (rows.size < MIN_ROWS) {
            println("%-28s n=%-4d (too few)".format(label, rows.size))
            return
        }
        val real = rows.map { it.first.realisedPercent }
        val sim = rows.map { it.second.pnlPercent }
        val errors = rows.map { it.second.pnlPercent - it.first.realisedPercent }
        val bias = errors.average()
        val medianAbs = errors.map { abs(it) }.sorted()[errors.size / 2]
        val agreeDirection = rows.count { (it.second.pnlPercent > 0) == (it.first.realisedPercent > 0) }

        val format =
            "%-28s n=%-4d real %+7.3f%%  sim %+7.3f%%  bias %+7.3f%%  " +
                "medAbsErr %6.3f%%  corr %+5.2f  dir %5.1f%%"
        println(
            format.format(
                label,
                rows.size,
                real.average(),
                sim.average(),
                bias,
                medianAbs,
                correlation(real, sim),
                PERCENT * agreeDirection / rows.size,
            ),
        )
    }

    private fun worstDisagreements(rows: List<Pair<Trip, FuturesExitReplayHarness.Result>>) {
        println("TEN WORST PER-TRADE DISAGREEMENTS")
        println(
            "  %-8s %-6s %-22s %9s %9s %9s  %s".format(
                "asset",
                "side",
                "real exit kind",
                "real",
                "sim",
                "error",
                "replayed exit",
            ),
        )
        rows.sortedByDescending { abs(it.second.pnlPercent - it.first.realisedPercent) }
            .take(WORST_N)
            .forEach { (trip, result) ->
                println(
                    "  %-8s %-6s %-22s %+8.3f%% %+8.3f%% %+8.3f%%  %s".format(
                        trip.sym,
                        trip.side,
                        trip.kind,
                        trip.realisedPercent,
                        result.pnlPercent,
                        result.pnlPercent - trip.realisedPercent,
                        result.exitReason,
                    ),
                )
            }
    }

    private fun correlation(
        a: List<Double>,
        b: List<Double>,
    ): Double {
        val ma = a.average()
        val mb = b.average()
        val cov = a.indices.sumOf { (a[it] - ma) * (b[it] - mb) }
        val va = a.sumOf { (it - ma) * (it - ma) }
        val vb = b.sumOf { (it - mb) * (it - mb) }
        if (va <= 0.0 || vb <= 0.0) return Double.NaN
        return cov / sqrt(va * vb)
    }

    private const val DEPLOYED_BASE_STOP_PERCENT = 1.5
    private const val PERCENT = 100.0
    private const val MIN_ROWS = 3
    private const val WORST_N = 10
}
