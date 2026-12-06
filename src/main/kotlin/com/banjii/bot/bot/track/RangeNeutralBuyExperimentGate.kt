package com.banjii.bot.bot.track

import com.banjii.bot.config.AppConfig
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.research.RangeNeutralContext
import com.banjii.bot.research.RangeNeutralContextTelemetryCalculator

object RangeNeutralExperimentGate {
    fun allows(
        request: TrackTradeExecutor.ExecuteRequest,
        v2Outcome: EntryConfidenceV2Evaluator.Outcome,
    ): Boolean {
        val config = request.request.config
        val allowedContexts = allowedContexts(config, request.strategyDecision.signal)
        val rangeNeutralContext =
            allowedContexts
                .takeIf { it.isNotEmpty() }
                ?.let {
                    RangeNeutralContextTelemetryCalculator.calculate(
                        RangeNeutralContextTelemetryCalculator.Input(
                            signal = request.strategyDecision.signal,
                            regime = request.request.marketRegime,
                            rangeBias = request.request.rangeBias,
                            candles = request.request.candles,
                            indicators = request.request.indicators,
                            latestPrice = request.request.latestPrice,
                            rangePositionPercent = request.strategyDecision.rangePositionPercent,
                        ),
                    )
                }
        val allowed = rangeNeutralContext?.context in allowedContexts
        if (allowed) {
            BotLogger.info(
                "ENTRY_CONFIDENCE_V2 range-neutral experiment allowed entry: " +
                    "track=${request.request.track.portfolioId}, signal=${request.strategyDecision.signal.name}, " +
                    "context=${rangeNeutralContext?.context?.name ?: "NONE"}, v2=${v2Outcome.summary}",
            )
        }
        return allowed
    }

    private fun allowedContexts(
        config: AppConfig,
        signal: TradeSignal,
    ): Set<RangeNeutralContext> =
        when (signal) {
            TradeSignal.WOULD_BUY ->
                if (config.entryConfidenceV2RangeNeutralBuyExperimentEnabled) {
                    parseContexts(config.entryConfidenceV2RangeNeutralBuyAllowedContext)
                } else {
                    emptySet()
                }
            TradeSignal.WOULD_SELL ->
                if (config.entryConfidenceV2RangeNeutralSellExperimentEnabled) {
                    parseContexts(config.entryConfidenceV2RangeNeutralSellAllowedContexts)
                } else {
                    emptySet()
                }
            else -> emptySet()
        }

    private fun parseContexts(value: String): Set<RangeNeutralContext> =
        value
            .split(",")
            .mapNotNull { raw ->
                runCatching {
                    RangeNeutralContext.valueOf(raw.trim().uppercase())
                }.getOrNull()
            }
            .toSet()
}

object RangeNeutralBuyExperimentGate {
    fun allows(
        request: TrackTradeExecutor.ExecuteRequest,
        v2Outcome: EntryConfidenceV2Evaluator.Outcome,
    ): Boolean = RangeNeutralExperimentGate.allows(request, v2Outcome)
}
