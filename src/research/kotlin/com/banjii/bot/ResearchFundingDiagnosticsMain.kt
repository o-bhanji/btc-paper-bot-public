package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import com.banjii.bot.research.FundingHistory
import com.banjii.bot.research.FundingHistoryFile
import java.io.File
import kotlin.math.sqrt

/**
 * Three measurements that can each kill a proposed strategy family outright, none of which involves
 * choosing a threshold.
 *
 * They exist because the obvious follow-ups to the two failed carry studies all require picking entry
 * and exit levels *after* seeing which coins won — four free parameters over 39 coins and a year of
 * data, which is how the previous five studies in this project produced results that evaporated. A
 * measurement cannot be overfitted, so these come first:
 *
 * 1. **Autocorrelation.** Does funding persist enough for a trend rule to exist at all? Near zero and
 *    the entire momentum family is dead regardless of thresholds. This is genuinely untested: the
 *    earlier "persistence" figure was the fraction of hours positive, which says nothing about
 *    clustering.
 * 2. **Break-even borrow rate.** For the 20 negative funders, the borrow cost at which the reverse
 *    trade stops working — rather than assuming one. A required rate can be checked against a real
 *    venue; an assumed rate cannot.
 * 3. **Delisted coins.** What funding did the 109 dead perps pay before they died? Measured from their
 *    real history rather than simulated from an attrition rate.
 *
 * Usage: ./gradlew runResearchFundingDiagnostics
 */
fun main() {
    val file = File(System.getenv("FUNDING_FILE")?.ifBlank { null } ?: DIAG_INPUT)
    val series = FundingHistoryFile.load(file)
    if (series.isEmpty()) {
        println("No data at $file — run runResearchFundingHistoryBackfill first.")
        return
    }

    val catalogue = CoinbaseInternationalPublicClient().perpetualInstruments()
    val delisted = catalogue.filter { it.isDelisted }.map { it.symbol }.toSet()
    println("=== FUNDING DIAGNOSTICS ===")
    println("  ${series.size} instruments, ${series.values.sumOf { it.hours }} hourly points")
    println()

    reportAutocorrelation(series, delisted)
    println()
    reportBreakEvenBorrow(series, delisted)
    println()
    reportDelistedBehaviour(series, delisted)
}

// ---------------------------------------------------------------------------------------------
// 1. Autocorrelation
// ---------------------------------------------------------------------------------------------

private fun reportAutocorrelation(
    series: Map<String, FundingHistory>,
    delisted: Set<String>,
) {
    val live = series.filterKeys { it !in delisted }.values.filter { it.hours >= MIN_DIAG_HOURS }
    println("1. AUTOCORRELATION — does funding cluster enough for a trend rule to exist?")
    println("   Lag correlations on hourly rates, plus consecutive non-overlapping 72h blocks.")
    println()
    println("   %-12s %8s %8s %8s %10s".format("asset", "lag24h", "lag72h", "lag168h", "block72h"))

    val rows =
        live.map { history ->
            DiagRow(
                asset = history.instrument.removeSuffix(PERP_TAIL),
                lag24 = autocorrelation(history.rates, LAG_24),
                lag72 = autocorrelation(history.rates, LAG_72),
                lag168 = autocorrelation(history.rates, LAG_168),
                block72 = blockAutocorrelation(history.rates, LAG_72),
            )
        }.sortedByDescending { it.block72 }

    rows.take(TOP_DIAG_ROWS).forEach { row ->
        println(
            "   %-12s %+7.3f %+7.3f %+7.3f %+9.3f".format(row.asset, row.lag24, row.lag72, row.lag168, row.block72),
        )
    }
    println("   ... ${rows.size} coins total")
    println()
    println(
        "   MEDIAN  lag24=%+.3f  lag72=%+.3f  lag168=%+.3f  block72=%+.3f".format(
            rows.map { it.lag24 }.median(),
            rows.map { it.lag72 }.median(),
            rows.map { it.lag168 }.median(),
            rows.map { it.block72 }.median(),
        ),
    )
    val tradeable = rows.count { it.block72 >= MEANINGFUL_CORRELATION }
    println("   Coins with block72 >= $MEANINGFUL_CORRELATION: $tradeable of ${rows.size}")
    println(
        if (tradeable < MIN_QUALIFYING_DIAG) {
            "   => Funding does not persist. A trend rule has nothing to lock onto; the momentum\n" +
                "      family is dead at any threshold, so no entry/exit levels need testing."
        } else {
            "   => Funding does cluster. A momentum variant is worth pre-registering blind, with\n" +
                "      one parameter set and its own holdout."
        },
    )
}

private class DiagRow(
    val asset: String,
    val lag24: Double,
    val lag72: Double,
    val lag168: Double,
    val block72: Double,
)

private fun autocorrelation(
    values: List<Double>,
    lag: Int,
): Double {
    if (values.size <= lag + 1) return 0.0
    return correlation(values.dropLast(lag), values.drop(lag))
}

/** Correlation between consecutive non-overlapping block means — what a trend rule actually rides. */
private fun blockAutocorrelation(
    values: List<Double>,
    block: Int,
): Double {
    val means = values.chunked(block).filter { it.size == block }.map { it.average() }
    if (means.size < MIN_BLOCKS) return 0.0
    return correlation(means.dropLast(1), means.drop(1))
}

private fun correlation(
    xs: List<Double>,
    ys: List<Double>,
): Double {
    val n = minOf(xs.size, ys.size)
    if (n < 2) return 0.0
    val mx = xs.take(n).average()
    val my = ys.take(n).average()
    var sxy = 0.0
    var sxx = 0.0
    var syy = 0.0
    for (i in 0 until n) {
        val dx = xs[i] - mx
        val dy = ys[i] - my
        sxy += dx * dy
        sxx += dx * dx
        syy += dy * dy
    }
    if (sxx <= 0.0 || syy <= 0.0) return 0.0
    return sxy / sqrt(sxx * syy)
}

// ---------------------------------------------------------------------------------------------
// 2. Break-even borrow
// ---------------------------------------------------------------------------------------------

private fun reportBreakEvenBorrow(
    series: Map<String, FundingHistory>,
    delisted: Set<String>,
) {
    println("2. BREAK-EVEN BORROW RATE — the reverse trade (long perp, short spot)")
    println("   Negative funding is collected by the long side. The question is not what borrow costs,")
    println("   it is what borrow rate this could afford. Caveat: perp funding and spot borrow are two")
    println("   prices for the same short demand, so a cheap borrow on a heavily-shorted coin is unlikely.")
    println()
    val rows =
        series.filterKeys { it !in delisted }.values
            .filter { it.hours >= MIN_DIAG_HOURS }
            .map { it.instrument.removeSuffix(PERP_TAIL) to -annualisedYield(it) }
            .filter { it.second > 0.0 }
            .sortedByDescending { it.second }
    if (rows.isEmpty()) {
        println("   No negative funders with enough history.")
        return
    }
    println("   %-12s %12s %14s %14s".format("asset", "collected", "breakEven", "for8pct"))
    rows.take(TOP_DIAG_ROWS).forEach { (asset, collected) ->
        val net = collected - ROUND_TRIP_FEES
        println(
            "   %-12s %+11.2f%% %13.2f%% %13.2f%%".format(
                asset,
                collected * DIAG_PERCENT,
                net * DIAG_PERCENT,
                (net - TARGET_RETURN) * DIAG_PERCENT,
            ),
        )
    }
    println("   ... ${rows.size} negative funders total")
    println("   'for8pct' is the highest borrow rate that still clears the 8% bar. Negative means never.")
}

// ---------------------------------------------------------------------------------------------
// 3. Delisted behaviour
// ---------------------------------------------------------------------------------------------

private fun reportDelistedBehaviour(
    series: Map<String, FundingHistory>,
    delisted: Set<String>,
) {
    val dead = series.filterKeys { it in delisted }.values.filter { it.hours >= MIN_DIAG_HOURS }
    val live = series.filterKeys { it !in delisted }.values.filter { it.hours >= MIN_DIAG_HOURS }
    println("3. DELISTED COINS — what did the dead pay before they died?")
    println("   Measured from the 109 real delisted histories, not simulated from an attrition rate.")
    println()
    if (dead.isEmpty()) {
        println("   No delisted instruments with enough history.")
        return
    }
    val deadLife = dead.map { annualisedYield(it) }
    val deadFinal = dead.map { annualisedYield(it, tail = FINAL_WINDOW_HOURS) }
    val liveLife = live.map { annualisedYield(it) }
    println("   %-28s %10s %10s".format("cohort", "median", "mean"))
    listOf(
        "delisted, whole life" to deadLife,
        "delisted, final 30 days" to deadFinal,
        "survivors, whole life" to liveLife,
    ).forEach { (label, values) ->
        println("   %-28s %+9.2f%% %+9.2f%%".format(label, values.median() * DIAG_PERCENT, values.average() * DIAG_PERCENT))
    }
    println()
    val attractive = deadFinal.count { it >= TARGET_RETURN }
    println("   Dead coins paying >= 8% in their final 30 days: $attractive of ${dead.size}")
    println(
        if (attractive > dead.size / TRAP_FRACTION) {
            "   => A real trap: coins paid well right up until they were force-closed."
        } else {
            "   => Not a trap: dying coins were not paying attractively before death, so the passive\n" +
                "      study's survivorship bias does not flatter it on this axis."
        },
    )
}

// ---------------------------------------------------------------------------------------------

private fun annualisedYield(
    history: FundingHistory,
    tail: Int? = null,
): Double {
    val rates = if (tail != null && history.hours > tail) history.rates.takeLast(tail) else history.rates
    if (rates.isEmpty()) return 0.0
    return rates.sum() / (rates.size / DIAG_ANNUAL_HOURS)
}

private fun List<Double>.median(): Double {
    if (isEmpty()) return 0.0
    val sorted = sorted()
    return sorted[sorted.size / 2]
}

private const val DIAG_INPUT = "build/research/funding-history.jsonl"
private const val PERP_TAIL = "-PERP"
private const val DIAG_ANNUAL_HOURS = 8_760.0
private const val DIAG_PERCENT = 100.0
private const val MIN_DIAG_HOURS = 720
private const val LAG_24 = 24
private const val LAG_72 = 72
private const val LAG_168 = 168
private const val MIN_BLOCKS = 8
private const val TOP_DIAG_ROWS = 12
private const val MEANINGFUL_CORRELATION = 0.20
private const val MIN_QUALIFYING_DIAG = 10
private const val ROUND_TRIP_FEES = 0.0056
private const val TARGET_RETURN = 0.08
private const val FINAL_WINDOW_HOURS = 720
private const val TRAP_FRACTION = 4
