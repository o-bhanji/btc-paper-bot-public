package com.banjii.bot.research

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins the sign convention. Every test here fails if carry and price are given a shared sign, which is
 * the defect the extraction exists to prevent.
 */
class FundingCarryLegTest {
    @Test
    fun `short receives positive funding`() {
        val leg = fundingCarryLeg("BTC-PERP", isShort = true, fundingSum = 0.001, entryMark = 100.0, exitMark = 100.0)!!
        assertEquals(0.001, leg.carry, TOLERANCE)
    }

    @Test
    fun `long pays positive funding`() {
        val leg = fundingCarryLeg("BTC-PERP", isShort = false, fundingSum = 0.001, entryMark = 100.0, exitMark = 100.0)!!
        assertEquals(-0.001, leg.carry, TOLERANCE)
    }

    @Test
    fun `short receives nothing when funding is negative and instead pays`() {
        val leg = fundingCarryLeg("BTC-PERP", isShort = true, fundingSum = -0.002, entryMark = 100.0, exitMark = 100.0)!!
        assertEquals(-0.002, leg.carry, TOLERANCE)
    }

    @Test
    fun `short profits when the mark falls`() {
        val leg = fundingCarryLeg("BTC-PERP", isShort = true, fundingSum = 0.0, entryMark = 100.0, exitMark = 95.0)!!
        assertEquals(0.05, leg.price, TOLERANCE)
    }

    @Test
    fun `long profits when the mark rises`() {
        val leg = fundingCarryLeg("BTC-PERP", isShort = false, fundingSum = 0.0, entryMark = 100.0, exitMark = 105.0)!!
        assertEquals(0.05, leg.price, TOLERANCE)
    }

    @Test
    fun `carry and price oppose each other for the same position`() {
        val leg = fundingCarryLeg("BTC-PERP", isShort = true, fundingSum = 0.003, entryMark = 100.0, exitMark = 105.0)!!
        assertTrue(leg.carry > 0.0, "a short collects positive funding")
        assertTrue(leg.price < 0.0, "the same short loses as the mark rises")
        assertEquals(-0.047, leg.total, TOLERANCE)
    }

    @Test
    fun `the two sides of one contract net to zero funding`() {
        val short = fundingCarryLeg("BTC-PERP", isShort = true, fundingSum = 0.004, entryMark = 100.0, exitMark = 100.0)!!
        val long = fundingCarryLeg("BTC-PERP", isShort = false, fundingSum = 0.004, entryMark = 100.0, exitMark = 100.0)!!
        assertEquals(0.0, short.carry + long.carry, TOLERANCE)
    }

    @Test
    fun `a non-positive mark yields no leg rather than an infinity`() {
        assertNull(fundingCarryLeg("BTC-PERP", isShort = true, fundingSum = 0.001, entryMark = 0.0, exitMark = 100.0))
        assertNull(fundingCarryLeg("BTC-PERP", isShort = true, fundingSum = 0.001, entryMark = 100.0, exitMark = 0.0))
    }

    private companion object {
        const val TOLERANCE = 1e-9
    }
}
