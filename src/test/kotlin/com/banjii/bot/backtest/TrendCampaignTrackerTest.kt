package com.banjii.bot.backtest

import com.banjii.bot.model.MarketRegime
import com.banjii.bot.strategy.TrendCampaignTracker
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class TrendCampaignTrackerTest {
    @Test
    fun `campaign starts only after minimum trend up candles`() {
        val tracker = TrendCampaignTracker(minTrendUpCandles = 3)

        assertThat(tracker.update(MarketRegime.TREND_UP, instant(0)).active).isFalse()
        assertThat(tracker.update(MarketRegime.TREND_UP, instant(15)).active).isFalse()
        assertThat(tracker.update(MarketRegime.TREND_UP, instant(30)).active).isTrue()
    }

    @Test
    fun `campaign does not end until exit confirmation candles`() {
        val tracker = TrendCampaignTracker(minTrendUpCandles = 2, exitConfirmCandles = 3)

        tracker.update(MarketRegime.TREND_UP, instant(0))
        tracker.update(MarketRegime.TREND_UP, instant(15))
        assertThat(tracker.update(MarketRegime.RANGE, instant(30)).active).isTrue()
        assertThat(tracker.update(MarketRegime.RANGE, instant(45)).active).isTrue()
        assertThat(tracker.update(MarketRegime.RANGE, instant(60)).active).isFalse()
    }

    @Test
    fun `new campaign is blocked during cooldown after exit`() {
        val tracker =
            TrendCampaignTracker(
                minTrendUpCandles = 2,
                exitConfirmCandles = 1,
                cooldownMinutesAfterExit = 1440,
            )

        tracker.update(MarketRegime.TREND_UP, instant(0))
        tracker.update(MarketRegime.TREND_UP, instant(15))
        tracker.update(MarketRegime.RANGE, instant(30))
        assertThat(tracker.update(MarketRegime.TREND_UP, instant(45)).active).isFalse()
        assertThat(tracker.update(MarketRegime.TREND_UP, instant(60)).active).isFalse()
    }

    @Test
    fun `new campaign is allowed after cooldown expires`() {
        val tracker =
            TrendCampaignTracker(
                minTrendUpCandles = 2,
                exitConfirmCandles = 1,
                cooldownMinutesAfterExit = 60,
            )

        tracker.update(MarketRegime.TREND_UP, instant(0))
        tracker.update(MarketRegime.TREND_UP, instant(15))
        tracker.update(MarketRegime.RANGE, instant(30))
        assertThat(tracker.update(MarketRegime.TREND_UP, instant(45)).active).isFalse()
        assertThat(tracker.update(MarketRegime.TREND_UP, instant(91)).active).isTrue()
    }

    @Test
    fun `only one entry is allowed per campaign`() {
        val tracker = TrendCampaignTracker(minTrendUpCandles = 1)

        val activeState = tracker.update(MarketRegime.TREND_UP, instant(0))
        assertThat(activeState.active).isTrue()
        assertThat(activeState.entryUsed).isFalse()
        tracker.markEntryUsed()

        val nextState = tracker.update(MarketRegime.TREND_UP, instant(15))
        assertThat(nextState.active).isTrue()
        assertThat(nextState.entryUsed).isTrue()
    }

    private fun instant(minutes: Long): Instant = Instant.parse("2026-05-07T00:00:00Z").plusSeconds(minutes * 60)
}
