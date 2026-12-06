package com.banjii.bot.performance

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class TradeAnalyticsCalculatorTest {
    @Test
    fun `calculates trade analytics from approved trades and rejected reasons`() {
        val analytics =
            TradeAnalyticsCalculator.calculate(
                records =
                    listOf(
                        record(
                            timestamp = "2026-05-07T10:00:00Z",
                            tradeSignal = TradeSignal.WOULD_BUY,
                            riskApproved = true,
                            riskReason = "Signal approved by risk engine",
                            eurBalance = 800.0,
                            btcBalance = 2.0,
                            latestPrice = 100.0,
                        ),
                        record(
                            timestamp = "2026-05-07T10:30:00Z",
                            tradeSignal = TradeSignal.HOLD,
                            riskApproved = false,
                            riskReason = "No trade signal generated",
                            eurBalance = 800.0,
                            btcBalance = 2.0,
                            latestPrice = 110.0,
                        ),
                        record(
                            timestamp = "2026-05-07T11:00:00Z",
                            tradeSignal = TradeSignal.WOULD_SELL,
                            riskApproved = true,
                            riskReason = "Signal approved by risk engine",
                            eurBalance = 910.0,
                            btcBalance = 1.0,
                            latestPrice = 120.0,
                        ),
                        record(
                            timestamp = "2026-05-07T11:30:00Z",
                            tradeSignal = TradeSignal.WOULD_BUY,
                            riskApproved = false,
                            riskReason = "Buy cooldown active",
                            eurBalance = 910.0,
                            btcBalance = 1.0,
                            latestPrice = 120.0,
                        ),
                        record(
                            timestamp = "2026-05-07T12:00:00Z",
                            tradeSignal = TradeSignal.WOULD_BUY,
                            riskApproved = false,
                            riskReason = "BTC exposure 57.1% exceeds maximum allowed threshold 50.0%",
                            eurBalance = 910.0,
                            btcBalance = 1.0,
                            latestPrice = 120.0,
                        ),
                    ),
                initialEurBalance = 1000.0,
            )

        assertThat(analytics.realizedPnl).isEqualTo(10.0)
        assertThat(analytics.unrealizedPnl).isEqualTo(20.0)
        assertThat(analytics.averageEntryPrice).isEqualTo(100.0)
        assertThat(analytics.totalApprovedTrades).isEqualTo(2)
        assertThat(analytics.totalApprovedBuys).isEqualTo(1)
        assertThat(analytics.totalApprovedSells).isEqualTo(1)
        assertThat(analytics.averageBuyPrice).isEqualTo(100.0)
        assertThat(analytics.averageSellPrice).isEqualTo(110.0)
        assertThat(analytics.averageHoldDurationMinutes).isEqualTo(60.0)
        assertThat(analytics.rejectionReasonSummary).isEqualTo(
            mapOf(
                "BTC exposure exceeds threshold" to 1,
                "Buy cooldown active" to 1,
                "No trade signal generated" to 1,
            ),
        )
    }

    private fun record(
        timestamp: String,
        tradeSignal: TradeSignal,
        riskApproved: Boolean,
        riskReason: String,
        eurBalance: Double,
        btcBalance: Double,
        latestPrice: Double,
    ): DecisionRecord {
        val portfolioValue = eurBalance + (btcBalance * latestPrice)

        return DecisionRecord(
            timestamp = timestamp,
            symbol = "BTCEUR",
            latestPrice = latestPrice,
            sma20 = latestPrice,
            volatilityPercent = 1.0,
            recentHigh = latestPrice,
            recentLow = latestPrice,
            marketRegime = MarketRegime.RANGE.name,
            tradeSignal = tradeSignal.name,
            riskApproved = riskApproved,
            riskReason = riskReason,
            eurBalance = eurBalance,
            btcBalance = btcBalance,
            portfolioValue = portfolioValue,
            btcExposurePercent = if (portfolioValue > 0.0) (btcBalance * latestPrice / portfolioValue) * 100 else 0.0,
            pnl = portfolioValue - 1000.0,
        )
    }
}
