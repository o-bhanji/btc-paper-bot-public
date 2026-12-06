package com.banjii.bot

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * Verifies that reconstructed round trips agree with signed cash flows and fees.
 */
class VenueRealizedPnlReconstructionTest {
    @Test
    fun `a fill that flips the position opens the opposite side with the remainder`() {
        // Long 1 at 100, then sell 3 at 110: closes the long and leaves a short 2 open at 110.
        val fills =
            listOf(
                fill(minute = 0, isBuy = true, size = 1.0, price = 100.0),
                fill(minute = 1, isBuy = false, size = 3.0, price = 110.0),
                fill(minute = 2, isBuy = true, size = 2.0, price = 105.0),
            )

        val positions = reconstructPositions(fills)

        assertThat(positions).hasSize(2)
        assertThat(positions[0].side).isEqualTo("LONG")
        assertThat(positions[0].gross).isEqualTo(10.0)
        assertThat(positions[1].side).isEqualTo("SHORT")
        assertThat(positions[1].quantity).isEqualTo(2.0)
        // Short 2 from 110 to 105 is 10, and it only exists if the remainder was carried.
        assertThat(positions[1].gross).isEqualTo(10.0)
    }

    @Test
    fun `the flipping fill's fee is split between the close and the new position`() {
        val fills =
            listOf(
                fill(minute = 0, isBuy = true, size = 1.0, price = 100.0, fee = 0.0),
                fill(minute = 1, isBuy = false, size = 4.0, price = 110.0, fee = 4.0),
                fill(minute = 2, isBuy = true, size = 3.0, price = 105.0, fee = 0.0),
            )

        val positions = reconstructPositions(fills)

        // A quarter of the sell closed the long, so a quarter of its fee belongs to that close.
        assertThat(positions[0].fees).isEqualTo(1.0)
        assertThat(positions[1].fees).isEqualTo(3.0)
    }

    @Test
    fun `paired net equals cashflow net whenever the book ends flat`() {
        val fills =
            listOf(
                fill(minute = 0, isBuy = true, size = 2.0, price = 100.0, fee = 0.20),
                fill(minute = 1, isBuy = false, size = 5.0, price = 104.0, fee = 0.50),
                fill(minute = 2, isBuy = true, size = 4.0, price = 101.0, fee = 0.40),
                fill(minute = 3, isBuy = false, size = 1.0, price = 103.0, fee = 0.10),
            )

        val paired = reconstructPositions(fills).sumOf { it.net }
        val cashflow =
            fills.sumOf { if (it.isBuy) -it.price * it.size else it.price * it.size } - fills.sumOf { it.fee }

        assertThat(fills.filter { it.isBuy }.sumOf { it.size })
            .isEqualTo(fills.filterNot { it.isBuy }.sumOf { it.size })
        assertThat(paired).isCloseTo(cashflow, within(1e-9))
    }

    @Test
    fun `a partial close leaves the rest of the position open at the same entry`() {
        val fills =
            listOf(
                fill(minute = 0, isBuy = true, size = 4.0, price = 100.0),
                fill(minute = 1, isBuy = false, size = 1.0, price = 110.0),
                fill(minute = 2, isBuy = false, size = 3.0, price = 120.0),
            )

        val positions = reconstructPositions(fills)

        assertThat(positions).hasSize(2)
        assertThat(positions.map { it.quantity }).containsExactly(1.0, 3.0)
        assertThat(positions.map { it.entryPrice }).containsExactly(100.0, 100.0)
        assertThat(positions.sumOf { it.gross }).isEqualTo(70.0)
    }

    @Test
    fun `adding to a position weight-averages the entry rather than opening a second`() {
        val fills =
            listOf(
                fill(minute = 0, isBuy = true, size = 1.0, price = 100.0),
                fill(minute = 1, isBuy = true, size = 1.0, price = 120.0),
                fill(minute = 2, isBuy = false, size = 2.0, price = 130.0),
            )

        val positions = reconstructPositions(fills)

        assertThat(positions).hasSize(1)
        assertThat(positions[0].entryPrice).isEqualTo(110.0)
        assertThat(positions[0].gross).isEqualTo(40.0)
    }

    private fun fill(
        minute: Long,
        isBuy: Boolean,
        size: Double,
        price: Double,
        fee: Double = 0.0,
    ) = Fill(at = START.plusSeconds(minute * SECONDS_PER_MINUTE), isBuy = isBuy, size = size, price = price, fee = fee)

    private companion object {
        val START: Instant = Instant.parse("2026-05-27T00:00:00Z")
        const val SECONDS_PER_MINUTE = 60L
    }
}
