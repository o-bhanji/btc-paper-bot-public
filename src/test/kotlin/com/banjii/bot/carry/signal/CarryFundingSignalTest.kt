package com.banjii.bot.carry.signal

import com.banjii.bot.carry.CarryIntent
import com.banjii.bot.carry.config.CarryConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The rule is four branches and carries the whole strategy, so every one is pinned — including the
 * asymmetries that exist for safety rather than for returns.
 */
class CarryFundingSignalTest {
    private val config = CarryConfig.fromEnvironment(emptyMap<String, String>()::get)

    @Test
    fun `a flat coin opens only above the entry threshold`() {
        assertEquals(SignalVerdict.ENTER, verdict(0.35, null, config))
        assertEquals(SignalVerdict.STAND_ASIDE, verdict(0.29, null, config))
    }

    @Test
    fun `the entry threshold is strict so a coin exactly at it stands aside`() {
        assertEquals(SignalVerdict.STAND_ASIDE, verdict(0.30, null, config))
    }

    @Test
    fun `a held position keeps collecting until funding falls below the exit`() {
        assertEquals(SignalVerdict.HOLD, verdict(0.35, CarryIntent.HOLDING, config))
        assertEquals(SignalVerdict.HOLD, verdict(0.05, CarryIntent.HOLDING, config), "still above exit")
        assertEquals(SignalVerdict.EXIT, verdict(-0.01, CarryIntent.HOLDING, config))
    }

    @Test
    fun `a position between the thresholds is held rather than reopened`() {
        // 0.15 sits below entry and above exit: too weak to open, strong enough to keep.
        assertEquals(SignalVerdict.STAND_ASIDE, verdict(0.15, null, config))
        assertEquals(SignalVerdict.HOLD, verdict(0.15, CarryIntent.HOLDING, config))
    }

    @Test
    fun `an unwinding position keeps unwinding even when funding recovers`() {
        assertEquals(SignalVerdict.EXIT, verdict(0.99, CarryIntent.CLOSING, config))
    }

    @Test
    fun `a half-built entry is abandoned once the reason evaporates`() {
        assertEquals(SignalVerdict.HOLD, verdict(0.35, CarryIntent.OPENING, config), "still qualifies")
        assertEquals(SignalVerdict.EXIT, verdict(0.10, CarryIntent.OPENING, config), "reason gone")
    }

    @Test
    fun `the position cap blocks new entries`() {
        assertEquals(SignalVerdict.ENTER, verdict(0.35, null, config, openPositions = 2))
        assertEquals(SignalVerdict.STAND_ASIDE, verdict(0.35, null, config, openPositions = 3))
    }

    @Test
    fun `the position cap never blocks an exit`() {
        // A full book must always be able to unwind, or it could never get back under the cap.
        assertEquals(SignalVerdict.EXIT, verdict(-0.05, CarryIntent.HOLDING, config, openPositions = 99))
        assertEquals(SignalVerdict.EXIT, verdict(-0.05, CarryIntent.CLOSING, config, openPositions = 99))
    }

    @Test
    fun `thresholds come from config rather than being hardcoded`() {
        val loose =
            CarryConfig.fromEnvironment(
                mapOf(CarryConfig.ENTRY_ANN to "0.10", CarryConfig.EXIT_ANN to "0.05")::get,
            )
        assertEquals(SignalVerdict.ENTER, verdict(0.15, null, loose))
        assertEquals(SignalVerdict.EXIT, verdict(0.04, CarryIntent.HOLDING, loose))
    }
}
