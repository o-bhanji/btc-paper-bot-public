package com.banjii.bot

import com.banjii.bot.config.ConfigLoader
import com.banjii.bot.model.RuntimeDefaults
import com.banjii.bot.performance.CloudPerformanceReport
import com.banjii.bot.performance.CloudPerformanceReportService
import com.banjii.bot.performance.ReportFormat
import com.banjii.bot.persistence.RepositoryFactory

fun main() {
    val config = ConfigLoader().load()
    val filterStrategyVersion =
        System.getProperty("strategyVersion")
            ?: System.getenv("REPORT_STRATEGY_VERSION")
    val filterExperimentName =
        System.getProperty("experimentName")
            ?: System.getenv("REPORT_EXPERIMENT_NAME")
    val filterExecutionMode =
        System.getProperty("executionMode")
            ?: System.getenv("REPORT_EXECUTION_MODE")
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

    printReport(report, filterStrategyVersion, filterExperimentName, filterExecutionMode, filterFromTimestamp)
}

private fun printReport(
    report: CloudPerformanceReport,
    filterStrategyVersion: String?,
    filterExperimentName: String?,
    filterExecutionMode: String?,
    filterFromTimestamp: String?,
) {
    println("Cloud Performance Report")
    if (report.isC02PaperCanaryActive()) {
        println("C02 PAPER CANARY ACTIVE")
    }
    println()
    println("Run Context:")
    println("Active Strategy Version: ${report.activeStrategyVersion}")
    println("Active Experiment: ${report.activeExperimentName}")
    println("Execution Mode: ${report.executionMode}")
    println("Trading Enabled: ${report.tradingEnabled}")
    println("Kill Switch Enabled: ${report.killSwitchEnabled}")
    if (
        !filterStrategyVersion.isNullOrBlank() ||
        !filterExperimentName.isNullOrBlank() ||
        !filterExecutionMode.isNullOrBlank() ||
        !filterFromTimestamp.isNullOrBlank()
    ) {
        println(
            "Report Filter: " +
                "strategyVersion=${filterStrategyVersion ?: "*"}, " +
                "experimentName=${filterExperimentName ?: "*"}, " +
                "executionMode=${filterExecutionMode ?: "*"}, " +
                "fromTimestamp=${filterFromTimestamp ?: "*"}",
        )
    } else {
        println("Report Filter: none (all records for symbol)")
    }
    println("V1.2 baseline is documented in docs/backtest-results.md")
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
    println("Risk Approval Breakdown:")
    println("Approved Buys: ${report.approvedBuySignals}")
    println("Rejected Buys: ${report.rejectedBuySignals}")
    println("Approved Sells: ${report.approvedSellSignals}")
    println("Rejected Sells: ${report.rejectedSellSignals}")
    println("Approved Holds: ${report.approvedHoldSignals}")
    println("Rejected Holds: ${report.rejectedHoldSignals}")
    println("Approved Pauses: ${report.approvedPauseSignals}")
    println("Rejected Pauses: ${report.rejectedPauseSignals}")
    println()
    println("Portfolio Snapshot:")
    println("Latest Portfolio Value: ${ReportFormat.euro(report.latestPortfolioValue)}")
    println("Latest PnL: ${ReportFormat.euro(report.latestPnl)}")
    println("Latest Price: ${ReportFormat.euro(report.latestPrice)}")
    println("Latest BTC Exposure: ${ReportFormat.percent(report.latestBtcExposurePercent)}")
    println("Max Drawdown: ${ReportFormat.percent(report.maxDrawdown)}")
    println("Latest Decision Timestamp: ${report.latestDecisionTimestamp}")
    println()
    println("Benchmark Metrics:")
    println("Buy & Hold Value: ${ReportFormat.euro(report.benchmarkCurrentValue)}")
    println("Buy & Hold PnL: ${ReportFormat.euro(report.benchmarkPnl)}")
    println("Bot vs Buy & Hold: ${ReportFormat.euro(report.botVsBenchmark)}")
    println()
    println("Cost Metrics:")
    println("Estimated Fees: ${ReportFormat.euro(report.totalEstimatedFees)}")
    println("Estimated Slippage Costs: ${ReportFormat.euro(report.totalEstimatedSlippageCosts)}")
    println("Total Estimated Trading Costs: ${ReportFormat.euro(report.totalEstimatedTradingCosts)}")
    println()
    println("Trade Metrics:")
    println("Realized PnL: ${ReportFormat.euro(report.realizedPnl)}")
    println("Unrealized PnL: ${ReportFormat.euro(report.unrealizedPnl)}")
    println("Average BTC Entry Price: ${ReportFormat.euro(report.averageEntryPrice)}")
    println("Total Approved Trades: ${report.totalApprovedTrades}")
    println("Total Approved Buys: ${report.totalApprovedBuys}")
    println("Total Approved Sells: ${report.totalApprovedSells}")
    println("Average Buy Price: ${ReportFormat.euro(report.averageBuyPrice)}")
    println("Average Sell Price: ${ReportFormat.euro(report.averageSellPrice)}")
    println("Average Hold Duration Minutes: ${ReportFormat.minutes(report.averageHoldDurationMinutes)}")
    if (!report.tradeAnalyticsReliable) {
        println("Trade Analytics Warning: ${report.tradeAnalyticsWarning}")
    }
    println()
    printAttributionSummary(
        strategyVersionCounts = report.strategyVersionCounts,
        experimentNameCounts = report.experimentNameCounts,
        orderIntentStatusCounts = report.orderIntentStatusCounts,
    )
    println()
    printRejectionSummary(report.rejectionReasonSummary)
}

private fun CloudPerformanceReport.isC02PaperCanaryActive(): Boolean =
    activeStrategyVersion == RuntimeDefaults.STRATEGY_C02 ||
        activeExperimentName == C02_EXPERIMENT_NAME

private fun printAttributionSummary(
    strategyVersionCounts: Map<String, Int>,
    experimentNameCounts: Map<String, Int>,
    orderIntentStatusCounts: Map<String, Int>,
) {
    println("Strategy Attribution:")
    if (strategyVersionCounts.isEmpty()) {
        println("Strategy Versions: None")
    } else {
        println("Strategy Versions:")
        strategyVersionCounts.forEach { (strategyVersion, count) ->
            println("$strategyVersion: $count")
        }
    }

    if (experimentNameCounts.isEmpty()) {
        println("Experiments: None")
    } else {
        println("Experiments:")
        experimentNameCounts.forEach { (experimentName, count) ->
            println("$experimentName: $count")
        }
    }

    if (orderIntentStatusCounts.isEmpty()) {
        println("Order Intents: None")
    } else {
        println("Order Intents:")
        orderIntentStatusCounts.forEach { (status, count) ->
            println("$status: $count")
        }
    }
}

private const val C02_EXPERIMENT_NAME = "trend-campaign-c02"

private fun printRejectionSummary(rejectionReasonSummary: Map<String, Int>) {
    println("Rejection Reason Summary:")
    if (rejectionReasonSummary.isEmpty()) {
        println("None")
        return
    }

    rejectionReasonSummary.forEach { (reason, count) ->
        println("$reason: $count")
    }
}
