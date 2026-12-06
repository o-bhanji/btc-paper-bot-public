package com.banjii.bot

import com.banjii.bot.config.ConfigLoader
import com.banjii.bot.persistence.DynamoDbEquitySnapshotRepository
import java.nio.file.Path
import kotlin.math.abs

/** Historical account-specific details omitted from the public source. */
fun main() {
    val config = ConfigLoader(configFile = Path.of("config.json")).load()
    val portfolio = System.getenv("EQUITY_PORTFOLIO")?.ifBlank { null } ?: "FUTURES_LIVE"
    val snapshots = DynamoDbEquitySnapshotRepository().findAll(portfolio)

    println("=== ACCOUNT EQUITY, DAY BY DAY ===")
    println("Portfolio: $portfolio")
    println()
    if (snapshots.isEmpty()) {
        println("No snapshots yet. The bot writes one per day on its normal cycle; the first appears")
        println("within five minutes of the next FUTURES_LIVE invocation after deployment.")
        return
    }

    println("  %-12s %12s %12s %12s %10s %s".format("date", "balance", "unrealised", "equity", "change", "note"))
    var previous: Double? = null
    val dailyChanges = mutableListOf<Double>()
    val suspectedTransfers = mutableListOf<Pair<String, Double>>()

    snapshots.forEach { snapshot ->
        val change = previous?.let { snapshot.equity - it }
        val note =
            when {
                change == null -> "first"
                abs(change) > TRANSFER_THRESHOLD_EUR -> "SUSPECTED TRANSFER — excluded from P&L"
                snapshot.openPositions > 0 -> "${snapshot.openPositions} position(s) open"
                else -> ""
            }
        if (change != null) {
            if (abs(change) > TRANSFER_THRESHOLD_EUR) {
                suspectedTransfers += snapshot.date to change
            } else {
                dailyChanges += change
            }
        }
        println(
            "  %-12s %12.2f %12.2f %12.2f %10s %s".format(
                snapshot.date,
                snapshot.totalBalance,
                snapshot.unrealizedPnl,
                snapshot.equity,
                change?.let { "%+.2f".format(it) } ?: "-",
                note,
            ),
        )
        previous = snapshot.equity
    }

    val tradingPnl = dailyChanges.sum()
    println()
    println("--- P&L, transfers excluded ---")
    println("  days observed          %d".format(snapshots.size))
    println("  trading P&L            EUR %+.2f".format(tradingPnl))
    if (suspectedTransfers.isNotEmpty()) {
        val transferTotal = suspectedTransfers.sumOf { it.second }
        println("  suspected transfers    %d, totalling EUR %+.2f".format(suspectedTransfers.size, transferTotal))
        suspectedTransfers.forEach { (date, amount) -> println("    %s  EUR %+.2f".format(date, amount)) }
        println("  Confirm these against your own records. A day above EUR $TRANSFER_THRESHOLD_EUR of")
        println("  movement on a EUR ${"%.0f".format(snapshots.last().equity)} account is far more likely")
        println("  to be a transfer than a trading result, but only you can say.")
    }
    val start = snapshots.first().equity
    if (dailyChanges.isNotEmpty() && start > 0) {
        val perMonth = tradingPnl / dailyChanges.size * DAYS_PER_MONTH
        println()
        println("  return on starting equity   %+.2f%%".format(tradingPnl / start * PERCENT))
        println("  implied per month           EUR %+.2f  (%+.2f%%)".format(perMonth, perMonth / start * PERCENT))
        println()
        println("  ${dailyChanges.size} observed days is a very short record. Treat the monthly figure as")
        println("  arithmetic, not a forecast.")
    }
}

/** Historical account-specific details omitted from the public source. */
private const val TRANSFER_THRESHOLD_EUR = 25.0
private const val DAYS_PER_MONTH = 30.0
private const val PERCENT = 100.0
