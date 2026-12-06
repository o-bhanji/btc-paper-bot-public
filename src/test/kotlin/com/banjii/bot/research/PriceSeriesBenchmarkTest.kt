package com.banjii.bot.research

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import java.time.Instant

class PriceSeriesBenchmarkTest {
    private fun at(minute: Int) = Instant.parse("2026-08-09T12:00:00Z").plusSeconds(minute * 60L)

    private fun series(vararg points: Pair<Int, Double>) =
        PriceSeries(t = points.map { at(it.first).epochSecond }, p = points.map { it.second })

    private val market =
        mapOf(
            "BTCEUR" to series(0 to 100.0, 60 to 101.0),
            "ETHEUR" to series(0 to 200.0, 60 to 204.0),
            "SOLEUR" to series(0 to 50.0, 60 to 50.5),
        )

    private fun benchmark(cost: Double = 0.0) = PriceSeriesBenchmark(market, cost)

    @Test
    fun `peers exclude the traded asset`() {
        val peers = benchmark().over(at(0), at(60), excludingSymbol = "BTCEUR", side = "LONG")

        // ETH +2.0%, SOL +1.0%. BTC's own +1.0% must not be in its own benchmark.
        assertThat(peers).containsExactly(2.0, 1.0)
    }

    @Test
    fun `a short's peers are sign-adjusted`() {
        val peers = benchmark().over(at(0), at(60), excludingSymbol = "BTCEUR", side = "SHORT")

        assertThat(peers).containsExactly(-2.0, -1.0)
    }

    @Test
    fun `the benchmark pays the same round-trip cost as the real trade`() {
        // Comparing a net outcome to a costless one manufactures underperformance; on real trips
        // that alone moved the answer from -0.059% to -0.118%.
        val peers = benchmark(cost = 0.06).over(at(0), at(60), excludingSymbol = "BTCEUR", side = "LONG")

        assertAll(
            { assertThat(peers[0]).isCloseTo(1.94, within(1e-9)) },
            { assertThat(peers[1]).isCloseTo(0.94, within(1e-9)) },
        )
    }

    @Test
    fun `a gap wider than the tolerance yields no price rather than a stale one`() {
        val sparse = PriceSeriesBenchmark(market, roundTripCostPercent = 0.0, toleranceSeconds = 60L)

        assertAll(
            { assertThat(sparse.priceAt("BTCEUR", at(0))).isEqualTo(100.0) },
            { assertThat(sparse.priceAt("BTCEUR", at(30))).isNull() },
        )
    }

    @Test
    fun `an exact timestamp match is used directly`() {
        assertThat(benchmark().priceAt("ETHEUR", at(60))).isEqualTo(204.0)
    }

    @Test
    fun `the nearest side of a gap wins, not merely the preceding point`() {
        // Snapping always-backwards would bias every window end earlier by up to the tolerance.
        assertThat(benchmark().priceAt("ETHEUR", at(55))).isEqualTo(204.0)
        assertThat(benchmark().priceAt("ETHEUR", at(5))).isEqualTo(200.0)
    }

    @Test
    fun `an asset with no coverage contributes nothing instead of a zero`() {
        // A missing peer must shrink the peer set, never enter the average as a flat 0% move.
        val partial =
            PriceSeriesBenchmark(
                mapOf("BTCEUR" to series(0 to 100.0, 60 to 101.0), "XRPEUR" to series(0 to 1.0)),
                roundTripCostPercent = 0.0,
            )

        assertThat(partial.over(at(0), at(60), excludingSymbol = "BTCEUR", side = "LONG")).isEmpty()
    }
}
