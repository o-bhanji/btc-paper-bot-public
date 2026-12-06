package com.banjii.bot.strategy

import com.banjii.bot.model.MarketRegime
import java.time.Duration
import java.time.Instant

class TrendCampaignTracker(
    private val minTrendUpCandles: Int = 6,
    private val exitConfirmCandles: Int = 12,
    private val cooldownMinutesAfterExit: Long = 1440,
) {
    private var active = false
    private var entryUsed = false
    private var consecutiveTrendUpCandles = 0
    private var nonTrendUpCandles = 0
    private var latestExitTimestamp: Instant? = null

    fun update(
        regime: MarketRegime,
        currentTimestamp: Instant,
    ): TrendCampaignState {
        if (regime == MarketRegime.TREND_UP) {
            consecutiveTrendUpCandles++
            nonTrendUpCandles = 0

            if (!active && consecutiveTrendUpCandles >= minTrendUpCandles && !isCooldownActive(currentTimestamp)) {
                active = true
                entryUsed = false
            }

            return state()
        }

        consecutiveTrendUpCandles = 0
        if (active) {
            nonTrendUpCandles++
            if (nonTrendUpCandles >= exitConfirmCandles) {
                active = false
                entryUsed = false
                nonTrendUpCandles = 0
                latestExitTimestamp = currentTimestamp
            }
        }

        return state()
    }

    fun markEntryUsed() {
        if (active) {
            entryUsed = true
        }
    }

    private fun isCooldownActive(currentTimestamp: Instant): Boolean {
        val exitTimestamp = latestExitTimestamp ?: return false

        return Duration.between(exitTimestamp, currentTimestamp).toMinutes() < cooldownMinutesAfterExit
    }

    private fun state(): TrendCampaignState =
        TrendCampaignState(
            active = active,
            entryUsed = entryUsed,
        )
}
