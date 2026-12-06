package com.banjii.bot

import com.banjii.bot.performance.PerformanceReport
import com.banjii.bot.performance.PerformanceTracker
import com.banjii.bot.performance.ReportFormat

fun main() {
    val report = PerformanceTracker().generateReport()
    printReport(report)
}

private fun printReport(report: PerformanceReport) {
    println("Dry Run Performance Report")
    println("Total Runs: ${report.totalRuns}")
    println("Approved Signals: ${report.approvedSignals}")
    println("Rejected Signals: ${report.rejectedSignals}")
    println("Buy Signals: ${report.buySignals}")
    println("Sell Signals: ${report.sellSignals}")
    println("Hold Signals: ${report.holdSignals}")
    println("Pause Signals: ${report.pauseSignals}")
    println("Signal Approval Breakdown:")
    println("Approved Buys: ${report.approvedBuySignals}")
    println("Rejected Buys: ${report.rejectedBuySignals}")
    println("Approved Sells: ${report.approvedSellSignals}")
    println("Rejected Sells: ${report.rejectedSellSignals}")
    println("Approved Holds: ${report.approvedHoldSignals}")
    println("Rejected Holds: ${report.rejectedHoldSignals}")
    println("Approved Pauses: ${report.approvedPauseSignals}")
    println("Rejected Pauses: ${report.rejectedPauseSignals}")
    println("Starting Portfolio Value: ${ReportFormat.euro(report.startingPortfolioValue)}")
    println("Final Portfolio Value: ${ReportFormat.euro(report.finalPortfolioValue)}")
    println("Total PnL: ${ReportFormat.euro(report.totalPnl)}")
    println("Max Drawdown: ${ReportFormat.euro(report.maxDrawdown)}")
    println("Latest Price: ${ReportFormat.euro(report.latestPrice)}")
    println("BTC Exposure: ${ReportFormat.percent(report.btcExposurePercent)}")
    println("Latest Decision Timestamp: ${report.latestDecisionTimestamp}")
    println("Benchmark Comparison:")
    println("Buy & Hold Value: ${ReportFormat.euro(report.benchmarkCurrentValue)}")
    println("Buy & Hold PnL: ${ReportFormat.euro(report.benchmarkPnl)}")
    println("Bot vs Buy & Hold: ${ReportFormat.euro(report.botVsBenchmark)}")
    println("Estimated Trading Costs:")
    println("Estimated Fees: ${ReportFormat.euro(report.totalEstimatedFees)}")
    println("Estimated Slippage Costs: ${ReportFormat.euro(report.totalEstimatedSlippageCosts)}")
    println("Total Estimated Trading Costs: ${ReportFormat.euro(report.totalEstimatedTradingCosts)}")
    println("Trade Analytics:")
    println("Realized PnL: ${ReportFormat.euro(report.realizedPnl)}")
    println("Unrealized PnL: ${ReportFormat.euro(report.unrealizedPnl)}")
    println("Average BTC Entry Price: ${ReportFormat.euro(report.averageEntryPrice)}")
    println("Total Approved Trades: ${report.totalApprovedTrades}")
    println("Total Approved Buys: ${report.totalApprovedBuys}")
    println("Total Approved Sells: ${report.totalApprovedSells}")
    println("Average Buy Price: ${ReportFormat.euro(report.averageBuyPrice)}")
    println("Average Sell Price: ${ReportFormat.euro(report.averageSellPrice)}")
    println("Average Hold Duration Minutes: ${ReportFormat.minutes(report.averageHoldDurationMinutes)}")
    printRejectionSummary(report.rejectionReasonSummary)
}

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
