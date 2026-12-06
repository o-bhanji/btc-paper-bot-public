package com.banjii.bot.strategy.campaign

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.MarketRegime
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CampaignQualityScorerTest {
    private val scorer = CampaignQualityScorer()

    @Test
    fun `returns zero when sma20 is non-positive`() {
        val score =
            scorer.score(
                input(sma20 = 0.0),
            )

        assertThat(score).isEqualTo(0.0)
    }

    @Test
    fun `high quality trend-up conditions produce strong score`() {
        val score =
            scorer.score(
                input(
                    latestPrice = 101.0,
                    sma20 = 100.0,
                    volatilityPercent = 1.0,
                    historicalRecords = trendUpRecords(8),
                ),
            )

        assertThat(score).isGreaterThan(70.0)
    }

    @Test
    fun `high volatility reduces score`() {
        val score =
            scorer.score(
                input(
                    latestPrice = 101.0,
                    sma20 = 100.0,
                    volatilityPercent = 10.0,
                    historicalRecords = trendUpRecords(8),
                ),
            )

        assertThat(score).isLessThan(70.0)
    }

    @Test
    fun `price below sma20 penalizes structure ratio`() {
        val score =
            scorer.score(
                input(
                    latestPrice = 99.0,
                    sma20 = 100.0,
                    volatilityPercent = 1.0,
                    historicalRecords = trendUpRecords(8),
                ),
            )

        assertThat(score).isLessThan(70.0)
    }

    @Test
    fun `recent high volatility regime drops stability score`() {
        val records = trendUpRecords(7) + record(regime = MarketRegime.HIGH_VOLATILITY)
        val score = scorer.score(input(historicalRecords = records))

        assertThat(score).isLessThan(70.0)
    }

    private fun input(
        latestPrice: Double = 101.0,
        sma20: Double = 100.0,
        volatilityPercent: Double = 1.0,
        historicalRecords: List<DecisionRecord> = trendUpRecords(8),
    ): CampaignQualityScoreInput =
        CampaignQualityScoreInput(
            latestPrice = latestPrice,
            sma20 = sma20,
            volatilityPercent = volatilityPercent,
            minTrendUpCandles = 6,
            maxVolatilityPercent = 4.0,
            maxSma20PremiumPercent = 3.0,
            recentHighVolatilityLookbackCandles = 8,
            historicalRecords = historicalRecords,
        )

    private fun trendUpRecords(count: Int): List<DecisionRecord> {
        return (1..count).map { record(regime = MarketRegime.TREND_UP) }
    }

    private fun record(regime: MarketRegime): DecisionRecord =
        DecisionRecord(
            timestamp = "2026-05-20T00:00:00Z",
            symbol = "BTCEUR",
            latestPrice = 66000.0,
            sma20 = 65500.0,
            volatilityPercent = 1.5,
            recentHigh = 66500.0,
            recentLow = 65000.0,
            marketRegime = regime.name,
            tradeSignal = "HOLD",
            riskApproved = false,
            riskReason = "n/a",
            eurBalance = 500.0,
            btcBalance = 0.005,
            portfolioValue = 830.0,
            pnl = 0.0,
        )
}
