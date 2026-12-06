package com.banjii.bot.research

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SpotHedgeCapitalTest {
    @Test
    fun `a coin at 0-85 weight defends its own short through a large rally`() {
        // (1 - 0.85) + 0.03 = 0.18 erosion, so liquidation needs 1/0.18 = 5.56x, a +456% move.
        assertEquals(4.5556, SpotHedgeCapital.liquidationMove(weight = 0.85), TOLERANCE)
    }

    @Test
    fun `BTC's higher weight survives further than a 0-85 altcoin`() {
        assertTrue(SpotHedgeCapital.liquidationMove(0.925) > SpotHedgeCapital.liquidationMove(0.85))
    }

    @Test
    fun `no buffer is needed for an ordinary adverse move`() {
        assertEquals(0.0, SpotHedgeCapital.bufferPerUnit(weight = 0.85, adverseMove = 0.45), TOLERANCE)
    }

    @Test
    fun `divisor is one when the coin collateralises itself`() {
        assertEquals(1.0, SpotHedgeCapital.capitalDivisor(weight = 0.85, adverseMove = 0.45), TOLERANCE)
    }

    @Test
    fun `a move past the liquidation point demands extra collateral`() {
        val buffer = SpotHedgeCapital.bufferPerUnit(weight = 0.85, adverseMove = 6.0)
        assertTrue(buffer > 0.0, "a +600% move exceeds the 456% unaided limit")
        assertTrue(SpotHedgeCapital.capitalDivisor(weight = 0.85, adverseMove = 6.0) > 1.0)
    }

    @Test
    fun `the buffer is exactly zero at the liquidation boundary`() {
        val limit = SpotHedgeCapital.liquidationMove(weight = 0.85)
        assertEquals(0.0, SpotHedgeCapital.bufferPerUnit(weight = 0.85, adverseMove = limit), TOLERANCE)
    }

    @Test
    fun `a weightless asset collateralises nothing and needs full cash`() {
        // weight 0 erodes at 1.0 + mm per unit of rise, so even a flat market needs the margin posted.
        assertTrue(SpotHedgeCapital.bufferPerUnit(weight = 0.0, adverseMove = 0.0) > 0.0)
    }

    private companion object {
        const val TOLERANCE = 1e-4
    }
}
