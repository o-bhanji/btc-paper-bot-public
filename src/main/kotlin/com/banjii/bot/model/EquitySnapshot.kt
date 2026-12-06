package com.banjii.bot.model

/**
 * What the account was worth, on one day, according to the venue.
 *
 * This exists because the system ran for 76 days with no way to measure its own profit. Two
 * instruments were tried and both failed: the account balance cannot separate profit from a
 * withdrawal, and the fill record has quantity residuals worth hundreds of euros. Three different
 * P&L figures came out of them in a single evening, all wrong.
 *
 * A daily series fixes both problems at once. A withdrawal becomes a visible one-day step that can be
 * subtracted rather than an invisible bias, and P&L over any window is
 * `end − start + withdrawals − deposits` with no pairing, no fills and no assumptions about order.
 *
 * @param snapshotId `EQUITY#<portfolio>#<date>`, so a re-run on the same day overwrites rather than
 *   duplicating. Idempotence matters: the bot wakes every five minutes and must not write 288 rows.
 * @param totalBalance the venue's own `total_balance` — collateral plus realised P&L.
 * @param unrealizedPnl open-position P&L at snapshot time. Included so a snapshot taken while a
 *   position is open can still be compared against one taken flat.
 * @param openPositions how many positions were open. A snapshot taken flat is the cleanest
 *   comparison point, and this records which ones those are.
 */
data class EquitySnapshot(
    val snapshotId: String,
    val portfolio: String,
    val date: String,
    val capturedAt: String,
    val totalBalance: Double,
    val unrealizedPnl: Double,
    val openPositions: Int,
) {
    /** Balance plus open-position P&L: what the account would be worth if everything closed now. */
    val equity: Double get() = totalBalance + unrealizedPnl

    companion object {
        fun idFor(
            portfolio: String,
            date: String,
        ): String = "EQUITY#$portfolio#$date"
    }
}
