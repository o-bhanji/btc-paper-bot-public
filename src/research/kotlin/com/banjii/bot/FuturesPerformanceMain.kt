package com.banjii.bot

import com.banjii.bot.performance.ReportFormat
import com.banjii.bot.performance.futures.FuturesPerformanceReport
import com.banjii.bot.performance.futures.FuturesPerformanceReportService
import com.banjii.bot.persistence.DecisionRepository
import com.banjii.bot.persistence.DynamoDbDecisionRepository
import com.banjii.bot.persistence.DynamoDbOrderIntentRepository
import com.banjii.bot.persistence.DynamoDbReconciliationBaselineRepository
import com.banjii.bot.persistence.LocalDecisionRepository
import com.banjii.bot.persistence.LocalOrderIntentRepository
import com.banjii.bot.persistence.LocalReconciliationBaselineRepository
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.ReconciliationBaselineRepository

fun main() {
    val symbol = requiredEnv("SYMBOL")
    val persistenceMode = optionalEnv("PERSISTENCE_MODE", "DYNAMODB").uppercase()
    val fromTimestamp = System.getProperty("fromTimestamp") ?: System.getenv("REPORT_FROM_TIMESTAMP")
    val debugEnabled = optionalBoolean("FUTURES_REPORT_DEBUG", defaultValue = false)
    val decisionRepository = decisionRepository(persistenceMode = persistenceMode, symbol = symbol)
    val baselineRepository = baselineRepository(persistenceMode)
    val intentRepository = intentRepository(persistenceMode)
    val report =
        FuturesPerformanceReportService(
            decisionRepository = decisionRepository,
            reconciliationBaselineRepository = baselineRepository,
            orderIntentRepository = intentRepository,
            debugLoggingEnabled = debugEnabled,
        ).generate(
            symbol = symbol,
            fromTimestamp = fromTimestamp,
        )

    val printer = ConsolePrinter()
    with(printer) {
        printReport(report, symbol = symbol, fromTimestamp = fromTimestamp)
    }
}

private class ConsolePrinter {
    fun line(value: String = "") = println(value)
}

context(ConsolePrinter)
private fun printReport(
    report: FuturesPerformanceReport,
    symbol: String,
    fromTimestamp: String?,
) {
    line("Futures Performance Report")
    line("Symbol: $symbol")
    line("Execution Mode Filter: FUTURES_LIVE")
    line("From Timestamp: ${fromTimestamp ?: "baseline-or-all"}")
    line()
    line("Headline:")
    line("Total Runs: ${report.totalRuns}")
    line("Approved Signals: ${report.approvedSignals}")
    line("Rejected Signals: ${report.rejectedSignals}")
    line("WOULD_BUY: ${report.wouldBuySignals}")
    line("WOULD_SELL: ${report.wouldSellSignals}")
    line("HOLD: ${report.holdSignals}")
    line()
    line("Portfolio:")
    line("Latest Portfolio Value: ${ReportFormat.euro(report.latestPortfolioValue)}")
    line("Latest PnL: ${ReportFormat.euro(report.latestPnl)}")
    line("Latest Price: ${ReportFormat.euro(report.latestPrice)}")
    line("Latest Exposure: ${ReportFormat.percent(report.latestExposurePercent)}")
    line("Max Drawdown: ${ReportFormat.percent(report.maxDrawdownPercent)}")
    line()
    line("Costs:")
    line("Estimated Fees: ${ReportFormat.euro(report.totalEstimatedFees)}")
    line("Estimated Slippage: ${ReportFormat.euro(report.totalEstimatedSlippage)}")
    line("Estimated Total Costs: ${ReportFormat.euro(report.totalEstimatedCosts)}")
    line()
    line("Lifecycle:")
    line("Lifecycle Exits: ${report.lifecycleExitCount}")
    line("Prevented Flips: ${report.lifecyclePreventedFlipCount}")
    line("Close-Only Used: ${report.lifecycleCloseOnlyCount}")
    if (report.lifecycleExitReasonCounts.isEmpty()) {
        line("Exit Reasons: none")
    } else {
        line("Exit Reasons:")
        report.lifecycleExitReasonCounts.forEach { (reason, count) ->
            line("$reason: $count")
        }
    }
    line()
    line("Intents:")
    line("Total Intents: ${report.intentCount}")
    line("Avg Intent Latency (s): ${"%.2f".format(report.avgIntentLatencySeconds)}")
    if (report.intentStatusCounts.isEmpty()) {
        line("Intent Status Counts: none")
    } else {
        line("Intent Status Counts:")
        report.intentStatusCounts.forEach { (status, count) -> line("$status: $count") }
    }
    if (report.intentFailureReasonCounts.isEmpty()) {
        line("Intent Failure Reasons: none")
    } else {
        line("Intent Failure Reasons:")
        report.intentFailureReasonCounts.forEach { (reason, count) -> line("$reason: $count") }
    }
    line()
    line("Regime Stats:")
    if (report.regimeStats.isEmpty()) {
        line("none")
    } else {
        report.regimeStats.forEach { stat ->
            line(
                "${stat.regime}: " +
                    "records=${stat.records}, approved=${stat.approvedSignals}, rejected=${stat.rejectedSignals}, " +
                    "buys=${stat.wouldBuySignals}, sells=${stat.wouldSellSignals}, holds=${stat.holdSignals}, " +
                    "avgPnl=${ReportFormat.euro(stat.avgPnl)}",
            )
        }
    }
}

private fun decisionRepository(
    persistenceMode: String,
    symbol: String,
): DecisionRepository =
    when (persistenceMode) {
        "DYNAMODB" -> DynamoDbDecisionRepository(defaultSymbol = symbol)
        "LOCAL" -> LocalDecisionRepository()
        else -> error("Unsupported PERSISTENCE_MODE='$persistenceMode'. Expected DYNAMODB or LOCAL.")
    }

private fun baselineRepository(persistenceMode: String): ReconciliationBaselineRepository? =
    when (persistenceMode) {
        "DYNAMODB" -> DynamoDbReconciliationBaselineRepository()
        "LOCAL" -> LocalReconciliationBaselineRepository()
        else -> null
    }

private fun intentRepository(persistenceMode: String): OrderIntentRepository? =
    when (persistenceMode) {
        "DYNAMODB" -> DynamoDbOrderIntentRepository()
        "LOCAL" -> LocalOrderIntentRepository()
        else -> null
    }

private fun requiredEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: error("Missing required environment variable: $name")

private fun optionalEnv(
    name: String,
    defaultValue: String,
): String = System.getenv(name)?.takeIf { it.isNotBlank() } ?: defaultValue

private fun optionalBoolean(
    name: String,
    defaultValue: Boolean,
): Boolean = System.getenv(name)?.trim()?.equals("true", ignoreCase = true) ?: defaultValue
