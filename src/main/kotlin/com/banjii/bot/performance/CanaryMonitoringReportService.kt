package com.banjii.bot.performance

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.DecisionRepository
import java.time.Duration
import java.time.Instant

class CanaryMonitoringReportService(
    private val decisionRepository: DecisionRepository,
) {
    fun generateReport(
        symbol: String,
        strategyVersion: String = C02_STRATEGY_VERSION,
        experimentName: String = C02_EXPERIMENT_NAME,
        executionMode: String = "PAPER",
        tradingEnabled: Boolean = false,
        killSwitchEnabled: Boolean = true,
        windowHours: Long = DEFAULT_WINDOW_HOURS,
        maxExpectedTrades: Int = DEFAULT_MAX_EXPECTED_DAILY_TRADES,
        maxExpectedExposurePercent: Double = DEFAULT_MAX_EXPECTED_EXPOSURE_PERCENT,
    ): CanaryMonitoringReport {
        val canaryRecords =
            decisionRepository.findAll(symbol)
                .filter {
                    it.strategyVersion == strategyVersion &&
                        it.experimentName == experimentName
                }
                .sortedBy { Instant.parse(it.timestamp) }

        if (canaryRecords.isEmpty()) {
            return emptyReport(
                symbol = symbol,
                strategyVersion = strategyVersion,
                experimentName = experimentName,
                executionMode = executionMode,
                tradingEnabled = tradingEnabled,
                killSwitchEnabled = killSwitchEnabled,
                windowHours = windowHours,
            )
        }

        val latestRecord = canaryRecords.last()
        val windowStart = Instant.parse(latestRecord.timestamp).minus(Duration.ofHours(windowHours))
        val windowRecords =
            canaryRecords.filter {
                !Instant.parse(it.timestamp).isBefore(windowStart)
            }
        val firstWindowRecord = windowRecords.first()
        val approvedBuys = windowRecords.countSignalApproval(TradeSignal.WOULD_BUY, approved = true)
        val approvedSells = windowRecords.countSignalApproval(TradeSignal.WOULD_SELL, approved = true)
        val rejectedBuys = windowRecords.countSignalApproval(TradeSignal.WOULD_BUY, approved = false)
        val rejectedSells = windowRecords.countSignalApproval(TradeSignal.WOULD_SELL, approved = false)
        val tradesInWindow = approvedBuys + approvedSells
        val minExposure = windowRecords.minOf { it.btcExposurePercent }
        val maxExposure = windowRecords.maxOf { it.btcExposurePercent }

        return CanaryMonitoringReport(
            symbol = symbol,
            strategyVersion = strategyVersion,
            experimentName = experimentName,
            executionMode = executionMode,
            tradingEnabled = tradingEnabled,
            killSwitchEnabled = killSwitchEnabled,
            windowHours = windowHours,
            totalCanaryRecords = canaryRecords.size,
            recordsInWindow = windowRecords.size,
            firstCanaryTimestamp = canaryRecords.first().timestamp,
            latestCanaryTimestamp = latestRecord.timestamp,
            approvedBuys = approvedBuys,
            approvedSells = approvedSells,
            rejectedBuys = rejectedBuys,
            rejectedSells = rejectedSells,
            holdSignals = windowRecords.count { it.tradeSignal == TradeSignal.HOLD.name },
            pauseSignals = windowRecords.count { it.tradeSignal == TradeSignal.PAUSE_GRID.name },
            tradesInWindow = tradesInWindow,
            totalEstimatedCosts = windowRecords.sumOf { it.totalEstimatedCostEur },
            currentBtcExposurePercent = latestRecord.btcExposurePercent,
            minBtcExposurePercent = minExposure,
            maxBtcExposurePercent = maxExposure,
            exposureDriftPercent = latestRecord.btcExposurePercent - firstWindowRecord.btcExposurePercent,
            latestPortfolioValue = latestRecord.portfolioValue,
            latestPnl = latestRecord.pnl,
            latestMarketRegime = latestRecord.marketRegime,
            latestTradeSignal = latestRecord.tradeSignal,
            latestStrategyReason = latestRecord.strategyReason,
            latestRiskReason = latestRecord.riskReason,
            stopConditionHints =
                stopConditionHints(
                    records = windowRecords,
                    tradesInWindow = tradesInWindow,
                    maxExposure = maxExposure,
                    maxExpectedTrades = maxExpectedTrades,
                    maxExpectedExposurePercent = maxExpectedExposurePercent,
                ),
        )
    }

    private fun List<DecisionRecord>.countSignalApproval(
        signal: TradeSignal,
        approved: Boolean,
    ): Int =
        count {
            it.tradeSignal == signal.name &&
                it.riskApproved == approved
        }

    private fun stopConditionHints(
        records: List<DecisionRecord>,
        tradesInWindow: Int,
        maxExposure: Double,
        maxExpectedTrades: Int,
        maxExpectedExposurePercent: Double,
    ): List<String> {
        val hints = mutableListOf<String>()

        if (tradesInWindow > maxExpectedTrades) {
            hints += "Trade frequency above $maxExpectedTrades approved trades in monitoring window"
        }
        if (maxExposure > maxExpectedExposurePercent) {
            hints += "BTC exposure exceeded ${ReportFormat.percent(maxExpectedExposurePercent)}"
        }
        if (records.any { it.strategyVersion.isBlank() || it.experimentName.isNullOrBlank() }) {
            hints += "Strategy attribution missing on one or more canary records"
        }

        return hints
    }

    private fun emptyReport(
        symbol: String,
        strategyVersion: String,
        experimentName: String,
        executionMode: String,
        tradingEnabled: Boolean,
        killSwitchEnabled: Boolean,
        windowHours: Long,
    ): CanaryMonitoringReport =
        CanaryMonitoringReport(
            symbol = symbol,
            strategyVersion = strategyVersion,
            experimentName = experimentName,
            executionMode = executionMode,
            tradingEnabled = tradingEnabled,
            killSwitchEnabled = killSwitchEnabled,
            windowHours = windowHours,
            totalCanaryRecords = 0,
            recordsInWindow = 0,
            firstCanaryTimestamp = "",
            latestCanaryTimestamp = "",
            approvedBuys = 0,
            approvedSells = 0,
            rejectedBuys = 0,
            rejectedSells = 0,
            holdSignals = 0,
            pauseSignals = 0,
            tradesInWindow = 0,
            totalEstimatedCosts = 0.0,
            currentBtcExposurePercent = 0.0,
            minBtcExposurePercent = 0.0,
            maxBtcExposurePercent = 0.0,
            exposureDriftPercent = 0.0,
            latestPortfolioValue = 0.0,
            latestPnl = 0.0,
            latestMarketRegime = "",
            latestTradeSignal = "",
            latestStrategyReason = "",
            latestRiskReason = "",
            stopConditionHints = listOf("No C02 canary records found"),
        )

    private companion object {
        const val C02_STRATEGY_VERSION = "C02"
        const val C02_EXPERIMENT_NAME = "trend-campaign-c02"
        const val DEFAULT_WINDOW_HOURS = 24L
        const val DEFAULT_MAX_EXPECTED_DAILY_TRADES = 8
        const val DEFAULT_MAX_EXPECTED_EXPOSURE_PERCENT = 75.0
    }
}
