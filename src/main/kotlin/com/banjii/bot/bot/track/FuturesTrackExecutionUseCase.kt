package com.banjii.bot.bot.track

import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.CoinbaseVenueRiskEvaluator
import com.banjii.bot.risk.VenueRiskDecision
import com.banjii.bot.risk.VenueRiskTarget
import com.banjii.bot.strategy.adaptive.AdaptiveDownsideReleaseDecision
import com.banjii.bot.strategy.adaptive.AdaptiveDownsideTelemetryLogger
import kotlin.math.abs

class FuturesTrackExecutionUseCase(
    private val coinbaseVenueRiskEvaluator: CoinbaseVenueRiskEvaluator,
) {
    data class ExecuteRequest(
        val request: TrackExecutionRequest,
        val dependencies: TrackRuntimeDependencies,
        val trackContext: TrackContext,
        val strategyDecision: StrategyDecision,
        val riskDecision: RiskDecision,
        val adaptiveReleaseDecision: AdaptiveDownsideReleaseDecision,
        val effectiveTradeAllocationPercent: Double,
        val runtimePortfolioSnapshot: (TrackExecutionRequest, PaperPortfolio) -> PaperPortfolio,
        val btcExposurePercent: (PaperPortfolio) -> Double,
    )

    data class ExecuteResult(
        val venueRiskDecisions: List<VenueRiskDecision>,
        val tradeExecution: TrackTradeExecutor.ExecuteResult,
    )

    fun execute(input: ExecuteRequest): ExecuteResult {
        val lifecycleCloseCandidate =
            isLifecycleCloseCandidate(
                signal = input.strategyDecision.signal,
                dependencies = input.dependencies,
                symbol = input.request.config.symbol,
                venueProductId = input.request.config.futuresProductId,
            )
        val venueRiskDecisions =
            if (input.request.config.venueScopedRiskEnabled) {
                val coinbaseVenueDecision =
                    coinbaseVenueRiskEvaluator.evaluate(
                        request = input.request,
                        dependencies = input.dependencies,
                        trackContext = input.trackContext,
                        strategyDecision = input.strategyDecision,
                        defaultRiskDecision = input.riskDecision,
                        adaptiveReleaseDecision = input.adaptiveReleaseDecision,
                        lifecycleCloseCandidate = lifecycleCloseCandidate,
                    )
                listOf(
                    VenueRiskDecision(
                        venue = VenueRiskTarget.COINBASE_FUTURES_LIVE,
                        decision = coinbaseVenueDecision,
                    ),
                )
            } else {
                emptyList()
            }
        logVenueRiskComparison(
            signal = input.strategyDecision.signal,
            venueScopedRiskEnabled = input.request.config.venueScopedRiskEnabled,
            globalRiskDecision = input.riskDecision,
            venueRiskDecisions = venueRiskDecisions,
        )
        AdaptiveDownsideTelemetryLogger.log(
            enabled = input.request.campaignConfig.adaptiveDownsideReleaseEnabled,
            decision = input.adaptiveReleaseDecision,
            riskDecision = input.riskDecision,
        )
        val tradeExecution =
            TrackTradeExecutor.execute(
                request =
                    TrackTradeExecutor.ExecuteRequest(
                        request = input.request,
                        dependencies = input.dependencies,
                        trackContext = input.trackContext,
                        strategyDecision = input.strategyDecision,
                        riskDecision = input.riskDecision,
                        venueRiskDecisions = venueRiskDecisions,
                        effectiveTradeAllocationPercent = input.effectiveTradeAllocationPercent,
                    ),
                runtimePortfolioSnapshot = input.runtimePortfolioSnapshot,
                btcExposurePercent = input.btcExposurePercent,
            )
        return ExecuteResult(
            venueRiskDecisions = venueRiskDecisions,
            tradeExecution = tradeExecution,
        )
    }

    private fun isLifecycleCloseCandidate(
        signal: TradeSignal,
        dependencies: TrackRuntimeDependencies,
        symbol: String,
        venueProductId: String?,
    ): Boolean {
        val executableSignal = signal == TradeSignal.WOULD_BUY || signal == TradeSignal.WOULD_SELL
        if (!executableSignal) return false
        val snapshot = runCatching { dependencies.futuresLiveExecutionService.fetchAccountSnapshot() }.getOrNull() ?: return false
        val position =
            snapshot.positions.firstOrNull {
                TrackSymbolMatcher.matchesInstrument(it.symbol, symbol, venueProductId) && abs(it.positionAmt) > 0.0
            } ?: return false
        return (position.positionAmt > 0.0 && signal == TradeSignal.WOULD_SELL) ||
            (position.positionAmt < 0.0 && signal == TradeSignal.WOULD_BUY)
    }

    private fun logVenueRiskComparison(
        signal: TradeSignal,
        venueScopedRiskEnabled: Boolean,
        globalRiskDecision: RiskDecision,
        venueRiskDecisions: List<VenueRiskDecision>,
    ) {
        val eligibleSignal = signal == TradeSignal.WOULD_BUY || signal == TradeSignal.WOULD_SELL
        if (!venueScopedRiskEnabled || !eligibleSignal) {
            return
        }
        val coinbaseDecision =
            venueRiskDecisions
                .firstOrNull { it.venue == VenueRiskTarget.COINBASE_FUTURES_LIVE }
                ?.decision
                ?: globalRiskDecision
        BotLogger.info(
            "Venue risk compare (${signal.name}): " +
                "globalApproved=${globalRiskDecision.approved}, globalReason=${globalRiskDecision.reason}; " +
                "coinbaseApproved=${coinbaseDecision.approved}, coinbaseReason=${coinbaseDecision.reason}",
        )
    }
}
