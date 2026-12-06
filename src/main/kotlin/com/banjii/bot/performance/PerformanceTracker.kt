package com.banjii.bot.performance

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.DecisionRepository
import com.banjii.bot.persistence.LocalDecisionRepository
import java.time.Instant

class PerformanceTracker(
    private val decisionRepository: DecisionRepository = LocalDecisionRepository(),
) {
    fun generateReport(): PerformanceReport {
        val records =
            decisionRepository.findAll()
                .sortedBy { Instant.parse(it.timestamp) }

        if (records.isEmpty()) {
            return emptyReport()
        }

        val firstRecord = records.first()
        val latestRecord = records.last()
        val startingPortfolioValue = firstRecord.portfolioValue
        val finalPortfolioValue = latestRecord.portfolioValue
        val benchmark = calculateBenchmark(firstRecord, latestRecord)
        val tradeAnalytics = TradeAnalyticsCalculator.calculate(records)

        return PerformanceReport(
            totalRuns = records.size,
            approvedSignals = records.count { it.riskApproved },
            rejectedSignals = records.count { !it.riskApproved },
            buySignals = records.count { it.tradeSignal == TradeSignal.WOULD_BUY.name },
            sellSignals = records.count { it.tradeSignal == TradeSignal.WOULD_SELL.name },
            holdSignals = records.count { it.tradeSignal == TradeSignal.HOLD.name },
            pauseSignals = records.count { it.tradeSignal == TradeSignal.PAUSE_GRID.name },
            approvedBuySignals = records.countSignalApproval(TradeSignal.WOULD_BUY, approved = true),
            rejectedBuySignals = records.countSignalApproval(TradeSignal.WOULD_BUY, approved = false),
            approvedSellSignals = records.countSignalApproval(TradeSignal.WOULD_SELL, approved = true),
            rejectedSellSignals = records.countSignalApproval(TradeSignal.WOULD_SELL, approved = false),
            approvedHoldSignals = records.countSignalApproval(TradeSignal.HOLD, approved = true),
            rejectedHoldSignals = records.countSignalApproval(TradeSignal.HOLD, approved = false),
            approvedPauseSignals = records.countSignalApproval(TradeSignal.PAUSE_GRID, approved = true),
            rejectedPauseSignals = records.countSignalApproval(TradeSignal.PAUSE_GRID, approved = false),
            startingPortfolioValue = startingPortfolioValue,
            finalPortfolioValue = finalPortfolioValue,
            totalPnl = finalPortfolioValue - startingPortfolioValue,
            maxDrawdown = calculateMaxDrawdown(records),
            latestPrice = latestRecord.latestPrice,
            btcExposurePercent = latestRecord.btcExposurePercent,
            latestDecisionTimestamp = latestRecord.timestamp,
            benchmarkStartPrice = benchmark.startPrice,
            benchmarkCurrentValue = benchmark.currentValue,
            benchmarkPnl = benchmark.pnl,
            botVsBenchmark = finalPortfolioValue - benchmark.currentValue,
            totalEstimatedFees = records.sumOf { it.estimatedFeeEur },
            totalEstimatedSlippageCosts = records.sumOf { it.estimatedSlippageCostEur },
            totalEstimatedTradingCosts = records.sumOf { it.totalEstimatedCostEur },
            realizedPnl = tradeAnalytics.realizedPnl,
            unrealizedPnl = tradeAnalytics.unrealizedPnl,
            averageEntryPrice = tradeAnalytics.averageEntryPrice,
            totalApprovedTrades = tradeAnalytics.totalApprovedTrades,
            totalApprovedBuys = tradeAnalytics.totalApprovedBuys,
            totalApprovedSells = tradeAnalytics.totalApprovedSells,
            averageBuyPrice = tradeAnalytics.averageBuyPrice,
            averageSellPrice = tradeAnalytics.averageSellPrice,
            averageHoldDurationMinutes = tradeAnalytics.averageHoldDurationMinutes,
            rejectionReasonSummary = tradeAnalytics.rejectionReasonSummary,
        )
    }

    private fun calculateMaxDrawdown(records: List<DecisionRecord>): Double {
        var peak = records.first().portfolioValue
        var maxDrawdown = 0.0

        for (record in records) {
            peak = maxOf(peak, record.portfolioValue)
            val drawdown = record.portfolioValue - peak
            maxDrawdown = minOf(maxDrawdown, drawdown)
        }

        return maxDrawdown
    }

    private fun calculateBenchmark(
        firstRecord: DecisionRecord,
        latestRecord: DecisionRecord,
    ): BenchmarkComparison {
        val benchmarkStartPrice = firstRecord.latestPrice
        val benchmarkInitialValue = firstRecord.portfolioValue
        val benchmarkBtcAmount = benchmarkInitialValue / benchmarkStartPrice
        val benchmarkCurrentValue = benchmarkBtcAmount * latestRecord.latestPrice

        return BenchmarkComparison(
            startPrice = benchmarkStartPrice,
            currentValue = benchmarkCurrentValue,
            pnl = benchmarkCurrentValue - benchmarkInitialValue,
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

    private fun emptyReport(): PerformanceReport =
        PerformanceReport(
            totalRuns = 0,
            approvedSignals = 0,
            rejectedSignals = 0,
            buySignals = 0,
            sellSignals = 0,
            holdSignals = 0,
            pauseSignals = 0,
            approvedBuySignals = 0,
            rejectedBuySignals = 0,
            approvedSellSignals = 0,
            rejectedSellSignals = 0,
            approvedHoldSignals = 0,
            rejectedHoldSignals = 0,
            approvedPauseSignals = 0,
            rejectedPauseSignals = 0,
            startingPortfolioValue = 0.0,
            finalPortfolioValue = 0.0,
            totalPnl = 0.0,
            maxDrawdown = 0.0,
            latestPrice = 0.0,
            btcExposurePercent = 0.0,
            latestDecisionTimestamp = "",
            benchmarkStartPrice = 0.0,
            benchmarkCurrentValue = 0.0,
            benchmarkPnl = 0.0,
            botVsBenchmark = 0.0,
            totalEstimatedFees = 0.0,
            totalEstimatedSlippageCosts = 0.0,
            totalEstimatedTradingCosts = 0.0,
            realizedPnl = 0.0,
            unrealizedPnl = 0.0,
            averageEntryPrice = 0.0,
            totalApprovedTrades = 0,
            totalApprovedBuys = 0,
            totalApprovedSells = 0,
            averageBuyPrice = 0.0,
            averageSellPrice = 0.0,
            averageHoldDurationMinutes = 0.0,
            rejectionReasonSummary = emptyMap(),
        )

    private data class BenchmarkComparison(
        val startPrice: Double,
        val currentValue: Double,
        val pnl: Double,
    )
}
