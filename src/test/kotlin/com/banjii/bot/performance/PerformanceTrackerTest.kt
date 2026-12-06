package com.banjii.bot.performance

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.DecisionRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PerformanceTrackerTest {
    @Test
    fun `benchmark comparison uses first and latest records`() {
        val tracker =
            PerformanceTracker(
                InMemoryDecisionRepository(
                    listOf(
                        record(
                            timestamp = "2026-05-07T12:12:18Z",
                            latestPrice = 75000.0,
                            portfolioValue = 1030.0,
                        ),
                        record(
                            timestamp = "2026-05-07T10:32:17Z",
                            latestPrice = 50000.0,
                            portfolioValue = 1000.0,
                        ),
                    ),
                ),
            )

        val report = tracker.generateReport()

        assertThat(report.benchmarkStartPrice).isEqualTo(50000.0)
        assertThat(report.benchmarkCurrentValue).isEqualTo(1500.0)
        assertThat(report.benchmarkPnl).isEqualTo(500.0)
        assertThat(report.botVsBenchmark).isEqualTo(-470.0)
        assertThat(report.totalEstimatedFees).isEqualTo(0.3)
        assertThat(report.totalEstimatedSlippageCosts).isEqualTo(0.15)
        assertThat(report.totalEstimatedTradingCosts).isEqualTo(0.45)
    }

    private class InMemoryDecisionRepository(
        private val records: List<DecisionRecord>,
    ) : DecisionRepository {
        override fun save(record: DecisionRecord) = Unit

        override fun findAll(): List<DecisionRecord> = records

        override fun findAll(symbol: String): List<DecisionRecord> = records.filter { it.symbol == symbol }

        override fun findLatestApprovedBuy(symbol: String): DecisionRecord? = null

        override fun findLatestApprovedTrendUpBuy(symbol: String): DecisionRecord? = null

        override fun findLatestApprovedSell(symbol: String): DecisionRecord? = null
    }

    private fun record(
        timestamp: String,
        latestPrice: Double,
        portfolioValue: Double,
    ): DecisionRecord =
        DecisionRecord(
            timestamp = timestamp,
            symbol = "BTCEUR",
            latestPrice = latestPrice,
            sma20 = latestPrice,
            volatilityPercent = 1.0,
            recentHigh = latestPrice,
            recentLow = latestPrice,
            marketRegime = "RANGE",
            tradeSignal = TradeSignal.HOLD.name,
            riskApproved = false,
            riskReason = "No trade signal generated",
            eurBalance = 1000.0,
            btcBalance = 0.0,
            portfolioValue = portfolioValue,
            pnl = portfolioValue - 1000.0,
            estimatedFeeEur = 0.15,
            estimatedSlippageCostEur = 0.075,
            totalEstimatedCostEur = 0.225,
        )
}
