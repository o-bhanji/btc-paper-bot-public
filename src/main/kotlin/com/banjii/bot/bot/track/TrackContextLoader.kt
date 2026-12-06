package com.banjii.bot.bot.track

import com.banjii.bot.model.PaperPortfolio
import java.time.Instant

object TrackContextLoader {
    data class LoadRequest(
        val request: TrackExecutionRequest,
        val dependencies: TrackRuntimeDependencies,
    )

    fun load(
        request: LoadRequest,
        runtimePortfolioSnapshot: (TrackExecutionRequest, PaperPortfolio) -> PaperPortfolio,
    ): TrackContext {
        val trackRecords =
            request.dependencies.allSymbolRecords
                .filter {
                    it.strategyVersion == request.request.track.strategyVersion &&
                        it.experimentName == request.request.track.experimentName &&
                        it.symbol == request.request.config.symbol
                }
                .sortedBy { Instant.parse(it.timestamp) }
        val cooldownRecords =
            TrackRecordSelectors.cooldownRecords(
                records = trackRecords,
                executionMode = request.request.executionMode,
                symbol = request.request.config.symbol,
                orderIntentRepository = request.dependencies.orderIntentRepository,
            )
        val loadedPortfolio =
            request.dependencies.portfolioRepository.loadOrCreate(
                initialEurBalance = request.request.config.initialEurBalance,
                latestPrice = request.request.latestPrice,
                portfolioId = request.request.track.portfolioId,
            ).withUpdatedPrice(request.request.latestPrice)
        val currentPortfolio =
            runtimePortfolioSnapshot(request.request, loadedPortfolio)
        return TrackContext(
            trackRecords = trackRecords,
            cooldownRecords = cooldownRecords,
            currentPortfolio = currentPortfolio,
        )
    }

    private fun PaperPortfolio.withUpdatedPrice(latestPrice: Double): PaperPortfolio {
        val updatedPortfolioValue = eurBalance + (btcBalance * latestPrice)

        return copy(
            lastPrice = latestPrice,
            portfolioValue = updatedPortfolioValue,
            pnl = updatedPortfolioValue - initialEurBalance,
        )
    }
}
