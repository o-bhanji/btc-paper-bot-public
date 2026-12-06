package com.banjii.bot.model

/**
 * What became of one position, kept after the position itself is gone.
 *
 * The guardian computes the peak of every trade it watches and then throws it away: its state table
 * holds one row per track and symbol, overwritten by the next trade. Four rows exist for months of
 * trading, so "how much of a favourable move do we give back?" — the question that decides whether
 * to trail stops on the archetype doing most of the trading — cannot be answered from stored data.
 *
 * One immutable row per closed position, written where the guardian already knows the answer.
 */
data class PositionOutcome(
    /** The `guardianId`: track, symbol and the venue order that opened the position. */
    val outcomeId: String,
    val trackId: String,
    val symbol: String,
    /** `LONG` or `SHORT`. */
    val side: String,
    val entryPrice: Double,
    val quantity: Double,
    /** The most this trade was ever worth — the peak the guardian tracked tick by tick. */
    val bestFavorablePrice: Double?,
    val finalStopPrice: Double?,
    /**
     * The last mark the guardian saw before the position vanished.
     *
     * **Not the fill price.** The guardian ticks every 60 seconds and the true exit is a stop fill
     * near [finalStopPrice], so this can be up to a minute stale. Recorded because it is what the
     * guardian genuinely observed; never to be read as realised P&L.
     */
    val lastObservedPrice: Double?,
    /** How many times the guardian actually tightened the stop. Zero means it never acted. */
    val stopUpdateCount: Int,
    val openedAt: String,
    val closedAt: String,
    /**
     * Where this row came from: [SOURCE_GUARDIAN] when the guardian recorded it as the position
     * closed, [SOURCE_LOG_BACKFILL] when it was reconstructed afterwards from CloudWatch.
     *
     * Backfilled rows are recovered from the same tick logs the guardian was writing at the time, so
     * the peak is as good as the live one — but the reconstruction can only see what was logged, and
     * a position the guardian never adopted has no stop to recover. Mixing the two silently would
     * put a weaker measurement behind the same number, so they stay labelled.
     */
    val source: String = SOURCE_GUARDIAN,
) {
    /**
     * How far the trade went our way at its best, as a percentage of entry.
     *
     * Signed by side, so a positive number always means "in our favour" for both directions.
     */
    val favorableExcursionPercent: Double?
        get() = bestFavorablePrice?.let { signedPercentFromEntry(it) }

    /** Where the stop finished, relative to entry. Positive means the stop was in profit. */
    val stopPercentFromEntry: Double?
        get() = finalStopPrice?.let { signedPercentFromEntry(it) }

    /** Approximate, for the reason given on [lastObservedPrice]. */
    val approximateExitPercent: Double?
        get() = lastObservedPrice?.let { signedPercentFromEntry(it) }

    /**
     * The peak, minus what the stop would have kept: the giveback this measurement exists for.
     *
     * Null when either is unknown rather than guessed at.
     */
    val givebackPercent: Double?
        get() {
            val peak = favorableExcursionPercent ?: return null
            val stop = stopPercentFromEntry ?: return null
            return peak - stop
        }

    private fun signedPercentFromEntry(price: Double): Double? {
        if (entryPrice <= 0.0) return null
        val direction = if (side.equals("SHORT", ignoreCase = true)) -1.0 else 1.0
        return direction * (price - entryPrice) / entryPrice * PERCENT
    }

    companion object {
        /** Recorded by the guardian at the moment the position closed. */
        const val SOURCE_GUARDIAN = "GUARDIAN"

        /** Reconstructed from CloudWatch tick logs after the fact. */
        const val SOURCE_LOG_BACKFILL = "LOG_BACKFILL"

        private const val PERCENT = 100.0
    }
}
