package com.banjii.bot.research

import java.time.Instant

/**
 * Simulates holding a self-collateralised hedge only while a coin's funding is above a threshold.
 *
 * The position is spot-long plus perp-short in the same coin, so price cancels and the only flows are
 * funding, fees and — when a perp is delisted out from under the position — forced closure.
 *
 * **Capital model.** Capital splits equally across whatever is active at that hour and earns nothing
 * when nothing is active. That is deliberately parameter-free: a cap on concurrent positions would be
 * another tunable knob, and idle capital genuinely earns zero, so the headline is return on *total*
 * capital rather than on deployed capital.
 */
class FundingMomentumSimulator(
    private val signalHours: Int = SIGNAL_HOURS,
    private val perpFee: Double = PERP_FEE,
) {
    data class Settings(
        val entryAnnualised: Double,
        val exitAnnualised: Double,
        val spotFee: Double,
        val delistSlippage: Double,
    ) {
        /** Buy spot, open perp, close perp, sell spot. */
        val roundTripFee get() = 2.0 * spotFee
    }

    data class Result(
        val netOnCapital: Double,
        val coinsTraded: Int,
        val cycles: Int,
        val maxConcurrent: Int,
        val hoursDeployed: Int,
        val totalHours: Int,
        /** Each coin's share of the portfolio total, annualised. One coin carrying it is the ZEC trap. */
        val perCoin: Map<String, Double> = emptyMap(),
    )

    /** One coin's hour-by-hour verdict: is the hedge on, and what did it earn or pay this hour. */
    private class CoinTrack(
        val instrument: String,
        val active: BooleanArray,
        val flow: DoubleArray,
        val cycles: Int,
    )

    fun run(
        universe: Map<String, FundingHistory>,
        delisted: Set<String>,
        from: Instant,
        to: Instant,
        settings: Settings,
    ): Result {
        val timeline = hourlyTimeline(from, to)
        if (timeline.isEmpty()) return emptyResult(0)

        val tracks =
            universe.mapNotNull { (instrument, history) ->
                track(instrument, history, instrument in delisted, timeline, settings)?.let { instrument to it }
            }.toMap()
        if (tracks.isEmpty()) return emptyResult(timeline.size)

        var total = 0.0
        var deployed = 0
        var maxConcurrent = 0
        val contribution = HashMap<String, Double>()
        timeline.indices.forEach { index ->
            val activeNow = tracks.values.filter { it.active[index] }
            if (activeNow.isEmpty()) return@forEach
            deployed++
            maxConcurrent = maxOf(maxConcurrent, activeNow.size)
            total += activeNow.sumOf { it.flow[index] } / activeNow.size
            activeNow.forEach { t ->
                contribution[t.instrument] = (contribution[t.instrument] ?: 0.0) + t.flow[index] / activeNow.size
            }
        }

        val years = timeline.size / ANNUAL_HOURS
        return Result(
            netOnCapital = if (years > 0.0) total / years else 0.0,
            coinsTraded = tracks.count { it.value.cycles > 0 },
            cycles = tracks.values.sumOf { it.cycles },
            maxConcurrent = maxConcurrent,
            hoursDeployed = deployed,
            totalHours = timeline.size,
            perCoin = if (years > 0.0) contribution.mapValues { it.value / years } else contribution,
        )
    }

    /**
     * Passive control: hold the same coins for the whole window, one entry and one exit.
     *
     * Exists because strong funding autocorrelation may be nothing more than a persistent *level*, in
     * which case timing adds nothing and the apparent edge is only coin selection.
     */
    fun buyAndHold(
        universe: Map<String, FundingHistory>,
        coins: Set<String>,
        from: Instant,
        to: Instant,
        settings: Settings,
    ): Result {
        val timeline = hourlyTimeline(from, to)
        val held = universe.filterKeys { it in coins }
        if (timeline.isEmpty() || held.isEmpty()) return emptyResult(timeline.size)

        val perCoin =
            held.values.map { history ->
                val window = history.between(from, to)
                window.sumOf { it.second } - settings.roundTripFee - 2.0 * perpFee
            }
        val years = timeline.size / ANNUAL_HOURS
        return Result(
            netOnCapital = if (years > 0.0) perCoin.average() / years else 0.0,
            coinsTraded = held.size,
            cycles = held.size,
            maxConcurrent = held.size,
            hoursDeployed = timeline.size,
            totalHours = timeline.size,
        )
    }

    // -----------------------------------------------------------------------------------------

    private fun track(
        instrument: String,
        history: FundingHistory,
        isDelisted: Boolean,
        timeline: List<Instant>,
        settings: Settings,
    ): CoinTrack? {
        val byHour = HashMap<Instant, Double>(history.hours)
        history.times.forEachIndexed { index, time -> byHour[time] = history.rates[index] }
        val signal = annualisedSignal(history)
        val lastObserved = history.times.lastOrNull() ?: return null

        val active = BooleanArray(timeline.size)
        val flow = DoubleArray(timeline.size)
        var holding = false
        var cycles = 0

        timeline.forEachIndexed { index, hour ->
            val rate = byHour[hour]
            // The perp stopped existing. A delisted contract is force-closed and the spot leg dumped.
            if (rate == null) {
                if (holding) {
                    flow[index] = -settings.roundTripFee / 2.0 - perpFee -
                        if (isDelisted && hour > lastObserved) settings.delistSlippage else 0.0
                    active[index] = true
                    holding = false
                }
                return@forEachIndexed
            }
            val level = signal[hour] ?: return@forEachIndexed
            if (!holding && level > settings.entryAnnualised) {
                holding = true
                cycles++
                flow[index] = -settings.roundTripFee / 2.0 - perpFee
            } else if (holding && level < settings.exitAnnualised) {
                holding = false
                flow[index] = rate - settings.roundTripFee / 2.0 - perpFee
                active[index] = true
                return@forEachIndexed
            } else if (holding) {
                flow[index] += rate
            }
            if (holding) active[index] = true
        }
        return CoinTrack(instrument, active, flow, cycles)
    }

    private fun annualisedSignal(history: FundingHistory): Map<Instant, Double> {
        if (history.hours < signalHours) return emptyMap()
        val signal = HashMap<Instant, Double>(history.hours)
        var running = 0.0
        history.rates.forEachIndexed { index, rate ->
            running += rate
            if (index >= signalHours) running -= history.rates[index - signalHours]
            if (index >= signalHours - 1) {
                signal[history.times[index]] = running / signalHours * ANNUAL_HOURS
            }
        }
        return signal
    }

    private fun hourlyTimeline(
        from: Instant,
        to: Instant,
    ): List<Instant> {
        if (!from.isBefore(to)) return emptyList()
        val hours = ArrayList<Instant>()
        var cursor = from
        while (cursor.isBefore(to)) {
            hours += cursor
            cursor = cursor.plusSeconds(SECONDS_PER_HOUR)
        }
        return hours
    }

    private fun emptyResult(totalHours: Int) = Result(0.0, 0, 0, 0, 0, totalHours)

    private companion object {
        const val SIGNAL_HOURS = 72
        const val ANNUAL_HOURS = 8_760.0
        const val PERP_FEE = 0.0002989
        const val SECONDS_PER_HOUR = 3_600L
    }
}

/** Hourly (time, rate) pairs inside a window. */
fun FundingHistory.between(
    from: Instant,
    to: Instant,
): List<Pair<Instant, Double>> =
    times.indices.mapNotNull { index ->
        val time = times[index]
        if (time >= from && time < to) time to rates[index] else null
    }
