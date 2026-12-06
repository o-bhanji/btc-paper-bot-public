package com.banjii.bot.risk

import com.banjii.bot.bot.track.TrackContext
import com.banjii.bot.bot.track.TrackExecutionRequest
import com.banjii.bot.bot.track.TrackRiskEvaluator
import com.banjii.bot.bot.track.TrackRuntimeDependencies
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.market.MarketSymbolMatcher
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.strategy.adaptive.AdaptiveDownsideReleaseDecision

class CoinbaseVenueRiskEvaluator {
    fun evaluate(
        request: TrackExecutionRequest,
        dependencies: TrackRuntimeDependencies,
        trackContext: TrackContext,
        strategyDecision: StrategyDecision,
        defaultRiskDecision: RiskDecision,
        adaptiveReleaseDecision: AdaptiveDownsideReleaseDecision,
        lifecycleCloseCandidate: Boolean = false,
    ): RiskDecision {
        val shouldEvaluateVenueRisk =
            (strategyDecision.signal == TradeSignal.WOULD_BUY || strategyDecision.signal == TradeSignal.WOULD_SELL) &&
                request.config.futuresLiveEnabled &&
                request.config.futuresLiveExecutionEnabled
        if (!shouldEvaluateVenueRisk) {
            return defaultRiskDecision
        }
        if (lifecycleCloseCandidate) {
            BotLogger.info(
                "Coinbase venue risk bypassed for lifecycle-close candidate " +
                    "(signal=${strategyDecision.signal.name}, approved=${defaultRiskDecision.approved}, " +
                    "reason=${defaultRiskDecision.reason})",
            )
            return defaultRiskDecision
        }
        return runCatching {
            val snapshot = dependencies.futuresLiveExecutionService.fetchAccountSnapshot()
            val symbolPosition =
                snapshot.positions.firstOrNull {
                    MarketSymbolMatcher.matchesInstrument(
                        venueSymbol = it.symbol,
                        configSymbol = request.config.symbol,
                        venueProductId = request.config.futuresProductId,
                    )
                }
            val baseExposure = symbolPosition?.positionAmt ?: 0.0
            val quoteBalance = snapshot.availableBalance
            val portfolioValue = quoteBalance + (baseExposure * request.latestPrice)
            val venuePortfolio =
                PaperPortfolio(
                    eurBalance = quoteBalance,
                    btcBalance = baseExposure,
                    initialEurBalance = quoteBalance,
                    lastPrice = request.latestPrice,
                    portfolioValue = portfolioValue,
                    pnl = 0.0,
                )
            TrackRiskEvaluator.evaluate(
                request = request,
                strategyDecision = strategyDecision,
                trackContext = trackContext,
                dependencies = dependencies,
                trendDownTargetBtcExposureOverride = adaptiveReleaseDecision.trendDownTargetExposureOverride,
                sellCooldownMinutesOverride = adaptiveReleaseDecision.sellCooldownMinutesOverride,
                portfolioOverride = venuePortfolio,
            )
        }.getOrElse { error ->
            BotLogger.error("Coinbase venue risk fallback to default: ${error.message ?: "unknown error"}")
            defaultRiskDecision
        }
    }
}
