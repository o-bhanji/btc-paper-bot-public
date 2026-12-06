package com.banjii.bot.performance

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.RuntimeDefaults
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.DecisionRepository
import com.banjii.bot.persistence.OrderIntentRepository
import java.time.Instant
import java.time.format.DateTimeParseException

class CloudPerformanceReportService(
    private val decisionRepository: DecisionRepository,
    private val orderIntentRepository: OrderIntentRepository? = null,
) {
    fun generateReport(
        symbol: String,
        activeStrategyVersion: String = UNKNOWN_STRATEGY_VERSION,
        activeExperimentName: String? = null,
        filterStrategyVersion: String? = null,
        filterExperimentName: String? = null,
        filterExecutionMode: String? = null,
        filterFromTimestamp: String? = null,
        executionMode: String = "PAPER",
        tradingEnabled: Boolean = false,
        killSwitchEnabled: Boolean = true,
    ): CloudPerformanceReport {
        val records =
            decisionRepository.findAll(symbol)
                .filterDecisionRecordsByTrack(
                    strategyVersion = filterStrategyVersion,
                    experimentName = filterExperimentName,
                    executionMode = filterExecutionMode,
                    fromTimestamp = filterFromTimestamp,
                )
                .sortedBy { Instant.parse(it.timestamp) }

        logLoadedRecords(records)

        if (records.isEmpty()) {
            return emptyReport(
                activeStrategyVersion = activeStrategyVersion,
                activeExperimentName = activeExperimentName,
                executionMode = executionMode,
                tradingEnabled = tradingEnabled,
                killSwitchEnabled = killSwitchEnabled,
            )
        }

        val firstRecord = records.first()
        val latestRecord = records.maxBy { Instant.parse(it.timestamp) }
        val benchmark = calculateBenchmark(firstRecord, latestRecord)
        val tradeAnalytics = TradeAnalyticsCalculator.calculate(records)
        val effectivePnl =
            calculateEffectivePnl(
                symbol = symbol,
                executionMode = executionMode,
                records = records,
                latestRecord = latestRecord,
            )
        val filteredOrderIntents =
            (orderIntentRepository?.findAll(symbol).orEmpty())
                .filterOrderIntentsByTrack(
                    strategyVersion = filterStrategyVersion,
                    experimentName = filterExperimentName,
                    executionMode = filterExecutionMode,
                    fromTimestamp = filterFromTimestamp,
                )
        val latestIntent =
            filteredOrderIntents
                .filter { it.sourceDecisionTimestamp == latestRecord.timestamp }
                .maxByOrNull { it.updatedAt }
        val executionFailureIntents = filteredOrderIntents.filter { it.status.name == "FAILED" }
        val executionFailureCategoryCounts =
            executionFailureIntents
                .groupingBy { parseFailureCategory(it.statusReason) }
                .eachCount()
        val executionFailureReasonCounts =
            executionFailureIntents
                .mapNotNull { it.statusReason.takeIf(String::isNotBlank) }
                .groupingBy { it }
                .eachCount()
                .toList()
                .sortedByDescending { it.second }
                .take(MAX_FAILURE_REASON_LINES)
                .toMap()
        val orderIntentStatusGrouped = filteredOrderIntents.groupingBy { it.status.name }.eachCount()

        return CloudPerformanceReport(
            activeStrategyVersion = activeStrategyVersion,
            activeExperimentName = activeExperimentName.displayExperimentName(),
            executionMode = executionMode,
            tradingEnabled = tradingEnabled,
            killSwitchEnabled = killSwitchEnabled,
            strategyVersionCounts =
                records
                    .groupingBy { it.strategyVersion.ifBlank { UNKNOWN_STRATEGY_VERSION } }
                    .eachCount(),
            experimentNameCounts =
                records
                    .groupingBy { it.experimentName.displayExperimentName() }
                    .eachCount(),
            orderIntentStatusCounts = orderIntentStatusGrouped,
            executionFailureCategoryCounts = executionFailureCategoryCounts,
            executionFailureReasonCounts = executionFailureReasonCounts,
            latestDecisionSignal = latestRecord.tradeSignal,
            latestDecisionRiskApproved = latestRecord.riskApproved,
            latestDecisionRiskReason = latestRecord.riskReason.takeIf { it.isNotBlank() },
            latestIntentStatus = latestIntent?.status?.name ?: "N/A (no intent for latest decision)",
            latestIntentStatusReason = latestIntent?.statusReason?.takeIf { it.isNotBlank() },
            latestIntentUpdatedAt = latestIntent?.updatedAt,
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
            latestPortfolioValue = latestRecord.portfolioValue,
            latestPnl = effectivePnl,
            maxDrawdown = calculateMaxDrawdownPercent(records),
            latestBtcExposurePercent = latestRecord.btcExposurePercent,
            latestPrice = latestRecord.latestPrice,
            latestDecisionTimestamp = latestRecord.timestamp,
            benchmarkStartPrice = benchmark.startPrice,
            benchmarkCurrentValue = benchmark.currentValue,
            benchmarkPnl = benchmark.pnl,
            botVsBenchmark = latestRecord.portfolioValue - benchmark.currentValue,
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
            tradeAnalyticsReliable = tradeAnalytics.analyticsContinuityReliable,
            tradeAnalyticsWarning = tradeAnalytics.analyticsContinuityReason,
        )
    }

    private fun calculateMaxDrawdownPercent(records: List<DecisionRecord>): Double {
        var peak = records.first().portfolioValue
        var maxDrawdownPercent = 0.0

        for (record in records) {
            peak = maxOf(peak, record.portfolioValue)
            if (peak > 0.0) {
                val drawdownPercent = ((record.portfolioValue - peak) / peak) * 100
                maxDrawdownPercent = minOf(maxDrawdownPercent, drawdownPercent)
            }
        }

        return maxDrawdownPercent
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

    private fun calculateEffectivePnl(
        symbol: String,
        executionMode: String,
        records: List<DecisionRecord>,
        latestRecord: DecisionRecord,
    ): Double {
        symbol.hashCode()
        executionMode.hashCode()
        records.hashCode()
        return latestRecord.pnl
    }

    private data class BenchmarkComparison(
        val startPrice: Double,
        val currentValue: Double,
        val pnl: Double,
    )

    private fun logLoadedRecords(records: List<DecisionRecord>) {
        val earliestTimestamp = records.firstOrNull()?.timestamp ?: RuntimeDefaults.NO_EXPERIMENT
        val latestTimestamp = records.lastOrNull()?.timestamp ?: RuntimeDefaults.NO_EXPERIMENT

        println(
            "Loaded ${records.size} decision records. " +
                "Earliest timestamp: $earliestTimestamp. " +
                "Latest timestamp: $latestTimestamp.",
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

    private fun List<DecisionRecord>.filterDecisionRecordsByTrack(
        strategyVersion: String?,
        experimentName: String?,
        executionMode: String?,
        fromTimestamp: String?,
    ): List<DecisionRecord> =
        this
            .let { records ->
                val fromInstant = parseInstantOrNull(fromTimestamp)
                if (fromInstant == null) {
                    records
                } else {
                    records.filter { record ->
                        runCatching { Instant.parse(record.timestamp) }.getOrNull()?.let { !it.isBefore(fromInstant) } == true
                    }
                }
            }
            .filter { record ->
                val strategyMatches = strategyVersion.isNullOrBlank() || record.strategyVersion == strategyVersion
                val experimentMatches = experimentName.isNullOrBlank() || record.experimentName == experimentName
                val executionModeMatches = executionMode.isNullOrBlank() || record.executionMode == executionMode
                strategyMatches && experimentMatches && executionModeMatches
            }

    private fun List<OrderIntent>.filterOrderIntentsByTrack(
        strategyVersion: String?,
        experimentName: String?,
        executionMode: String?,
        fromTimestamp: String?,
    ): List<OrderIntent> =
        this
            .let { intents ->
                val fromInstant = parseInstantOrNull(fromTimestamp)
                if (fromInstant == null) {
                    intents
                } else {
                    intents.filter { intent ->
                        runCatching { Instant.parse(intent.createdAt) }.getOrNull()?.let { !it.isBefore(fromInstant) } == true
                    }
                }
            }
            .filter { intent ->
                val strategyMatches = strategyVersion.isNullOrBlank() || intent.strategyVersion == strategyVersion
                val experimentMatches = experimentName.isNullOrBlank() || intent.experimentName == experimentName
                val executionModeMatches = executionMode.isNullOrBlank() || intent.executionMode.name == executionMode
                strategyMatches && experimentMatches && executionModeMatches
            }

    private fun parseInstantOrNull(value: String?): Instant? =
        if (value.isNullOrBlank()) {
            null
        } else {
            try {
                Instant.parse(value)
            } catch (_: DateTimeParseException) {
                null
            }
        }

    private fun emptyReport(
        activeStrategyVersion: String,
        activeExperimentName: String?,
        executionMode: String,
        tradingEnabled: Boolean,
        killSwitchEnabled: Boolean,
    ): CloudPerformanceReport =
        CloudPerformanceReport(
            activeStrategyVersion = activeStrategyVersion,
            activeExperimentName = activeExperimentName.displayExperimentName(),
            executionMode = executionMode,
            tradingEnabled = tradingEnabled,
            killSwitchEnabled = killSwitchEnabled,
            strategyVersionCounts = emptyMap(),
            experimentNameCounts = emptyMap(),
            orderIntentStatusCounts = emptyMap(),
            executionFailureCategoryCounts = emptyMap(),
            executionFailureReasonCounts = emptyMap(),
            latestDecisionSignal = null,
            latestDecisionRiskApproved = null,
            latestDecisionRiskReason = null,
            latestIntentStatus = null,
            latestIntentStatusReason = null,
            latestIntentUpdatedAt = null,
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
            latestPortfolioValue = 0.0,
            latestPnl = 0.0,
            maxDrawdown = 0.0,
            latestBtcExposurePercent = 0.0,
            latestPrice = 0.0,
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
            tradeAnalyticsReliable = true,
            tradeAnalyticsWarning = null,
        )

    private fun String?.displayExperimentName(): String = this?.takeIf { it.isNotBlank() } ?: NO_EXPERIMENT_NAME

    private companion object {
        const val UNKNOWN_STRATEGY_VERSION = "UNKNOWN"
        const val NO_EXPERIMENT_NAME = RuntimeDefaults.NO_EXPERIMENT
        const val MAX_FAILURE_REASON_LINES = 5
    }

    private fun parseFailureCategory(statusReason: String): String {
        val candidate = statusReason.substringBefore(":").trim()
        return if (candidate.isBlank()) "UNKNOWN" else candidate
    }
}
