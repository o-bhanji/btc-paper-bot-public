package com.banjii.bot.position

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.TradeSignal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class PositionManagerTest {
    private val positionManager = PositionManager()

    @Test
    fun `proposes buy when exposure is meaningfully below target`() {
        val decision =
            positionManager.decide(
                portfolio = portfolio(eurBalance = 900.0, btcBalance = 1.0, lastPrice = 100.0),
                regime = MarketRegime.TREND_UP,
                trendUpTargetBtcExposurePercent = 75.0,
                rebalanceThresholdPercent = 10.0,
                rebalanceAllocationPercent = 15.0,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(decision.reason).isEqualTo("Rebalance buy toward regime target exposure")
        assertThat(decision.tradeAllocationPercentOverride).isEqualTo(15.0)
    }

    @Test
    fun `proposes sell when exposure is meaningfully above target`() {
        val decision =
            positionManager.decide(
                portfolio = portfolio(eurBalance = 200.0, btcBalance = 8.0, lastPrice = 100.0),
                regime = MarketRegime.TREND_DOWN,
                trendDownTargetBtcExposurePercent = 35.0,
                rebalanceThresholdPercent = 10.0,
                rebalanceAllocationPercent = 15.0,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.WOULD_SELL)
        assertThat(decision.reason).isEqualTo("Rebalance sell toward regime target exposure")
        assertThat(decision.tradeAllocationPercentOverride).isEqualTo(15.0)
    }

    @Test
    fun `holds when exposure is within target band`() {
        val decision =
            positionManager.decide(
                portfolio = portfolio(eurBalance = 450.0, btcBalance = 5.5, lastPrice = 100.0),
                regime = MarketRegime.RANGE,
                rangeTargetBtcExposurePercent = 55.0,
                rebalanceThresholdPercent = 10.0,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo("Exposure within target band")
        assertThat(decision.tradeAllocationPercentOverride).isNull()
    }

    @Test
    fun `holds when rebalance cooldown is active`() {
        val decision =
            positionManager.decide(
                portfolio = portfolio(eurBalance = 900.0, btcBalance = 1.0, lastPrice = 100.0),
                regime = MarketRegime.TREND_UP,
                latestApprovedRebalance = approvedRebalance("2026-05-08T10:00:00Z"),
                currentTimestamp = Instant.parse("2026-05-08T12:00:00Z"),
                rebalanceCooldownMinutes = 240,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo("Rebalance cooldown active")
    }

    private fun portfolio(
        eurBalance: Double,
        btcBalance: Double,
        lastPrice: Double,
    ): PaperPortfolio {
        val portfolioValue = eurBalance + (btcBalance * lastPrice)

        return PaperPortfolio(
            eurBalance = eurBalance,
            btcBalance = btcBalance,
            initialEurBalance = 1000.0,
            lastPrice = lastPrice,
            portfolioValue = portfolioValue,
            pnl = portfolioValue - 1000.0,
        )
    }

    private fun approvedRebalance(timestamp: String): DecisionRecord =
        DecisionRecord(
            timestamp = timestamp,
            symbol = "BTCEUR",
            latestPrice = 100.0,
            sma20 = 100.0,
            volatilityPercent = 1.0,
            recentHigh = 100.0,
            recentLow = 100.0,
            marketRegime = MarketRegime.TREND_UP.name,
            tradeSignal = TradeSignal.WOULD_BUY.name,
            decisionSource = "POSITION",
            riskApproved = true,
            riskReason = "Signal approved by risk engine",
            eurBalance = 900.0,
            btcBalance = 1.0,
            portfolioValue = 1000.0,
            pnl = 0.0,
        )
}
