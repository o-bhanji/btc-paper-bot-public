package com.banjii.bot.carry.signal

import com.banjii.bot.carry.CarryIntent
import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.exchange.coinbase.CoinbaseAdvancedTradePublicClient
import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import com.banjii.bot.logging.BotLogger
import java.time.Instant

/** What the funding rule says to do about one coin, before any consideration of where its assets sit. */
enum class SignalVerdict {
    /** Funding is above the entry threshold and nothing is open. */
    ENTER,

    /** Funding still pays. Keep collecting. */
    HOLD,

    /** Funding has fallen below the exit threshold. Unwind. */
    EXIT,

    /** Nothing open and funding is not attractive. */
    STAND_ASIDE,
}

/**
 * The trailing-72h funding rule from `plans/funding-momentum-harvest-v1.md`.
 *
 * The window is 72 hours because that is where funding's block autocorrelation was measured at +0.52 —
 * it was not swept, and it must not be tuned during the dry run. This is the only uncontaminated
 * evidence left after the historical holdout was run four times.
 *
 * Network access and the rule itself are kept apart: [levels] talks to the venue, [verdict] is pure and
 * carries the entire strategy in four branches.
 */
class CarryFundingSignal(
    private val international: CoinbaseInternationalPublicClient = CoinbaseInternationalPublicClient(),
    private val advancedTrade: CoinbaseAdvancedTradePublicClient = CoinbaseAdvancedTradePublicClient(),
    private val signalHours: Long = SIGNAL_HOURS,
    private val clock: () -> Instant = Instant::now,
) {
    /**
     * Coins that are perp-traded, spot-buyable **and** collateral-eligible.
     *
     * All three are required. Without a spot market there is no hedge; without collateral eligibility
     * the coin cannot back its own short and the capital committed doubles.
     *
     * "Spot-buyable" means a live USD market **on Advanced Trade**, the venue that will take the order —
     * not on Coinbase Exchange, which has its own catalogue. The distinction is not academic: EURC is
     * online on Exchange and absent from Advanced Trade, so it sat in the universe unpriceable and
     * unbuyable until this was corrected on 2026-08-16.
     */
    fun universe(): List<String> {
        val catalogue = runCatching { international.perpetualInstruments() }.getOrElse { return emptyList() }
        val collateral = international.collateralWeights()
        val spot = advancedTrade.tradeableUsdBases()
        return catalogue.filterNot { it.isDelisted }
            .map { it.symbol.removeSuffix(PERP_SUFFIX) }
            .filter { it in collateral && it in spot }
            .sorted()
    }

    /**
     * Trailing-72h funding, annualised, per coin.
     *
     * A coin whose history cannot be read is omitted rather than defaulted to zero: a missing rate is
     * unknown, and treating unknown as "not paying" would silently unwind a healthy position.
     *
     * The window stays **72 hours** and not 72 prints. It is pre-registered, and it was chosen because
     * funding's block autocorrelation measured +0.52 over 72-hour stretches. Redefining it as "the last
     * 72 settlements" when the cadence changes would quietly turn a three-day window into a
     * seventy-two-day one, which is a different rule wearing the same name.
     */
    fun levels(universe: List<String>): Map<String, Double> {
        val notBefore = clock().minusSeconds(signalHours * SECONDS_PER_HOUR)
        val intervals = mutableSetOf<Long>()
        val levels =
            universe.mapNotNull { asset ->
                val points =
                    runCatching { international.fundingHistory("$asset$PERP_SUFFIX", notBefore = notBefore) }
                        .getOrNull()
                        ?: return@mapNotNull null
                settlementSeconds(points)?.let { intervals += it }
                annualisedFunding(points)?.let { asset to it }
            }.toMap()
        reportCadence(intervals)
        return levels
    }

    /**
     * Says so in the log when the venue is not settling hourly.
     *
     * Coinbase moves funding to once-daily settlement at the 2026-09-09 migration. That changes how
     * many prints a 72-hour window contains — 72 becomes 3 — which is a real loss of precision in the
     * signal and a finding worth reporting, not a thing to engineer around silently.
     */
    private fun reportCadence(intervals: Set<Long>) {
        val unexpected = intervals.filterNot { it == SECONDS_PER_HOUR }
        if (unexpected.isEmpty()) return
        BotLogger.info(
            "CARRY: funding settlement is not hourly — intervals seen (seconds): " +
                unexpected.sorted().joinToString() +
                ". A 72h window now holds ${(SIGNAL_HOURS * SECONDS_PER_HOUR) / unexpected.min()} prints.",
        )
    }

    private companion object {
        const val SIGNAL_HOURS = 72L
        const val PERP_SUFFIX = "-PERP"
    }
}

private const val SECONDS_PER_HOUR = 3_600L
private const val SECONDS_PER_YEAR = 31_536_000.0

/** Below this a gap is a duplicate print rather than a settlement period. */
private const val MIN_PLAUSIBLE_INTERVAL_SECONDS = 60L

/** Above this the series has a hole in it and the gap describes the hole, not the cadence. */
private const val MAX_PLAUSIBLE_INTERVAL_SECONDS = 7L * 24 * SECONDS_PER_HOUR

/**
 * The venue's settlement period, **measured from the data** rather than assumed.
 *
 * The median gap, not the mean: a single missing print doubles one gap, and a mean would carry that
 * into every rate it scales. The median ignores it.
 *
 * Null when it cannot be established — fewer than two prints, or a gap outside anything a funding
 * schedule plausibly uses. Null omits the coin, which is the same choice made for an unreadable
 * history: unknown is not zero.
 */
internal fun settlementSeconds(points: List<CoinbaseInternationalPublicClient.FundingPoint>): Long? {
    if (points.size < 2) return null
    val times = points.map { it.eventTime.epochSecond }.sorted()
    val gaps = times.zipWithNext { a, b -> b - a }.filter { it > 0 }.sorted()
    if (gaps.isEmpty()) return null
    val median = gaps[gaps.size / 2]
    return median.takeIf { it in MIN_PLAUSIBLE_INTERVAL_SECONDS..MAX_PLAUSIBLE_INTERVAL_SECONDS }
}

/**
 * Annualises a funding series using **its own cadence**, not a hardcoded hourly assumption.
 *
 * This existed as `mean * 8760`, which is only correct while every print is one hour apart. Coinbase
 * moves funding to once-daily settlement on 2026-09-09, and that arithmetic would then have multiplied
 * a daily rate by the number of hours in a year — overstating every coin **24-fold**. Nothing would
 * have failed; every coin would simply have cleared the 30% entry bar at once.
 *
 * Deriving the period from the timestamps is correct for hourly, eight-hourly and daily alike, and
 * needs no change when the venue changes.
 */
internal fun annualisedFunding(points: List<CoinbaseInternationalPublicClient.FundingPoint>): Double? {
    if (points.isEmpty()) return null
    val seconds = settlementSeconds(points) ?: return null
    val mean = points.sumOf { it.fundingRate } / points.size
    return mean * (SECONDS_PER_YEAR / seconds)
}

/**
 * The entire strategy, in four branches.
 *
 * Pure and separate from the venue so it can be tested exhaustively without a network.
 *
 * [intent] is null for a coin with no position, and [CarryIntent] rather than a boolean for the rest,
 * because a position mid-unwind must keep unwinding even if funding recovers — reversing direction
 * halfway leaves assets stranded between portfolios.
 *
 * [openPositions] gates entry only. The cap must never block an exit, or a full book could not unwind.
 */
fun verdict(
    annualisedFunding: Double,
    intent: CarryIntent?,
    config: CarryConfig,
    openPositions: Int = 0,
): SignalVerdict =
    when (intent) {
        // No position. Open only if funding qualifies and there is room under the cap.
        null ->
            if (annualisedFunding > config.entryAnnualised && openPositions < config.maxPositions) {
                SignalVerdict.ENTER
            } else {
                SignalVerdict.STAND_ASIDE
            }
        // Already leaving. Funding recovering does not reopen a position mid-unwind.
        CarryIntent.CLOSING -> SignalVerdict.EXIT
        CarryIntent.HOLDING ->
            if (annualisedFunding < config.exitAnnualised) SignalVerdict.EXIT else SignalVerdict.HOLD
        // Mid-entry: finish if it still qualifies, abandon if the reason has evaporated.
        CarryIntent.OPENING ->
            if (annualisedFunding > config.entryAnnualised) SignalVerdict.HOLD else SignalVerdict.EXIT
    }
