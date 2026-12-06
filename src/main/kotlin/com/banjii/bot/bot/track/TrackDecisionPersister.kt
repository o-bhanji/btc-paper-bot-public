package com.banjii.bot.bot.track

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.portfolio.PaperTradeResult

object TrackDecisionPersister {
    data class PersistRequest(
        val request: TrackExecutionRequest,
        val strategyDecision: StrategyDecision,
        val riskDecision: RiskDecision,
        val tradeResult: PaperTradeResult,
        val finalTradeAllocationPercent: Double,
        val updatedPortfolio: PaperPortfolio,
        val persistedPortfolio: PaperPortfolio,
        val dependencies: TrackRuntimeDependencies,
        val btcExposurePercent: (PaperPortfolio) -> Double,
        val futuresLifecycleExitReason: String? = null,
    )

    fun persist(persistRequest: PersistRequest): DecisionRecord {
        persistRequest.dependencies.portfolioRepository.save(
            portfolio = persistRequest.updatedPortfolio,
            portfolioId = persistRequest.request.track.portfolioId,
        )
        val decisionRecord =
            DecisionRecord(
                timestamp = persistRequest.request.currentTimestamp.toString(),
                symbol = persistRequest.request.config.symbol,
                latestPrice = persistRequest.request.latestPrice,
                sma20 = persistRequest.request.indicators.sma20,
                volatilityPercent = persistRequest.request.indicators.volatilityPercent,
                recentHigh = persistRequest.request.indicators.recentHigh,
                recentLow = persistRequest.request.indicators.recentLow,
                marketRegime = persistRequest.request.marketRegime.name,
                rangeBias = persistRequest.request.rangeBias?.name,
                tradeSignal = persistRequest.strategyDecision.signal.name,
                strategyVersion = persistRequest.request.track.strategyVersion,
                experimentName = persistRequest.request.track.experimentName,
                executionMode = persistRequest.request.config.executionMode,
                strategyReason = persistRequest.strategyDecision.reason,
                futuresLifecycleExitReason = persistRequest.futuresLifecycleExitReason,
                futuresLifecycleCloseRequestedQty = persistRequest.tradeResult.futuresLifecycleCloseRequestedQty,
                futuresLifecycleCloseExecutedQty = persistRequest.tradeResult.futuresLifecycleCloseExecutedQty,
                futuresLifecycleCloseOnlyUsed = persistRequest.tradeResult.futuresLifecycleCloseOnlyUsed,
                futuresLifecyclePreventedFlip = persistRequest.tradeResult.futuresLifecyclePreventedFlip,
                futuresLifecycleResultingPositionAfterClose = persistRequest.tradeResult.futuresLifecycleResultingPositionAfterClose,
                lowerZone = persistRequest.strategyDecision.lowerZone,
                upperZone = persistRequest.strategyDecision.upperZone,
                rangePositionPercent = persistRequest.strategyDecision.rangePositionPercent,
                riskApproved = persistRequest.riskDecision.approved,
                riskReason = persistRequest.riskDecision.reason,
                eurBalance = persistRequest.persistedPortfolio.eurBalance,
                btcBalance = persistRequest.persistedPortfolio.btcBalance,
                portfolioValue = persistRequest.persistedPortfolio.portfolioValue,
                btcExposurePercent = persistRequest.btcExposurePercent(persistRequest.persistedPortfolio),
                pnl = persistRequest.persistedPortfolio.pnl,
                estimatedFeeEur = persistRequest.tradeResult.estimatedFeeEur,
                estimatedSlippageCostEur = persistRequest.tradeResult.estimatedSlippageCostEur,
                totalEstimatedCostEur = persistRequest.tradeResult.totalEstimatedCostEur,
                effectiveTradeAllocationPercent = persistRequest.finalTradeAllocationPercent,
            )
        persistRequest.dependencies.decisionRepository.save(decisionRecord)
        return decisionRecord
    }
}
