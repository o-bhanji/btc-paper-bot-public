package com.banjii.bot.research

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import java.time.Instant
import kotlin.random.Random

class MarketNeutralOutcomeTest {
    private companion object {
        const val HOLD_MINUTES = 60
    }

    private fun at(minute: Int) = Instant.parse("2026-08-09T12:00:00Z").plusSeconds(minute * 60L)

    private fun obs(
        symbol: String,
        minute: Int,
        outcome: Double,
        side: String = "WOULD_BUY",
    ) = MarketNeutralOutcome.Observation(
        item = "$symbol@$minute",
        symbol = symbol,
        windowStart = at(minute),
        windowEnd = at(minute + HOLD_MINUTES),
        side = side,
        rawOutcome = outcome,
    )

    /** Stands in for a price series: every asset has a value at every moment. */
    private fun prices(vararg moves: Pair<String, Double>) =
        MarketNeutralOutcome.PeerOutcomes { _, _, excludingSymbol, side ->
            moves.filter { it.first != excludingSymbol }
                .map { if (side == "WOULD_SELL") -it.second else it.second }
        }

    @Test
    fun `a common market move is removed`() {
        // Everything fell 1%; nothing outperformed anything, so the neutral outcome must be zero.
        val result =
            MarketNeutralOutcome.neutralise(
                listOf(obs("BTCEUR", 0, -1.0)),
                prices("BTCEUR" to -1.0, "ETHEUR" to -1.0, "SOLEUR" to -1.0),
            )

        assertThat(result.neutralised.single().neutralOutcome).isCloseTo(0.0, within(1e-9))
    }

    @Test
    fun `outperformance survives the common move`() {
        val result =
            MarketNeutralOutcome.neutralise(
                listOf(obs("BTCEUR", 0, -0.9)),
                prices("BTCEUR" to -0.9, "ETHEUR" to -1.0, "SOLEUR" to -1.0),
            )

        val btc = result.neutralised.single()
        assertAll(
            { assertThat(btc.benchmark).isCloseTo(-1.0, within(1e-9)) },
            { assertThat(btc.neutralOutcome).isCloseTo(0.1, within(1e-9)) },
        )
    }

    @Test
    fun `the benchmark excludes the observation's own symbol`() {
        // Leave-one-out matters: including self would shrink the measured effect by roughly 1/n.
        // With three assets a naive benchmark would report 0.067 here instead of 0.1.
        val result =
            MarketNeutralOutcome.neutralise(
                listOf(obs("BTCEUR", 0, 0.2)),
                prices("BTCEUR" to 0.2, "ETHEUR" to 0.1, "SOLEUR" to 0.1),
            )

        val btc = result.neutralised.single()
        assertAll(
            { assertThat(btc.peers).isEqualTo(2) },
            { assertThat(btc.benchmark).isCloseTo(0.1, within(1e-9)) },
            { assertThat(btc.neutralOutcome).isCloseTo(0.1, within(1e-9)) },
        )
    }

    @Test
    fun `a short candidate's peers are sign-adjusted the same way it is`() {
        // The market fell 1%. For a short that is a favourable 1%, so a short that captured only
        // 0.8% underperformed by 0.2% -- the opposite of what an unadjusted benchmark would say.
        val result =
            MarketNeutralOutcome.neutralise(
                listOf(obs("BTCEUR", 0, 0.8, side = "WOULD_SELL")),
                prices("BTCEUR" to -0.8, "ETHEUR" to -1.0, "SOLEUR" to -1.0),
            )

        assertThat(result.neutralised.single().neutralOutcome).isCloseTo(-0.2, within(1e-9))
    }

    @Test
    fun `each observation is benchmarked over its own window, not a shared one`() {
        // Real holds range from minutes to days. If every observation were benchmarked over the same
        // span, a 20-minute trade would be scored against a 4-hour market move -- measuring the
        // clock rather than the trade.
        val windows = mutableListOf<Pair<Instant, Instant>>()
        val recording =
            MarketNeutralOutcome.PeerOutcomes { start, end, _, _ ->
                windows += start to end
                listOf(0.0)
            }
        val short = obs("BTCEUR", 0, 1.0).copy(windowEnd = at(15))
        val long = obs("ETHEUR", 100, 1.0).copy(windowEnd = at(1000))

        MarketNeutralOutcome.neutralise(listOf(short, long), recording)

        assertThat(windows).containsExactly(at(0) to at(15), at(100) to at(1000))
    }

    @Test
    fun `an observation with no peers is dropped rather than compared to itself`() {
        val result =
            MarketNeutralOutcome.neutralise(
                listOf(obs("BTCEUR", 0, 1.0)),
                prices("BTCEUR" to 1.0),
            )

        assertAll(
            { assertThat(result.neutralised).isEmpty() },
            { assertThat(result.droppedWithoutPeers).hasSize(1) },
            { assertThat(result.retainedPercent).isEqualTo(0.0) },
        )
    }

    @Test
    fun `a price-based benchmark retains the whole population`() {
        // The design decision this primitive turns on. Deriving peers from other candidates kept
        // only 163 of 834 real opportunities and made the detection limit worse; prices exist at
        // every moment, so nothing is lost. See the KDoc table.
        val observations = (0 until 50).map { obs("BTCEUR", it * 5, 0.1) }

        val result =
            MarketNeutralOutcome.neutralise(
                observations,
                prices("BTCEUR" to 0.1, "ETHEUR" to 0.0, "SOLEUR" to 0.0),
            )

        assertAll(
            { assertThat(result.neutralised).hasSize(50) },
            { assertThat(result.retainedPercent).isEqualTo(100.0) },
            { assertThat(result.describe()).contains("100.0% retained") },
        )
    }

    @Test
    fun `neutralising reduces variance when a common factor dominates`() {
        // The claim the primitive exists to make good on: if most variance is market-wide, removing
        // it shrinks the spread, which is what lowers the minimum detectable effect.
        val rng = Random(seed = 11)
        val marketByMinute = (0 until 200).associateWith { rng.nextDouble(-2.0, 2.0) }
        val observations =
            marketByMinute.map { (minute, move) ->
                obs("BTCEUR", minute * 5, move + rng.nextDouble(-0.1, 0.1))
            }
        val peers =
            MarketNeutralOutcome.PeerOutcomes { windowStart, _, _, _ ->
                val minute = ((windowStart.epochSecond - at(0).epochSecond) / 300).toInt()
                listOf(marketByMinute.getValue(minute))
            }

        val result = MarketNeutralOutcome.neutralise(observations, peers)

        val rawSd = OutcomeStatistics.summarise(observations.map { it.rawOutcome })!!.standardDeviation
        val neutralSd = OutcomeStatistics.summarise(result.neutralised.map { it.neutralOutcome })!!.standardDeviation
        assertThat(neutralSd).isLessThan(rawSd / 5.0)
    }
}
