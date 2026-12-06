package com.banjii.bot.strategy.adaptive

import com.banjii.bot.config.CampaignConfig
import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AdaptiveDownsideReleaseDeciderTest {
    private val decider = AdaptiveDownsideReleaseDecider()

    @Test
    fun `returns passthrough when feature disabled`() {
        val decision =
            decider.decide(
                originalSignal = TradeSignal.HOLD,
                marketRegime = MarketRegime.TREND_DOWN,
                volatilityPercent = 2.5,
                historicalRecords = emptyList(),
                campaignConfig = config(adaptiveEnabled = false),
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.allocationPercentOverride).isNull()
    }

    @Test
    fun `tier1 converts hold to sell with tier1 overrides`() {
        val history = trendDownHistory(size = 3, lastVolatility = 2.0)
        val decision =
            decider.decide(
                originalSignal = TradeSignal.HOLD,
                marketRegime = MarketRegime.TREND_DOWN,
                volatilityPercent = 2.3,
                historicalRecords = history,
                campaignConfig = config(),
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.WOULD_SELL)
        assertThat(decision.allocationPercentOverride).isEqualTo(8.0)
        assertThat(decision.trendDownTargetExposureOverride).isEqualTo(52.0)
        assertThat(decision.sellCooldownMinutesOverride).isEqualTo(60L)
    }

    @Test
    fun `tier2 applies stronger overrides`() {
        val history = trendDownHistory(size = 5, lastVolatility = 2.0)
        val decision =
            decider.decide(
                originalSignal = TradeSignal.HOLD,
                marketRegime = MarketRegime.TREND_DOWN,
                volatilityPercent = 2.6,
                historicalRecords = history,
                campaignConfig = config(),
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.WOULD_SELL)
        assertThat(decision.allocationPercentOverride).isEqualTo(12.0)
        assertThat(decision.trendDownTargetExposureOverride).isEqualTo(49.0)
        assertThat(decision.sellCooldownMinutesOverride).isEqualTo(45L)
    }

    @Test
    fun `blocks when volatility expansion required but absent`() {
        val history = trendDownHistory(size = 5, lastVolatility = 2.5)
        val decision =
            decider.decide(
                originalSignal = TradeSignal.HOLD,
                marketRegime = MarketRegime.TREND_DOWN,
                volatilityPercent = 2.4,
                historicalRecords = history,
                campaignConfig = config(),
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.trendDownTargetExposureOverride).isNull()
    }

    @Test
    fun `respects max release count in trend-down window`() {
        val history =
            trendDownHistory(size = 5, lastVolatility = 2.0) +
                adaptiveReleaseSellRecord() +
                adaptiveReleaseSellRecord()
        val decision =
            decider.decide(
                originalSignal = TradeSignal.HOLD,
                marketRegime = MarketRegime.TREND_DOWN,
                volatilityPercent = 2.8,
                historicalRecords = history,
                campaignConfig = config(maxReleases = 2),
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
    }

    private fun config(
        adaptiveEnabled: Boolean = true,
        maxReleases: Int = 2,
    ): CampaignConfig =
        CampaignConfig(
            trendCampaignEnabled = true,
            trendCampaignMinTrendUpCandles = 6,
            trendCampaignExitConfirmCandles = 3,
            trendCampaignCooldownMinutesAfterExit = 60,
            trendCampaignSingleEntryEnabled = true,
            trendCampaignEntryAllocationPercent = 5.0,
            trendCampaignMaxEntryExposurePercent = 65.0,
            trendCampaignRetentionEnabled = true,
            trendCampaignRetentionFloorPercent = 45.0,
            trendCampaignRetentionAllowSellAbovePercent = 60.0,
            trendCampaignPartialSellAllocationPercent = 5.0,
            trendCampaignRetentionWindowMinutes = 180,
            campaignQualityScoringEnabled = true,
            campaignQualityMinScore = 70.0,
            campaignQualityMaxVolatilityPercent = 2.8,
            campaignQualityMaxSma20PremiumPercent = 1.2,
            campaignQualityRecentHighVolatilityLookbackCandles = 8,
            trendEpisodeEnabled = true,
            trendEpisodeExitConfirmCandles = 3,
            trendEpisodeSingleEntryEnabled = true,
            trendEpisodeEntryAllocationPercent = 5.0,
            trendEpisodeMaxEntryExposurePercent = 65.0,
            trendEpisodeRetentionEnabled = true,
            trendEpisodePartialSellAllocationPercent = 5.0,
            trendEpisodeRetentionFloorPercent = 45.0,
            trendEpisodeRetentionAllowSellAbovePercent = 60.0,
            trendEpisodeRetentionWindowMinutes = 180,
            adaptiveDownsideReleaseEnabled = adaptiveEnabled,
            adaptiveDownsideTier1PersistenceCandles = 3,
            adaptiveDownsideTier2PersistenceCandles = 5,
            adaptiveDownsideTier1TrendDownTargetBtcExposurePercent = 52.0,
            adaptiveDownsideTier2TrendDownTargetBtcExposurePercent = 49.0,
            adaptiveDownsideTier1SellCooldownMinutes = 60,
            adaptiveDownsideTier2SellCooldownMinutes = 45,
            adaptiveDownsideAllowReleaseOnHold = true,
            adaptiveDownsideTier1ReleaseAllocationPercent = 8.0,
            adaptiveDownsideTier2ReleaseAllocationPercent = 12.0,
            adaptiveDownsideRequireVolatilityExpansion = true,
            adaptiveDownsideMaxReleaseSignalsPerTrendDownWindow = maxReleases,
        )

    private fun trendDownHistory(
        size: Int,
        lastVolatility: Double,
    ): List<DecisionRecord> =
        (1..size).map {
            record(
                tradeSignal = TradeSignal.HOLD.name,
                strategyReason = "baseline",
                volatility = if (it == size) lastVolatility else 1.9,
            )
        }

    private fun adaptiveReleaseSellRecord(): DecisionRecord =
        record(
            tradeSignal = TradeSignal.WOULD_SELL.name,
            strategyReason = AdaptiveDownsideReleaseReasons.ADAPTIVE_DOWNSIDE_RELEASE,
            riskApproved = true,
            volatility = 2.2,
        )

    private fun record(
        tradeSignal: String,
        strategyReason: String,
        riskApproved: Boolean = false,
        volatility: Double = 2.0,
    ): DecisionRecord =
        DecisionRecord(
            timestamp = "2026-05-19T00:00:00Z",
            symbol = "BTCEUR",
            latestPrice = 65000.0,
            sma20 = 64900.0,
            volatilityPercent = volatility,
            recentHigh = 66000.0,
            recentLow = 64000.0,
            marketRegime = MarketRegime.TREND_DOWN.name,
            tradeSignal = tradeSignal,
            strategyReason = strategyReason,
            riskApproved = riskApproved,
            riskReason = if (riskApproved) "approved" else "blocked",
            eurBalance = 500.0,
            btcBalance = 0.005,
            portfolioValue = 825.0,
            pnl = 5.0,
        )
}
