package com.banjii.bot.research

import java.time.Instant

/** Account-specific historical notes omitted from the public source. */
object MarketNeutralOutcome {
    /**
     * Supplies what the *rest* of the market did over the same window.
     *
     * The window is explicit rather than a single instant because real positions are held for
     * different lengths of time — median 2.31h, but ranging from minutes to days. Benchmarking a
     * 20-minute trade against a 4-hour market move measures the clock, not the trade.
     *
     * Implementations must return outcomes sign-adjusted the same way as the observation being
     * neutralised: for a short candidate, a falling peer is a positive peer outcome. Mixing
     * conventions silently inverts the benchmark.
     */
    fun interface PeerOutcomes {
        fun over(
            windowStart: Instant,
            windowEnd: Instant,
            excludingSymbol: String,
            side: String,
        ): List<Double>
    }

    data class Observation<T>(
        val item: T,
        val symbol: String,
        val windowStart: Instant,
        val windowEnd: Instant,
        val side: String,
        val rawOutcome: Double,
    )

    data class Neutralised<T>(
        val item: T,
        val symbol: String,
        val windowStart: Instant,
        val rawOutcome: Double,
        val benchmark: Double,
        val peers: Int,
    ) {
        val neutralOutcome: Double get() = rawOutcome - benchmark
    }

    data class Result<T>(
        val neutralised: List<Neutralised<T>>,
        val droppedWithoutPeers: List<Observation<T>>,
    ) {
        /** Attrition is the cost side of neutralising; report it so the trade-off stays visible. */
        val retainedPercent: Double
            get() {
                val total = neutralised.size + droppedWithoutPeers.size
                return if (total == 0) 0.0 else PERCENT * neutralised.size / total
            }

        fun describe(): String =
            "neutralised %d, dropped for lack of peers %d (%.1f%% retained)".format(
                neutralised.size,
                droppedWithoutPeers.size,
                retainedPercent,
            )
    }

    fun <T> neutralise(
        observations: List<Observation<T>>,
        peerOutcomes: PeerOutcomes,
    ): Result<T> {
        val neutralised = mutableListOf<Neutralised<T>>()
        val dropped = mutableListOf<Observation<T>>()

        observations.forEach { observation ->
            val peers =
                peerOutcomes.over(
                    windowStart = observation.windowStart,
                    windowEnd = observation.windowEnd,
                    excludingSymbol = observation.symbol,
                    side = observation.side,
                )
            if (peers.isEmpty()) {
                dropped += observation
            } else {
                neutralised +=
                    Neutralised(
                        item = observation.item,
                        symbol = observation.symbol,
                        windowStart = observation.windowStart,
                        rawOutcome = observation.rawOutcome,
                        benchmark = peers.average(),
                        peers = peers.size,
                    )
            }
        }

        return Result(neutralised = neutralised.sortedBy { it.windowStart }, droppedWithoutPeers = dropped)
    }

    private const val PERCENT = 100.0
}
