package com.banjii.bot.performance

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.DecisionRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.jupiter.api.Test

class CloudPerformanceReportServiceTest {
    @Test
    fun `latest values come from the record with the maximum timestamp`() {
        val repository =
            InMemoryDecisionRepository(
                listOf(
                    record(
                        timestamp = "2026-05-07T12:12:18Z",
                        latestPrice = 69000.0,
                        portfolioValue = 1005.0,
                        btcExposurePercent = 42.0,
                        pnl = 5.0,
                    ),
                    record(
                        timestamp = "2026-05-07T10:32:17Z",
                        latestPrice = 68572.52,
                        portfolioValue = 999.65,
                        btcExposurePercent = 19.97,
                        pnl = -0.35,
                    ),
                ),
            )

        val report = CloudPerformanceReportService(repository).generateReport("BTCEUR")

        assertThat(report.latestDecisionTimestamp).isEqualTo("2026-05-07T12:12:18Z")
        assertThat(report.latestPrice).isEqualTo(69000.0)
        assertThat(report.latestPortfolioValue).isEqualTo(1005.0)
        assertThat(report.latestBtcExposurePercent).isEqualTo(42.0)
        assertThat(report.latestPnl).isEqualTo(5.0)
        assertThat(report.benchmarkStartPrice).isEqualTo(68572.52)
        assertThat(report.benchmarkCurrentValue).isCloseTo(1005.881802214648, offset(0.0000001))
        assertThat(report.benchmarkPnl).isCloseTo(6.231802214648042, offset(0.0000001))
        assertThat(report.botVsBenchmark).isCloseTo(-0.8818022146480189, offset(0.0000001))
        assertThat(report.totalEstimatedFees).isEqualTo(0.3)
        assertThat(report.totalEstimatedSlippageCosts).isEqualTo(0.15)
        assertThat(report.totalEstimatedTradingCosts).isEqualTo(0.45)
        assertThat(report.orderIntentStatusCounts).isEqualTo(emptyMap<String, Int>())
    }

    @Test
    fun `trade analytics are marked unreliable when first record starts in position`() {
        val repository =
            InMemoryDecisionRepository(
                listOf(
                    record(
                        timestamp = "2026-05-07T10:32:17Z",
                        latestPrice = 68000.0,
                        portfolioValue = 1000.0,
                        btcExposurePercent = 60.0,
                        pnl = 0.0,
                        eurBalance = 400.0,
                        btcBalance = 0.008823529411764706,
                    ),
                    record(
                        timestamp = "2026-05-07T12:12:18Z",
                        latestPrice = 69000.0,
                        portfolioValue = 1005.0,
                        btcExposurePercent = 62.0,
                        pnl = 5.0,
                        eurBalance = 395.0,
                        btcBalance = 0.008840579710144928,
                    ),
                ),
            )

        val report = CloudPerformanceReportService(repository).generateReport("BTCEUR")

        assertThat(report.tradeAnalyticsReliable).isFalse()
        assertThat(report.tradeAnalyticsWarning)
            .isEqualTo("Trade analytics are based on a truncated history slice (first record is already in-position).")
    }

    @Test
    fun `filters by execution mode and from timestamp`() {
        val repository =
            InMemoryDecisionRepository(
                listOf(
                    record(
                        timestamp = "2026-05-07T10:00:00Z",
                        latestPrice = 68000.0,
                        portfolioValue = 1000.0,
                        btcExposurePercent = 0.0,
                        pnl = 0.0,
                        executionMode = "PAPER",
                    ),
                    record(
                        timestamp = "2026-05-08T10:00:00Z",
                        latestPrice = 68100.0,
                        portfolioValue = 1001.0,
                        btcExposurePercent = 10.0,
                        pnl = 1.0,
                        executionMode = "LIVE",
                    ),
                    record(
                        timestamp = "2026-05-09T10:00:00Z",
                        latestPrice = 68200.0,
                        portfolioValue = 1002.0,
                        btcExposurePercent = 20.0,
                        pnl = 2.0,
                        executionMode = "LIVE",
                    ),
                ),
            )

        val report =
            CloudPerformanceReportService(repository).generateReport(
                symbol = "BTCEUR",
                filterExecutionMode = "LIVE",
                filterFromTimestamp = "2026-05-09T00:00:00Z",
            )

        assertThat(report.totalRuns).isEqualTo(1)
        assertThat(report.latestDecisionTimestamp).isEqualTo("2026-05-09T10:00:00Z")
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
        btcExposurePercent: Double,
        pnl: Double,
        executionMode: String = "PAPER",
        eurBalance: Double = 1000.0,
        btcBalance: Double = 0.0,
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
            executionMode = executionMode,
            eurBalance = eurBalance,
            btcBalance = btcBalance,
            portfolioValue = portfolioValue,
            btcExposurePercent = btcExposurePercent,
            pnl = pnl,
            estimatedFeeEur = 0.15,
            estimatedSlippageCostEur = 0.075,
            totalEstimatedCostEur = 0.225,
        )
}
