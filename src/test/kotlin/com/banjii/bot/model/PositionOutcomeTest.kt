package com.banjii.bot.model

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test

/**
 * Every number this report prints is a signed percentage, and the sign is where it goes wrong.
 *
 * A short profits when price falls, so its peak is *below* entry. Unsigned arithmetic would render
 * a winning short as a loss and an entire archetype as worthless — and the archetype in question is
 * the one that does most of this system's trading, so the mistake would land squarely on the
 * decision this measurement exists to inform.
 */
class PositionOutcomeTest {
    @Test
    fun `a short's peak below entry is a favourable move`() {
        val outcome = outcome(side = "SHORT", entryPrice = 1882.32, bestFavorablePrice = 1860.0)

        assertThat(outcome.favorableExcursionPercent).isCloseTo(1.1858, within(TOLERANCE))
    }

    @Test
    fun `a long's peak above entry is a favourable move`() {
        val outcome = outcome(side = "LONG", entryPrice = 1882.32, bestFavorablePrice = 1900.0)

        assertThat(outcome.favorableExcursionPercent).isCloseTo(0.9393, within(TOLERANCE))
    }

    /** A stop below entry on a short is in profit; the same price on a long is a loss. */
    @Test
    fun `the stop is signed by side too`() {
        assertThat(outcome(side = "SHORT", entryPrice = 100.0, finalStopPrice = 99.0).stopPercentFromEntry)
            .isCloseTo(1.0, within(TOLERANCE))
        assertThat(outcome(side = "LONG", entryPrice = 100.0, finalStopPrice = 99.0).stopPercentFromEntry)
            .isCloseTo(-1.0, within(TOLERANCE))
    }

    /** The headline: reached 1.0% in our favour, stop left at −0.9%, so 1.9% was never protected. */
    @Test
    fun `giveback is the gap between the peak and where the stop finished`() {
        val outcome =
            outcome(
                side = "SHORT",
                entryPrice = 100.0,
                bestFavorablePrice = 99.0,
                finalStopPrice = 100.9,
            )

        assertThat(outcome.favorableExcursionPercent).isCloseTo(1.0, within(TOLERANCE))
        assertThat(outcome.stopPercentFromEntry).isCloseTo(-0.9, within(TOLERANCE))
        assertThat(outcome.givebackPercent).isCloseTo(1.9, within(TOLERANCE))
    }

    /** A stop trailed past entry protects a profit, so there is nothing left to give back. */
    @Test
    fun `a stop locked in profit leaves a small giveback`() {
        val outcome =
            outcome(
                side = "SHORT",
                entryPrice = 100.0,
                bestFavorablePrice = 99.0,
                finalStopPrice = 99.25,
            )

        assertThat(outcome.givebackPercent).isCloseTo(0.25, within(TOLERANCE))
    }

    @Test
    fun `an unknown peak or stop yields no giveback rather than a guess`() {
        assertThat(outcome(bestFavorablePrice = null).givebackPercent).isNull()
        assertThat(outcome(finalStopPrice = null).givebackPercent).isNull()
        assertThat(outcome(bestFavorablePrice = null).favorableExcursionPercent).isNull()
    }

    /** Guards the division; an entry of zero means the record is broken, not that the move was huge. */
    @Test
    fun `a non-positive entry price yields nothing`() {
        val outcome = outcome(entryPrice = 0.0, bestFavorablePrice = 99.0)

        assertThat(outcome.favorableExcursionPercent).isNull()
        assertThat(outcome.givebackPercent).isNull()
    }

    private fun outcome(
        side: String = "SHORT",
        entryPrice: Double = 100.0,
        bestFavorablePrice: Double? = 99.0,
        finalStopPrice: Double? = 100.9,
    ) = PositionOutcome(
        outcomeId = "ETHEUR#FUTURES_LIVE#ETHEUR#order-1",
        trackId = "ETHEUR#FUTURES_LIVE",
        symbol = "ETHEUR",
        side = side,
        entryPrice = entryPrice,
        quantity = 0.5000,
        bestFavorablePrice = bestFavorablePrice,
        finalStopPrice = finalStopPrice,
        lastObservedPrice = 100.1,
        stopUpdateCount = 0,
        openedAt = "2026-08-12T00:01:52Z",
        closedAt = "2026-08-12T00:24:33Z",
    )

    private companion object {
        const val TOLERANCE = 0.001
    }
}
