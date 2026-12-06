package com.banjii.bot.performance.futures

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.DecisionRepository
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.ReconciliationBaselineRepository
import java.time.Instant

class FuturesPerformanceReportService(
    private val decisionRepository: DecisionRepository,
    private val reconciliationBaselineRepository: ReconciliationBaselineRepository? = null,
    private val orderIntentRepository: OrderIntentRepository? = null,
    private val debugLoggingEnabled: Boolean = false,
) {
    fun generate(
        symbol: String,
        fromTimestamp: String? = null,
    ): FuturesPerformanceReport {
        val explicitFrom = parseInstantOrNull(fromTimestamp)
        val baselineFrom = reconciliationBaselineRepository?.load(com.banjii.bot.model.ExecutionMode.FUTURES_LIVE, symbol)?.capturedAt
        val effectiveFrom = explicitFrom ?: baselineFrom
        val records =
            decisionRepository.findAll(symbol)
                .filter { it.executionMode == FUTURES_LIVE_MODE }
                .filter { record ->
                    val recordTs = parseInstantOrNull(record.timestamp)
                    effectiveFrom == null || (recordTs != null && !recordTs.isBefore(effectiveFrom))
                }
                .sortedBy { Instant.parse(it.timestamp) }
        val filteredIntents =
            orderIntentRepository
                ?.findAll(symbol)
                .orEmpty()
                .filter { it.executionMode.name == FUTURES_LIVE_MODE }
                .filter { intent ->
                    val intentTs = parseInstantOrNull(intent.createdAt)
                    effectiveFrom == null || (intentTs != null && !intentTs.isBefore(effectiveFrom))
                }

        if (debugLoggingEnabled) {
            logDataVerification(symbol = symbol, records = records, effectiveFrom = effectiveFrom)
        }

        if (records.isEmpty()) {
            return FuturesPerformanceReport(
                totalRuns = 0,
                approvedSignals = 0,
                rejectedSignals = 0,
                wouldBuySignals = 0,
                wouldSellSignals = 0,
                holdSignals = 0,
                latestPortfolioValue = 0.0,
                latestPnl = 0.0,
                latestPrice = 0.0,
                latestExposurePercent = 0.0,
                maxDrawdownPercent = 0.0,
                totalEstimatedFees = 0.0,
                totalEstimatedSlippage = 0.0,
                totalEstimatedCosts = 0.0,
                lifecycleExitCount = 0,
                lifecyclePreventedFlipCount = 0,
                lifecycleCloseOnlyCount = 0,
                lifecycleExitReasonCounts = emptyMap(),
                intentCount = filteredIntents.size,
                intentStatusCounts = emptyMap(),
                intentFailureReasonCounts = emptyMap(),
                avgIntentLatencySeconds = 0.0,
                regimeStats = emptyList(),
            )
        }

        val latest = records.last()
        return FuturesPerformanceReport(
            totalRuns = records.size,
            approvedSignals = records.count { it.riskApproved },
            rejectedSignals = records.count { !it.riskApproved },
            wouldBuySignals = records.count { it.tradeSignal == TradeSignal.WOULD_BUY.name },
            wouldSellSignals = records.count { it.tradeSignal == TradeSignal.WOULD_SELL.name },
            holdSignals = records.count { it.tradeSignal == TradeSignal.HOLD.name },
            latestPortfolioValue = latest.portfolioValue,
            latestPnl = latest.pnl,
            latestPrice = latest.latestPrice,
            latestExposurePercent = latest.btcExposurePercent,
            maxDrawdownPercent = calculateMaxDrawdownPercent(records),
            totalEstimatedFees = records.sumOf { it.estimatedFeeEur },
            totalEstimatedSlippage = records.sumOf { it.estimatedSlippageCostEur },
            totalEstimatedCosts = records.sumOf { it.totalEstimatedCostEur },
            lifecycleExitCount = records.count { !it.futuresLifecycleExitReason.isNullOrBlank() },
            lifecyclePreventedFlipCount = records.count { it.futuresLifecyclePreventedFlip },
            lifecycleCloseOnlyCount = records.count { it.futuresLifecycleCloseOnlyUsed },
            lifecycleExitReasonCounts =
                records
                    .mapNotNull { it.futuresLifecycleExitReason?.takeIf(String::isNotBlank) }
                    .groupingBy { it }
                    .eachCount(),
            intentCount = filteredIntents.size,
            intentStatusCounts = filteredIntents.groupingBy { it.status.name }.eachCount(),
            intentFailureReasonCounts =
                filteredIntents
                    .filter { it.status.name == "FAILED" }
                    .mapNotNull { it.statusReason.takeIf(String::isNotBlank) }
                    .groupingBy { it }
                    .eachCount(),
            avgIntentLatencySeconds =
                filteredIntents
                    .mapNotNull { intent ->
                        val start = parseInstantOrNull(intent.createdAt)
                        val end = parseInstantOrNull(intent.updatedAt)
                        if (start == null || end == null || end.isBefore(start)) null else (end.epochSecond - start.epochSecond).toDouble()
                    }.average()
                    .takeUnless { it.isNaN() }
                    ?: 0.0,
            regimeStats = buildRegimeStats(records),
        )
    }

    private fun logDataVerification(
        symbol: String,
        records: List<DecisionRecord>,
        effectiveFrom: Instant?,
    ) {
        if (records.isEmpty()) {
            println("Futures report verification: symbol=$symbol, from=${effectiveFrom ?: "NONE"}, no FUTURES_LIVE records found.")
            return
        }
        val earliest = records.first().timestamp
        val latest = records.last().timestamp
        val minPortfolio = records.minOf { it.portfolioValue }
        val maxPortfolio = records.maxOf { it.portfolioValue }
        val zeroOrNegativePortfolioCount = records.count { it.portfolioValue <= 0.0 }
        val decisionSources = records.map { it.decisionSource.ifBlank { "UNKNOWN" } }.toSet().sorted()
        val strategyVersions = records.map { it.strategyVersion.ifBlank { "UNKNOWN" } }.toSet().sorted()

        println(
            "Futures report verification: " +
                "symbol=$symbol, from=${effectiveFrom ?: "NONE"}, count=${records.size}, earliest=$earliest, latest=$latest, " +
                "portfolio[min=$minPortfolio, max=$maxPortfolio, zeroOrNegative=$zeroOrNegativePortfolioCount], " +
                "decisionSources=$decisionSources, strategyVersions=$strategyVersions",
        )

        val firstSamples = records.take(SAMPLE_SIZE)
        val lastSamples = records.takeLast(SAMPLE_SIZE)
        println("Futures report verification firstSamples=${firstSamples.map { compactRecordView(it) }}")
        println("Futures report verification lastSamples=${lastSamples.map { compactRecordView(it) }}")
    }

    private fun compactRecordView(record: DecisionRecord): String =
        "(${record.timestamp},mode=${record.executionMode},signal=${record.tradeSignal},p=${record.portfolioValue},pnl=${record.pnl})"

    private fun parseInstantOrNull(value: String?): Instant? =
        value?.takeIf { it.isNotBlank() }?.let {
            runCatching { Instant.parse(it) }.getOrNull()
        }

    private fun buildRegimeStats(records: List<DecisionRecord>): List<FuturesRegimeStat> =
        records
            .groupBy { it.marketRegime.ifBlank { "UNKNOWN" } }
            .map { (regime, grouped) ->
                FuturesRegimeStat(
                    regime = regime,
                    records = grouped.size,
                    approvedSignals = grouped.count { it.riskApproved },
                    rejectedSignals = grouped.count { !it.riskApproved },
                    wouldBuySignals = grouped.count { it.tradeSignal == TradeSignal.WOULD_BUY.name },
                    wouldSellSignals = grouped.count { it.tradeSignal == TradeSignal.WOULD_SELL.name },
                    holdSignals = grouped.count { it.tradeSignal == TradeSignal.HOLD.name },
                    avgPnl = grouped.map { it.pnl }.average(),
                )
            }.sortedByDescending { it.records }

    private fun calculateMaxDrawdownPercent(records: List<DecisionRecord>): Double {
        var peak = records.first().portfolioValue
        var maxDrawdownPercent = 0.0
        for (record in records) {
            peak = maxOf(peak, record.portfolioValue)
            if (peak > 0.0) {
                val drawdownPercent = ((record.portfolioValue - peak) / peak) * PERCENT_SCALE
                maxDrawdownPercent = minOf(maxDrawdownPercent, drawdownPercent)
            }
        }
        return maxDrawdownPercent
    }

    private companion object {
        const val FUTURES_LIVE_MODE = "FUTURES_LIVE"
        const val PERCENT_SCALE = 100.0
        const val SAMPLE_SIZE = 5
    }
}
