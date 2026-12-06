package com.banjii.bot.research

import com.banjii.bot.carry.CarryIntent
import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.carry.signal.SignalVerdict
import com.banjii.bot.carry.signal.annualisedFunding
import com.banjii.bot.carry.signal.verdict
import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import java.time.Duration
import java.time.Instant

/** One entry-to-exit hold: what was collected, over how long, and the worst move against the short. */
class CarryTrip(
    val entry: Instant,
    val exit: Instant,
    val fundingCollected: Double,
    val adverseMove: Double,
) {
    val days: Double get() = Duration.between(entry, exit).seconds / SECONDS_PER_DAY_SIM
}

/**
 * A position the rule was still holding when the series ran out.
 *
 * For a live instrument that just means the archive ends mid-hold. For one whose contract was delisted
 * it is the thing that matters: the perp is force-closed, the price legs cancel, and what remains is
 * unhedged spot plus whatever funding had accrued.
 */
class CarryOpenPosition(
    val entry: Instant,
    val fundingAccrued: Double,
    val adverseMove: Double,
)

/** How much history one instrument was measured over, and how much of it was spent in a position. */
class CarryCoverage(
    val hours: Int,
    val hoursInPosition: Int,
    val firstTime: Instant,
    val lastTime: Instant,
)

/** Every hold the rule would have taken in one instrument, plus the coverage it was measured over. */
class CarryTrips(
    val instrument: String,
    val trips: List<CarryTrip>,
    val coverage: CarryCoverage,
    /** Null when the rule was flat at the end, which is the ordinary case. */
    val openAtEnd: CarryOpenPosition? = null,
) {
    val hours: Int get() = coverage.hours
    val hoursInPosition: Int get() = coverage.hoursInPosition
    val firstTime: Instant get() = coverage.firstTime
    val lastTime: Instant get() = coverage.lastTime

    val asset: String get() = instrument.removeSuffix(SIM_PERP_SUFFIX)
    val years: Double get() = (hours / ANNUAL_HOURS_SIM).coerceAtLeast(MIN_YEARS_SIM)
    val grossFunding: Double get() = trips.sumOf { it.fundingCollected }
    val worstAdverse: Double get() = trips.maxOfOrNull { it.adverseMove } ?: 0.0

    fun divisor(weight: Double): Double = SpotHedgeCapital.capitalDivisor(weight, worstAdverse * MAE_SAFETY_SIM)

    /** Annualised over **elapsed** time, not time in position: idle capital is charged for being idle. */
    fun netOnCapital(
        weight: Double,
        roundTrip: Double,
    ): Double = (grossFunding - trips.size * roundTrip) / years / divisor(weight)
}

/**
 * Replays the **deployed** carry rule over historical funding, one instrument at a time.
 *
 * [verdict] and [annualisedFunding] are imported from `CarryFundingSignal.kt` rather than
 * reimplemented, so a divergence between what this measures and what the Lambda does is impossible by
 * construction. A study that reimplements the rule it is testing measures the reimplementation.
 *
 * Distinct from [FundingMomentumSimulator], which ranks a cross-section. This one is per-instrument and
 * timed: it answers what entering above a threshold and exiting below another would have paid.
 */
object CarryRuleSimulator {
    fun simulateAll(
        history: Map<String, FundingHistory>,
        rule: CarryConfig,
    ): List<CarryTrips> = history.values.mapNotNull { simulate(it, rule) }.sortedByDescending { it.grossFunding }

    /**
     * Funding accrues to a short while the rate is positive — the same sign convention the always-on
     * study used, so the two remain comparable.
     *
     * A position still open at the archive's edge is **dropped**, not closed at an invented price. It has
     * no exit, and crediting its funding while ignoring its unfinished risk would flatter the result.
     */
    fun simulate(
        series: FundingHistory,
        rule: CarryConfig,
    ): CarryTrips? {
        if (series.hours < MIN_HOURS_SIM) return null
        val annualised = trailingAnnualised(series)

        val trips = mutableListOf<CarryTrip>()
        var intent: CarryIntent? = null
        var entryIndex = 0
        var collected = 0.0
        var adverse = AdverseTracker()
        var held = 0

        annualised.forEachIndexed { index, level ->
            if (level == null) return@forEachIndexed
            when (verdict(level, intent, rule)) {
                SignalVerdict.ENTER -> {
                    intent = CarryIntent.HOLDING
                    entryIndex = index
                    collected = 0.0
                    adverse = AdverseTracker()
                }

                SignalVerdict.HOLD -> {
                    held++
                    collected += series.rates[index]
                    adverse.observe(series.marks[index])
                }

                SignalVerdict.EXIT -> {
                    held++
                    collected += series.rates[index]
                    adverse.observe(series.marks[index])
                    trips += CarryTrip(series.times[entryIndex], series.times[index], collected, adverse.worstRise)
                    intent = null
                }

                SignalVerdict.STAND_ASIDE -> Unit
            }
        }
        return CarryTrips(
            instrument = series.instrument,
            trips = trips,
            coverage =
                CarryCoverage(
                    hours = series.hours,
                    hoursInPosition = held,
                    firstTime = series.times.first(),
                    lastTime = series.times.last(),
                ),
            openAtEnd =
                intent?.let {
                    CarryOpenPosition(series.times[entryIndex], collected, adverse.worstRise)
                },
        )
    }

    /**
     * Trailing-72h annualised funding at every hour, over a **time**-bounded window rather than a fixed
     * count of prints, so a gap in the series shortens the window instead of silently reaching further
     * back than three days.
     */
    fun trailingAnnualised(series: FundingHistory): List<Double?> {
        val points =
            series.times.indices.map { index ->
                CoinbaseInternationalPublicClient.FundingPoint(
                    instrument = series.instrument,
                    eventTime = series.times[index],
                    fundingRate = series.rates[index],
                    markPrice = series.marks[index],
                )
            }
        var start = 0
        return series.times.indices.map { end ->
            val cutoff = series.times[end].minusSeconds(WINDOW_HOURS_SIM * SECONDS_PER_HOUR_SIM)
            while (start < end && series.times[start].isBefore(cutoff)) start++
            annualisedFunding(points.subList(start, end + 1))
        }
    }
}

/**
 * The largest rise from any low seen during a hold — the worst case for a short, which is what sizes the
 * collateral buffer.
 *
 * Stateful rather than a fold because it is driven from a `when` branch inside the replay loop, where a
 * running pair of values reads considerably better than threading an accumulator through every arm.
 */
private class AdverseTracker {
    private var trough = Double.MAX_VALUE
    var worstRise = 0.0
        private set

    fun observe(mark: Double) {
        if (mark <= 0.0) return
        if (mark < trough) trough = mark
        if (trough > 0.0 && trough != Double.MAX_VALUE) worstRise = maxOf(worstRise, mark / trough - 1.0)
    }
}

private const val SIM_PERP_SUFFIX = "-PERP"
private const val ANNUAL_HOURS_SIM = 8_760.0
private const val MIN_HOURS_SIM = 720
private const val MIN_YEARS_SIM = 0.25
private const val MAE_SAFETY_SIM = 1.5
private const val WINDOW_HOURS_SIM = 72L
private const val SECONDS_PER_HOUR_SIM = 3_600L
private const val SECONDS_PER_DAY_SIM = 86_400.0
