package com.banjii.bot.performance

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.DecisionRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CanaryMonitoringReportServiceTest {
    @Test
    fun `summarizes only C02 records in the latest 24 hour window`() {
        val repository =
            InMemoryDecisionRepository(
                listOf(
                    record(
                        timestamp = "2026-05-08T10:00:00Z",
                        strategyVersion = "V1.2",
                        experimentName = null,
                        signal = TradeSignal.WOULD_BUY,
                        riskApproved = true,
                        btcExposurePercent = 50.0,
                        totalEstimatedCostEur = 1.0,
                    ),
                    record(
                        timestamp = "2026-05-09T10:00:00Z",
                        strategyVersion = "C02",
                        experimentName = "trend-campaign-c02",
                        signal = TradeSignal.WOULD_BUY,
                        riskApproved = true,
                        btcExposurePercent = 51.0,
                        totalEstimatedCostEur = 0.5,
                    ),
                    record(
                        timestamp = "2026-05-09T11:00:00Z",
                        strategyVersion = "C02",
                        experimentName = "trend-campaign-c02",
                        signal = TradeSignal.HOLD,
                        riskApproved = false,
                        btcExposurePercent = 52.0,
                        totalEstimatedCostEur = 0.0,
                    ),
                ),
            )

        val report =
            CanaryMonitoringReportService(repository).generateReport(
                symbol = "BTCEUR",
                executionMode = "PAPER",
                tradingEnabled = false,
                killSwitchEnabled = true,
            )

        assertThat(report.executionMode).isEqualTo("PAPER")
        assertThat(report.tradingEnabled).isFalse()
        assertThat(report.killSwitchEnabled).isTrue()
        assertThat(report.totalCanaryRecords).isEqualTo(2)
        assertThat(report.recordsInWindow).isEqualTo(2)
        assertThat(report.approvedBuys).isEqualTo(1)
        assertThat(report.approvedSells).isEqualTo(0)
        assertThat(report.holdSignals).isEqualTo(1)
        assertThat(report.tradesInWindow).isEqualTo(1)
        assertThat(report.totalEstimatedCosts).isEqualTo(0.5)
        assertThat(report.currentBtcExposurePercent).isEqualTo(52.0)
        assertThat(report.minBtcExposurePercent).isEqualTo(51.0)
        assertThat(report.maxBtcExposurePercent).isEqualTo(52.0)
        assertThat(report.exposureDriftPercent).isEqualTo(1.0)
        assertThat(report.stopConditionHints).isEmpty()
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
        strategyVersion: String,
        experimentName: String?,
        signal: TradeSignal,
        riskApproved: Boolean,
        btcExposurePercent: Double,
        totalEstimatedCostEur: Double,
    ): DecisionRecord =
        DecisionRecord(
            timestamp = timestamp,
            symbol = "BTCEUR",
            latestPrice = 68000.0,
            sma20 = 68000.0,
            volatilityPercent = 1.0,
            recentHigh = 68100.0,
            recentLow = 67900.0,
            marketRegime = "RANGE",
            tradeSignal = signal.name,
            strategyVersion = strategyVersion,
            experimentName = experimentName,
            strategyReason = "test strategy reason",
            riskApproved = riskApproved,
            riskReason = "test risk reason",
            eurBalance = 500.0,
            btcBalance = 0.007,
            portfolioValue = 1000.0,
            btcExposurePercent = btcExposurePercent,
            pnl = 0.0,
            totalEstimatedCostEur = totalEstimatedCostEur,
        )
}
