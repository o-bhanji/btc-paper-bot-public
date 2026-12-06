package com.banjii.bot.execution.futures

import com.banjii.bot.config.PositionGuardianMode
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.OrderSide
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.PositionGuardianState

class PositionGuardianStopSubmitter(
    private val futuresLiveExecutionServiceProvider: (PositionGuardianState) -> FuturesLiveExecutionService,
) {
    constructor(futuresLiveExecutionService: FuturesLiveExecutionService) : this({ futuresLiveExecutionService })

    fun submit(
        state: PositionGuardianState,
        position: FuturesLiveExecutionService.PositionSnapshot,
        accountSnapshot: FuturesLiveExecutionService.AccountSnapshot,
        decision: PositionGuardianDecision,
        marketLatestPrice: Double?,
    ): PositionGuardianStopSubmissionResult {
        if (decision.mode != PositionGuardianMode.ENFORCE || !decision.wouldSubmit) {
            return PositionGuardianStopSubmissionResult.NotAttempted
        }
        val stopPrice =
            decision.recommendedStopPrice?.takeIf { it > 0.0 }
                ?: return PositionGuardianStopSubmissionResult.NotAttempted
        val latestPrice =
            marketLatestPrice
                ?.takeIf { it.isFinite() && it > 0.0 }
                ?: return PositionGuardianStopSubmissionResult.NotAttempted
        val futuresLiveExecutionService = futuresLiveExecutionServiceProvider(state)

        val stopSide = protectiveStopSide(state)
        val venueStop = (futuresLiveExecutionService as? VenueProtectiveStopReadable)?.liveProtectiveStopPrice(stopSide)
        if (venueStop != null && isBetterStop(stopSide, venueStop, stopPrice)) {
            BotLogger.info(
                "POSITION_GUARDIAN stop update refused: track=${state.trackId}, symbol=${state.symbol}, " +
                    "side=${state.side}, venueStop=$venueStop, recommendedStop=$stopPrice, " +
                    "believedStop=${state.currentStopPrice ?: "unknown"}. The venue already holds a better " +
                    "stop than the replacement; leaving it and adopting it.",
            )
            return PositionGuardianStopSubmissionResult.RefusedVenueStopBetter(venueStop)
        }

        val result =
            futuresLiveExecutionService.applySignal(
                FuturesLiveExecutionService.Request(
                    symbol = state.symbol,
                    dryRunEnabled = false,
                    portfolio = portfolio(accountSnapshot, latestPrice),
                    signal = protectiveStopSignal(state),
                    riskDecision = RiskDecision(approved = true, reason = "Position guardian stop update"),
                    latestPrice = latestPrice,
                    tradeAllocationPercent = 0.0,
                    tradingFeePercent = 0.0,
                    slippagePercent = 0.0,
                    maxLeverage = position.leverage.toDouble().coerceAtLeast(MIN_LEVERAGE),
                    requireExchangeStopLoss = true,
                    stopLossPercent = 0.0,
                    stopTriggerPrice = stopPrice,
                    tpSlExchangeSyncEnabled = true,
                    replaceProtectiveStopBeforeSubmit = false,
                    maxNotionalEuro = 0.0,
                    maxDailyLossEuro = Double.MAX_VALUE,
                    executionIntent = executionIntent(decision),
                ),
            )
        return if (result.futuresProtectiveStopUpdated) {
            PositionGuardianStopSubmissionResult.Submitted
        } else {
            PositionGuardianStopSubmissionResult.Failed
        }
    }

    /**
     * Is [candidate] tighter than [current] for a stop closing on [side]?
     *
     * A protective stop closes a long by **selling** below the position and a short by **buying**
     * above it, so a sell stop improves as it rises and a buy stop as it falls.
     */
    private fun isBetterStop(
        side: OrderSide,
        candidate: Double,
        current: Double,
    ): Boolean =
        when (side) {
            OrderSide.SELL -> candidate > current
            OrderSide.BUY -> candidate < current
        }

    private fun protectiveStopSide(state: PositionGuardianState): OrderSide =
        if (state.side.equals("LONG", ignoreCase = true)) OrderSide.SELL else OrderSide.BUY

    private fun executionIntent(decision: PositionGuardianDecision): FuturesExecutionIntent =
        when (decision.action) {
            PositionGuardianAction.WOULD_IMPROVE_STOP -> FuturesExecutionIntent.TRAIL_UPDATE
            else -> FuturesExecutionIntent.STOP_UPDATE
        }

    private fun protectiveStopSignal(state: PositionGuardianState): TradeSignal =
        if (state.side.equals("LONG", ignoreCase = true)) TradeSignal.WOULD_SELL else TradeSignal.WOULD_BUY

    private fun portfolio(
        accountSnapshot: FuturesLiveExecutionService.AccountSnapshot,
        latestPrice: Double,
    ): PaperPortfolio =
        PaperPortfolio(
            eurBalance = accountSnapshot.availableBalance,
            btcBalance = 0.0,
            initialEurBalance = accountSnapshot.totalWalletBalance,
            lastPrice = latestPrice,
            portfolioValue = accountSnapshot.totalWalletBalance,
            pnl = 0.0,
        )

    private companion object {
        private const val MIN_LEVERAGE = 1.0
    }
}
