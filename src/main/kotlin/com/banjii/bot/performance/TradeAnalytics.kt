package com.banjii.bot.performance

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.TradeSignal
import java.time.Duration
import java.time.Instant

data class TradeAnalytics(
    val realizedPnl: Double,
    val unrealizedPnl: Double,
    val averageEntryPrice: Double,
    val totalApprovedTrades: Int,
    val totalApprovedBuys: Int,
    val totalApprovedSells: Int,
    val averageBuyPrice: Double,
    val averageSellPrice: Double,
    val averageHoldDurationMinutes: Double,
    val rejectionReasonSummary: Map<String, Int>,
    val analyticsContinuityReliable: Boolean,
    val analyticsContinuityReason: String?,
)

object TradeAnalyticsCalculator {
    fun calculate(
        records: List<DecisionRecord>,
        initialEurBalance: Double = records.firstOrNull()?.let { it.portfolioValue - it.pnl } ?: 0.0,
    ): TradeAnalytics {
        if (records.isEmpty()) {
            return emptyAnalytics()
        }

        val sortedRecords = records.sortedBy { Instant.parse(it.timestamp) }
        var previousEurBalance = initialEurBalance
        var previousBtcBalance = 0.0
        var positionCostBasis = 0.0
        var realizedPnl = 0.0
        var buyNotional = 0.0
        var buyBtcQuantity = 0.0
        var sellNotional = 0.0
        var sellBtcQuantity = 0.0
        val openBuyTimestamps = ArrayDeque<Instant>()
        val holdDurations = mutableListOf<Double>()

        for (record in sortedRecords) {
            val btcDelta = record.btcBalance - previousBtcBalance
            val eurDelta = record.eurBalance - previousEurBalance
            val signal = record.tradeSignal

            if (record.riskApproved && signal == TradeSignal.WOULD_BUY.name && btcDelta > 0.0) {
                val tradeCost = maxOf(0.0, previousEurBalance - record.eurBalance)
                positionCostBasis += tradeCost
                buyNotional += tradeCost
                buyBtcQuantity += btcDelta
                openBuyTimestamps.addLast(Instant.parse(record.timestamp))
            }

            if (record.riskApproved && signal == TradeSignal.WOULD_SELL.name && btcDelta < 0.0) {
                val btcSold = -btcDelta
                val netProceeds = maxOf(0.0, eurDelta)
                val costBasisSold =
                    if (previousBtcBalance > 0.0) {
                        positionCostBasis * (btcSold / previousBtcBalance)
                    } else {
                        0.0
                    }

                realizedPnl += netProceeds - costBasisSold
                positionCostBasis -= costBasisSold
                sellNotional += netProceeds
                sellBtcQuantity += btcSold
                openBuyTimestamps.removeFirstOrNull()?.let { buyTimestamp ->
                    val sellTimestamp = Instant.parse(record.timestamp)
                    holdDurations += Duration.between(buyTimestamp, sellTimestamp).toMinutes().toDouble()
                }
            }

            previousEurBalance = record.eurBalance
            previousBtcBalance = record.btcBalance
        }

        val latestRecord = sortedRecords.last()
        val continuityAssessment = assessContinuity(sortedRecords)
        val unrealizedPnl =
            if (latestRecord.btcBalance > 0.0) {
                (latestRecord.btcBalance * latestRecord.latestPrice) - positionCostBasis
            } else {
                0.0
            }

        return TradeAnalytics(
            realizedPnl = realizedPnl,
            unrealizedPnl = unrealizedPnl,
            averageEntryPrice =
                if (latestRecord.btcBalance > 0.0) {
                    positionCostBasis / latestRecord.btcBalance
                } else {
                    0.0
                },
            totalApprovedTrades = sortedRecords.countApprovedTrades(),
            totalApprovedBuys = sortedRecords.countApprovedSignal(TradeSignal.WOULD_BUY),
            totalApprovedSells = sortedRecords.countApprovedSignal(TradeSignal.WOULD_SELL),
            averageBuyPrice = if (buyBtcQuantity > 0.0) buyNotional / buyBtcQuantity else 0.0,
            averageSellPrice = if (sellBtcQuantity > 0.0) sellNotional / sellBtcQuantity else 0.0,
            averageHoldDurationMinutes = holdDurations.averageOrZero(),
            rejectionReasonSummary =
                sortedRecords
                    .filter { !it.riskApproved }
                    .groupingBy { RejectionReasonNormalizer.normalize(it.riskReason) }
                    .eachCount()
                    .toSortedMap(),
            analyticsContinuityReliable = continuityAssessment.reliable,
            analyticsContinuityReason = continuityAssessment.reason,
        )
    }

    private data class ContinuityAssessment(
        val reliable: Boolean,
        val reason: String? = null,
    )

    private fun assessContinuity(records: List<DecisionRecord>): ContinuityAssessment {
        val first = records.first()
        if (first.btcBalance > 0.0 || first.eurBalance <= 0.0) {
            return ContinuityAssessment(
                reliable = false,
                reason = "Trade analytics are based on a truncated history slice (first record is already in-position).",
            )
        }

        return ContinuityAssessment(reliable = true)
    }

    private fun List<DecisionRecord>.countApprovedTrades(): Int =
        count {
            it.riskApproved &&
                (it.tradeSignal == TradeSignal.WOULD_BUY.name || it.tradeSignal == TradeSignal.WOULD_SELL.name)
        }

    private fun List<DecisionRecord>.countApprovedSignal(signal: TradeSignal): Int =
        count {
            it.riskApproved &&
                it.tradeSignal == signal.name
        }

    private fun List<Double>.averageOrZero(): Double = if (isEmpty()) 0.0 else average()

    private fun emptyAnalytics(): TradeAnalytics =
        TradeAnalytics(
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
            analyticsContinuityReliable = true,
            analyticsContinuityReason = null,
        )
}
