package com.banjii.bot

import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.exchange.coinbase.CoinbaseExchangePublicClient
import com.banjii.bot.research.CarryRuleSimulator
import com.banjii.bot.research.CarryTrips
import com.banjii.bot.research.FundingHistoryFile
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * What it cost to be holding a carry position when the perpetual was delisted.
 *
 * Criteria are fixed in `plans/carry-delisting-severity-v1.md` and were written before a single spot
 * return was read. This file produces numbers; that document decides what they mean.
 *
 * `carry-quality-tier-v1.md` established the **frequency**: of 105 perps that died in the year, the rule
 * was still holding 32 of them. The other 66 exited cleanly first, because funding falling below zero
 * and a coin dying are largely the same event. This study supplies the missing half — **severity**.
 *
 * At the delisting the short is force-closed, the spot and perp price legs cancel exactly, and accrued
 * funding is banked. What remains is unhedged spot in a coin that just lost its perp market, so the cost
 * is entirely the spot return between the delisting and the sale.
 *
 * Read-only. Public spot candles and a local file; no credentials, no orders.
 *
 * Usage:
 *   ./gradlew runResearchCarryDelistingSeverity
 */
fun main() {
    val inputPath = System.getenv("FUNDING_FILE")?.ifBlank { null } ?: SEVERITY_INPUT

    println("=== CARRY DELISTING SEVERITY ===")
    println("Pre-registration: plans/carry-delisting-severity-v1.md")
    println("Assumes no advance warning and a next-cycle sale — conservative, real delistings are announced.")
    println()

    val history = FundingHistoryFile.load(File(inputPath))
    if (history.isEmpty()) {
        println("  No data at $inputPath — run runResearchFundingHistoryTableDump first.")
        return
    }

    val archiveEnd = history.values.mapNotNull { it.times.lastOrNull() }.maxOrNull() ?: Instant.EPOCH
    val caught =
        CarryRuleSimulator.simulateAll(history, CARRY_RULE)
            .filter { it.openAtEnd != null && Duration.between(it.lastTime, archiveEnd).toDays() > TERMINAL_DAYS }
            .sortedByDescending { it.openAtEnd!!.fundingAccrued }

    println("  ${caught.size} positions were open when their contract died")
    println()

    val candles = CoinbaseExchangePublicClient()
    val measured = caught.mapNotNull { coin -> measure(coin, candles) }
    reportPositions(measured)
    println()
    reportVerdict(measured, caught)
}

// ---------------------------------------------------------------------------------------------
// Measurement
// ---------------------------------------------------------------------------------------------

private class Severity(
    val asset: String,
    val died: Instant,
    val accrued: Double,
    val spotMoves: Map<Int, Double>,
) {
    fun net(horizonDays: Int): Double? = spotMoves[horizonDays]?.let { accrued + it }
}

/**
 * Null when the spot market no longer exists, which is not a zero and is never imputed — a missing price
 * is missing, and inventing it would fabricate the number the study exists to find.
 */
private fun measure(
    coin: CarryTrips,
    candles: CoinbaseExchangePublicClient,
): Severity? {
    val open = coin.openAtEnd ?: return null
    val died = coin.lastTime
    val closes =
        runCatching {
            candles.dailyCloses(coin.asset, died, died.plusSeconds(LOOKAHEAD_DAYS * SECONDS_PER_DAY))
        }.getOrNull().orEmpty()
    val base =
        closes.entries
            .minByOrNull { it.key }
            ?.takeIf { it.key >= died.minusSeconds(SECONDS_PER_DAY) }
    val moves =
        base?.let { anchor ->
            HORIZONS.mapNotNull { days ->
                val target = died.plusSeconds(days * SECONDS_PER_DAY)
                closes.entries
                    .filter { it.key >= target }
                    .minByOrNull { it.key }
                    ?.let { days to (it.value / anchor.value - 1.0) }
            }.toMap()
        }.orEmpty()
    return Severity(coin.asset, died, open.fundingAccrued, moves).takeIf { moves.isNotEmpty() }
}

// ---------------------------------------------------------------------------------------------
// Reporting
// ---------------------------------------------------------------------------------------------

private fun reportPositions(measured: List<Severity>) {
    println("  PER POSITION — spot return after the perp died, and the net once funding is counted")
    println(
        "    %-11s %-11s %9s %9s %9s %9s %10s".format(
            "coin",
            "died",
            "accrued",
            "spot 1d",
            "spot 7d",
            "spot 30d",
            "net 1d",
        ),
    )
    measured.forEach { row ->
        println(
            "    %-11s %-11s %+8.2f%% %+8.2f%% %+8.2f%% %+8.2f%% %+9.2f%%".format(
                row.asset,
                row.died.toString().take(DATE_CHARS_SEV),
                row.accrued * PERCENT_SEV,
                (row.spotMoves[PRIMARY_HORIZON] ?: Double.NaN) * PERCENT_SEV,
                (row.spotMoves[ROBUSTNESS_HORIZON] ?: Double.NaN) * PERCENT_SEV,
                (row.spotMoves[MONTH_HORIZON] ?: Double.NaN) * PERCENT_SEV,
                (row.net(PRIMARY_HORIZON) ?: Double.NaN) * PERCENT_SEV,
            ),
        )
    }
}

private fun reportVerdict(
    measured: List<Severity>,
    caught: List<CarryTrips>,
) {
    val totalAccrued = caught.sumOf { it.openAtEnd?.fundingAccrued ?: 0.0 }
    val coverage = if (totalAccrued == 0.0) 0.0 else measured.sumOf { it.accrued } / totalAccrued

    println("  VERDICT AGAINST THE PRE-REGISTERED CRITERIA")
    println(
        "    measurable %d of %d positions, %.1f%% of accrued exposure".format(
            measured.size,
            caught.size,
            coverage * PERCENT_SEV,
        ),
    )
    println()
    reportHorizons(measured)
    println()
    reportCriteria(measured, caught, coverage)
}

/** One row per exit horizon: what the leftover spot leg did, and what it nets against funding. */
private fun reportHorizons(measured: List<Severity>) {
    HORIZONS.forEach { days ->
        val nets = measured.mapNotNull { it.net(days) }.sorted()
        if (nets.isEmpty()) return@forEach
        val spot = measured.mapNotNull { it.spotMoves[days] }
        println(
            "    %2dd  mean spot %+7.2f%%   mean net %+7.2f%%   median net %+7.2f%%   %d of %d positive".format(
                days,
                spot.average() * PERCENT_SEV,
                nets.average() * PERCENT_SEV,
                nets[nets.size / 2] * PERCENT_SEV,
                nets.count { it > 0.0 },
                nets.size,
            ),
        )
    }
}

private fun reportCriteria(
    measured: List<Severity>,
    caught: List<CarryTrips>,
    coverage: Double,
) {
    val primary = measured.mapNotNull { it.net(PRIMARY_HORIZON) }.sorted()
    val robust = measured.mapNotNull { it.net(ROBUSTNESS_HORIZON) }
    val meanPositive = primary.isNotEmpty() && primary.average() > 0.0
    val medianPositive = primary.isNotEmpty() && primary[primary.size / 2] > 0.0
    val sevenDayPositive = robust.isNotEmpty() && robust.average() > 0.0
    val covered = coverage >= MIN_COVERAGE

    println("    1. mean net at 1 day > 0 ......... ${meanPositive.mark()}")
    println("    2. median at 1 day and mean at 7d  ${(medianPositive && sevenDayPositive).mark()}")
    println("    3. coverage >= 50%% of exposure ... ${covered.mark()}")
    println()

    val flagged = reportConcentration(measured)
    val criteriaMet = meanPositive && medianPositive && sevenDayPositive && covered
    println()
    if (criteriaMet && !flagged) {
        println("    PREMIUM ADEQUATE. The tail is priced; carry is an insurance business.")
    } else {
        println("    PREMIUM NOT ADEQUATE on the pre-registered criteria. See the plan for what follows.")
    }
    println()
    println("    ${caught.size - measured.size} positions could not be measured — spot market gone.")
    println("    They are not imputed. A missing price is missing.")
}

/**
 * True when one position's loss would swallow the whole premium pool, which makes an aggregate verdict
 * a statement about that coin rather than about the strategy.
 */
private fun reportConcentration(measured: List<Severity>): Boolean {
    val worst =
        measured
            .mapNotNull { row -> row.spotMoves[PRIMARY_HORIZON]?.let { row.asset to it } }
            .minByOrNull { it.second }
    val pool = measured.sumOf { it.accrued }
    val flagged = worst != null && -worst.second > pool
    if (worst != null) {
        println(
            "    worst single 1d move: %s %+.2f%% against a %.2f%% total premium pool".format(
                worst.first,
                worst.second * PERCENT_SEV,
                pool * PERCENT_SEV,
            ),
        )
    }
    val verdict = if (flagged) "FIRED — result is indicative only" else "not fired"
    println("    concentration flag ............... $verdict")
    return flagged
}

private fun Boolean.mark() = if (this) "PASS" else "FAIL"

private val CARRY_RULE =
    CarryConfig(
        enabled = true,
        live = false,
        entryAnnualised = 0.30,
        exitAnnualised = 0.0,
        positionUsd = 50.0,
        maxPositions = 3,
        dustUsd = 2.0,
    )

private const val PRIMARY_HORIZON = 1
private const val MIDWEEK_HORIZON = 3
private const val ROBUSTNESS_HORIZON = 7
private const val MONTH_HORIZON = 30
private val HORIZONS = listOf(PRIMARY_HORIZON, MIDWEEK_HORIZON, ROBUSTNESS_HORIZON, MONTH_HORIZON)
private const val SEVERITY_INPUT = "build/research/funding-history.jsonl"
private const val TERMINAL_DAYS = 30L
private const val LOOKAHEAD_DAYS = 45L
private const val SECONDS_PER_DAY = 86_400L
private const val PERCENT_SEV = 100.0
private const val DATE_CHARS_SEV = 10
private const val MIN_COVERAGE = 0.50
