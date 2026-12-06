package com.banjii.bot.performance.mode

import com.banjii.bot.config.ConfigLoader
import com.banjii.bot.performance.CloudPerformanceReport
import com.banjii.bot.performance.CloudPerformanceReportService
import com.banjii.bot.performance.ReportFormat
import com.banjii.bot.persistence.RepositoryFactory

internal object ModeCloudPerformanceRunner {
    fun run(mode: String) {
        val config = ConfigLoader().load()
        val reportMode = mode.uppercase()
        val filterStrategyVersion =
            System.getProperty("strategyVersion")
                ?: System.getenv("REPORT_STRATEGY_VERSION")
                ?: config.strategyVersion
        val filterExperimentName =
            System.getProperty("experimentName")
                ?: System.getenv("REPORT_EXPERIMENT_NAME")
                ?: config.experimentName
        val filterExecutionMode =
            System.getProperty("executionMode")
                ?: System.getenv("REPORT_EXECUTION_MODE")
                ?: reportMode
        val filterFromTimestamp =
            System.getProperty("fromTimestamp")
                ?: System.getenv("REPORT_FROM_TIMESTAMP")

        val repositories = RepositoryFactory().create(config)
        val report =
            CloudPerformanceReportService(
                decisionRepository = repositories.decisionRepository,
                orderIntentRepository = repositories.orderIntentRepository,
            ).generateReport(
                symbol = config.symbol,
                activeStrategyVersion = config.strategyVersion,
                activeExperimentName = config.experimentName,
                filterStrategyVersion = filterStrategyVersion,
                filterExperimentName = filterExperimentName,
                filterExecutionMode = filterExecutionMode,
                filterFromTimestamp = filterFromTimestamp,
                executionMode = config.executionMode,
                tradingEnabled = config.tradingEnabled,
                killSwitchEnabled = config.killSwitchEnabled,
            )

        printReport(
            report = report,
            mode = reportMode,
            filterStrategyVersion = filterStrategyVersion,
            filterExperimentName = filterExperimentName,
            filterExecutionMode = filterExecutionMode,
            filterFromTimestamp = filterFromTimestamp,
        )
    }

    private fun printReport(
        report: CloudPerformanceReport,
        mode: String,
        filterStrategyVersion: String?,
        filterExperimentName: String?,
        filterExecutionMode: String?,
        filterFromTimestamp: String?,
    ) {
        println("$mode Performance Report")
        println()
        println("Run Context:")
        println("Active Strategy Version: ${report.activeStrategyVersion}")
        println("Active Experiment: ${report.activeExperimentName}")
        println("Execution Mode: ${report.executionMode}")
        println("Trading Enabled: ${report.tradingEnabled}")
        println("Kill Switch Enabled: ${report.killSwitchEnabled}")
        println(
            "Report Filter: " +
                "strategyVersion=${filterStrategyVersion ?: "*"}, " +
                "experimentName=${filterExperimentName ?: "*"}, " +
                "executionMode=${filterExecutionMode ?: "*"}, " +
                "fromTimestamp=${filterFromTimestamp ?: "*"}",
        )
        println()
        println("Decision Metrics:")
        println("Total Runs: ${report.totalRuns}")
        println("Approved Signals: ${report.approvedSignals}")
        println("Rejected Signals: ${report.rejectedSignals}")
        println("Buy Signals: ${report.buySignals}")
        println("Sell Signals: ${report.sellSignals}")
        println("Hold Signals: ${report.holdSignals}")
        println("Pause Signals: ${report.pauseSignals}")
        println()
        val executionFocusedMode = mode == "LIVE"
        val hasExecutionData = report.orderIntentStatusCounts.isNotEmpty()
        if (executionFocusedMode) {
            println("Latest Execution:")
            println("Latest Decision Signal: ${report.latestDecisionSignal ?: "N/A"}")
            println("Latest Decision Risk Approved: ${report.latestDecisionRiskApproved ?: "N/A"}")
            println("Latest Decision Risk Reason: ${report.latestDecisionRiskReason ?: "N/A"}")
            println()
            println("Latest Execution Results:")
            println("Latest Intent Status: ${report.latestIntentStatus ?: "N/A"}")
            println("Latest Intent Status Reason: ${report.latestIntentStatusReason ?: "N/A"}")
            println("Latest Intent Updated At: ${report.latestIntentUpdatedAt ?: "N/A"}")
            println()
            println("Execution Results:")
            if (!hasExecutionData) {
                println("No executed orders in this slice yet.")
            } else {
                report.orderIntentStatusCounts.forEach { (status, count) ->
                    println("$status: $count")
                }
            }
            println()
            println("Live Portfolio Snapshot (Exchange-Sourced):")
            println("Latest Portfolio Value: ${ReportFormat.euro(report.latestPortfolioValue)}")
            println("Latest PnL: ${ReportFormat.euro(report.latestPnl)}")
            println("Latest Price: ${ReportFormat.euro(report.latestPrice)}")
            println("Latest BTC Exposure: ${ReportFormat.percent(report.latestBtcExposurePercent)}")
            println("Max Drawdown: ${ReportFormat.percent(report.maxDrawdown)}")
            println("Latest Decision Timestamp: ${report.latestDecisionTimestamp}")
        } else {
            println()
            println("Decision Simulation Snapshot:")
            println("Latest Portfolio Value: ${ReportFormat.euro(report.latestPortfolioValue)}")
            println("Latest PnL: ${ReportFormat.euro(report.latestPnl)}")
            println("Latest Price: ${ReportFormat.euro(report.latestPrice)}")
            println("Latest BTC Exposure: ${ReportFormat.percent(report.latestBtcExposurePercent)}")
            println("Max Drawdown: ${ReportFormat.percent(report.maxDrawdown)}")
            println("Latest Decision Timestamp: ${report.latestDecisionTimestamp}")
        }
    }
}
