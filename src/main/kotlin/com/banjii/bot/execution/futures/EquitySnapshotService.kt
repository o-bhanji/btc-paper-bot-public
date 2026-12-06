package com.banjii.bot.execution.futures

import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.EquitySnapshot
import com.banjii.bot.persistence.EquitySnapshotRepository
import java.time.Instant

/**
 * Records venue account value once per day for an equity series.
 */
class EquitySnapshotService(
    private val repository: EquitySnapshotRepository?,
    private val accountReader: () -> AccountValue?,
    private val clock: () -> Instant = Instant::now,
) {
    /**
     * @param totalBalance the venue's own figure — collateral plus realised P&L.
     * @param openPositions how many positions were open. A snapshot taken flat is the cleanest
     *   comparison point between days.
     */
    data class AccountValue(
        val totalBalance: Double,
        val unrealizedPnl: Double,
        val openPositions: Int,
    )

    /** @return true when a snapshot was written. */
    fun capture(portfolio: String): Boolean {
        val repository = repository ?: return false
        val now = clock()
        val date = now.toString().take(DATE_LENGTH)

        val account =
            runCatching { accountReader() }.getOrNull()
                ?: run {
                    BotLogger.info("EQUITY_SNAPSHOT skipped: account value unavailable for $portfolio")
                    return false
                }
        // A zero balance is far more likely to be a failed read than a real account state, and one
        // bad row in a series this sparse would look like a catastrophic loss on the curve.
        if (account.totalBalance <= 0.0) {
            BotLogger.error(
                "EQUITY_SNAPSHOT skipped: venue reported a non-positive balance " +
                    "(${account.totalBalance}) for $portfolio. Treating as a failed read.",
            )
            return false
        }

        val snapshot =
            EquitySnapshot(
                snapshotId = EquitySnapshot.idFor(portfolio, date),
                portfolio = portfolio,
                date = date,
                capturedAt = now.toString(),
                totalBalance = account.totalBalance,
                unrealizedPnl = account.unrealizedPnl,
                openPositions = account.openPositions,
            )
        return runCatching {
            repository.save(snapshot)
            BotLogger.info(
                "EQUITY_SNAPSHOT $date: portfolio=$portfolio, balance=${"%.2f".format(snapshot.totalBalance)}, " +
                    "unrealized=${"%.2f".format(snapshot.unrealizedPnl)}, " +
                    "equity=${"%.2f".format(snapshot.equity)}, positions=${snapshot.openPositions}",
            )
            true
        }.getOrElse {
            BotLogger.error("EQUITY_SNAPSHOT failed to persist for $portfolio: ${it.message}")
            false
        }
    }

    private companion object {
        /** `2026-08-11` — the ISO-8601 date prefix of an `Instant`. */
        const val DATE_LENGTH = 10
    }
}
