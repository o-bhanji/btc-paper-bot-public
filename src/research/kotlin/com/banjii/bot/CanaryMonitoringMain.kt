package com.banjii.bot

import com.banjii.bot.config.ConfigLoader
import com.banjii.bot.performance.CanaryMonitoringReport
import com.banjii.bot.performance.CanaryMonitoringReportService
import com.banjii.bot.performance.ReportFormat
import com.banjii.bot.persistence.DynamoDbDecisionRepository

fun main() {
    val config = ConfigLoader().load()
    val reportConfig = config.reportingConfig()
    val windowHours = System.getProperty("windowHours")?.toLongOrNull() ?: reportConfig.canaryMonitoringWindowHours
    val report =
        CanaryMonitoringReportService(
            decisionRepository =
                DynamoDbDecisionRepository(
                    defaultSymbol = config.symbol,
                ),
        ).generateReport(
            symbol = config.symbol,
            executionMode = config.executionMode,
            tradingEnabled = config.tradingEnabled,
            killSwitchEnabled = config.killSwitchEnabled,
            windowHours = windowHours,
            maxExpectedTrades = reportConfig.canaryMaxExpectedDailyTrades,
            maxExpectedExposurePercent = reportConfig.canaryMaxExpectedExposurePercent,
        )

    printReport(report)
}

private fun printReport(report: CanaryMonitoringReport) {
    println("C02 Canary Monitoring Report")
    println()
    println("Run Context:")
    println("Symbol: ${report.symbol}")
    println("Strategy Version: ${report.strategyVersion}")
    println("Experiment: ${report.experimentName}")
    println("Execution Mode: ${report.executionMode}")
    println("Trading Enabled: ${report.tradingEnabled}")
    println("Kill Switch Enabled: ${report.killSwitchEnabled}")
    println("Monitoring Window: ${report.windowHours}h")
    println()
    println("Record Scope:")
    println("Total C02 Records: ${report.totalCanaryRecords}")
    println("Records In Window: ${report.recordsInWindow}")
    println("First C02 Timestamp: ${report.firstCanaryTimestamp}")
    println("Latest C02 Timestamp: ${report.latestCanaryTimestamp}")
    println()
    println("Decision Metrics:")
    println("Approved Buys: ${report.approvedBuys}")
    println("Approved Sells: ${report.approvedSells}")
    println("Rejected Buys: ${report.rejectedBuys}")
    println("Rejected Sells: ${report.rejectedSells}")
    println("Hold Signals: ${report.holdSignals}")
    println("Pause Signals: ${report.pauseSignals}")
    println("Approved Trades In Window: ${report.tradesInWindow}")
    println()
    println("Exposure And Cost Metrics:")
    println("Current BTC Exposure: ${ReportFormat.percent(report.currentBtcExposurePercent)}")
    println("Min BTC Exposure: ${ReportFormat.percent(report.minBtcExposurePercent)}")
    println("Max BTC Exposure: ${ReportFormat.percent(report.maxBtcExposurePercent)}")
    println("BTC Exposure Drift: ${ReportFormat.percent(report.exposureDriftPercent)}")
    println("Estimated Costs: ${ReportFormat.euro(report.totalEstimatedCosts)}")
    println()
    println("Portfolio Snapshot:")
    println("Portfolio Value: ${ReportFormat.euro(report.latestPortfolioValue)}")
    println("PnL: ${ReportFormat.euro(report.latestPnl)}")
    println()
    println("Latest Decision Snapshot:")
    println("Market Regime: ${report.latestMarketRegime}")
    println("Trade Signal: ${report.latestTradeSignal}")
    println("Strategy Reason: ${report.latestStrategyReason}")
    println("Risk Reason: ${report.latestRiskReason}")
    println()
    println("Stop-Condition Hints:")
    if (report.stopConditionHints.isEmpty()) {
        println("None")
    } else {
        report.stopConditionHints.forEach { hint ->
            println("- $hint")
        }
    }
}
