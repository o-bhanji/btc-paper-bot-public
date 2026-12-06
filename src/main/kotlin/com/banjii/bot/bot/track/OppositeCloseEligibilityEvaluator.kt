package com.banjii.bot.bot.track

import com.banjii.bot.config.AppConfig
import com.banjii.bot.execution.futures.FuturesLiveExecutionService
import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.FuturesLifecycleState
import com.banjii.bot.risk.RangeBias
import java.time.Duration
import java.time.Instant
import kotlin.math.abs

object OppositeCloseEligibilityEvaluator {
    enum class Decision {
        NOT_APPLICABLE,
        ALLOW_CLOSE,
        DEFER_CLOSE,
    }

    enum class Reason {
        NOT_OPPOSITE_SIGNAL,
        LIFECYCLE_PROGRESS_REACHED,
        REGIME_INVALIDATION,
        MAX_HOLD_EXCEEDED,
        POST_TP1_RUNNER_AWAITING_PROFIT_LOCK,
        RANGE_SELL_TACTICAL_EXIT_AFTER_TP1,
        PROTECTED_RANGE_RUNNER_TRAILING_GOVERNS,
        CONFIDENCE_STRONG_DEFER,
        CONFIDENCE_COLLAPSE_ALLOWED,
        CONFIDENCE_COLLAPSE_PENDING_PERSISTENCE,
        AWAITING_LIFECYCLE_OR_DETERIORATION,
    }

    data class Outcome(
        val decision: Decision,
        val reason: Reason,
        val confidence: ParticipationConfidenceEvaluator.Outcome? = null,
    )

    data class EvaluateInput(
        val executionIntent: FuturesExecutionIntent,
        val signal: TradeSignal,
        val symbol: String,
        val snapshot: FuturesLiveExecutionService.AccountSnapshot,
        val lifecycleState: FuturesLifecycleState?,
        val marketRegime: MarketRegime,
        val indicators: MarketIndicators,
        val latestPrice: Double,
        val trackRecords: List<DecisionRecord>,
        val config: AppConfig,
        val now: Instant,
    )

    fun evaluate(input: EvaluateInput): Outcome {
        if (!isEligibleIntent(input.executionIntent) || !isExecutableSignal(input.signal)) {
            return notApplicable()
        }
        val position = findOpenPosition(input) ?: return notApplicable()
        if (!isOppositeSignal(position.positionAmt, input.signal)) return notApplicable()

        val lifecycleState = input.lifecycleState ?: return defer()
        if (isRangeSellTacticalExit(position.positionAmt, input.signal, lifecycleState)) {
            return allow(Reason.RANGE_SELL_TACTICAL_EXIT_AFTER_TP1)
        }
        if (isRegimeInvalidated(position.positionAmt, input.marketRegime, input.config)) return allow(Reason.REGIME_INVALIDATION)
        if (isMaxHoldExceeded(lifecycleState.openedAt, input.now, input.config.futuresLifecycleMaxHoldMinutes)) {
            return allow(Reason.MAX_HOLD_EXCEEDED)
        }
        val protectedRangeRunner = isProtectedRangeRunner(lifecycleState)
        if (!protectedRangeRunner && hasLifecycleProgress(lifecycleState)) {
            return allow(Reason.LIFECYCLE_PROGRESS_REACHED)
        }
        if (input.config.participationConfidenceEnabled) {
            val confidence =
                ParticipationConfidenceEvaluator.evaluate(
                    ParticipationConfidenceEvaluator.Input(
                        positionAmt = position.positionAmt,
                        marketRegime = input.marketRegime,
                        indicators = input.indicators,
                        latestPrice = input.latestPrice,
                        lifecycleState = lifecycleState,
                        config = input.config,
                    ),
                )
            if (confidence.band == ParticipationConfidenceEvaluator.Band.STRONG) {
                return defer(Reason.CONFIDENCE_STRONG_DEFER, confidence)
            }
            if (confidence.band == ParticipationConfidenceEvaluator.Band.COLLAPSE) {
                return if (hasSoftCollapsePersistence(input)) {
                    allow(Reason.CONFIDENCE_COLLAPSE_ALLOWED, confidence)
                } else {
                    defer(Reason.CONFIDENCE_COLLAPSE_PENDING_PERSISTENCE, confidence)
                }
            }
            if (lifecycleState.partialTpTaken && !lifecycleState.stopMovedToProfitLock) {
                return defer(Reason.POST_TP1_RUNNER_AWAITING_PROFIT_LOCK, confidence)
            }
            if (protectedRangeRunner) {
                return defer(Reason.PROTECTED_RANGE_RUNNER_TRAILING_GOVERNS, confidence)
            }
            return defer(Reason.AWAITING_LIFECYCLE_OR_DETERIORATION, confidence)
        }
        if (lifecycleState.partialTpTaken && !lifecycleState.stopMovedToProfitLock) {
            return defer(Reason.POST_TP1_RUNNER_AWAITING_PROFIT_LOCK)
        }
        if (protectedRangeRunner) {
            return defer(Reason.PROTECTED_RANGE_RUNNER_TRAILING_GOVERNS)
        }
        return defer()
    }

    private fun notApplicable() = Outcome(Decision.NOT_APPLICABLE, Reason.NOT_OPPOSITE_SIGNAL, confidence = null)

    private fun defer(
        reason: Reason = Reason.AWAITING_LIFECYCLE_OR_DETERIORATION,
        confidence: ParticipationConfidenceEvaluator.Outcome? = null,
    ) = Outcome(Decision.DEFER_CLOSE, reason, confidence = confidence)

    private fun allow(
        reason: Reason,
        confidence: ParticipationConfidenceEvaluator.Outcome? = null,
    ) = Outcome(Decision.ALLOW_CLOSE, reason, confidence = confidence)

    private fun isEligibleIntent(executionIntent: FuturesExecutionIntent) = executionIntent == FuturesExecutionIntent.NORMAL_ENTRY

    private fun isExecutableSignal(signal: TradeSignal) = signal == TradeSignal.WOULD_BUY || signal == TradeSignal.WOULD_SELL

    private fun findOpenPosition(input: EvaluateInput): FuturesLiveExecutionService.PositionSnapshot? =
        input.snapshot.positions.firstOrNull {
            TrackSymbolMatcher.symbolsMatch(it.symbol, input.symbol) && abs(it.positionAmt) > 0.0
        }

    private fun isOppositeSignal(
        positionAmt: Double,
        signal: TradeSignal,
    ): Boolean =
        (positionAmt > 0.0 && signal == TradeSignal.WOULD_SELL) ||
            (positionAmt < 0.0 && signal == TradeSignal.WOULD_BUY)

    private fun hasLifecycleProgress(state: FuturesLifecycleState) = state.stopMovedToProfitLock

    private fun isRegimeInvalidated(
        positionAmt: Double,
        regime: MarketRegime,
        config: AppConfig,
    ): Boolean {
        if (positionAmt > 0.0 && config.futuresLifecycleLongInvalidationOnTrendDown && regime == MarketRegime.TREND_DOWN) {
            return true
        }
        return positionAmt < 0.0 && config.futuresLifecycleShortInvalidationOnTrendUp && regime == MarketRegime.TREND_UP
    }

    private fun isMaxHoldExceeded(
        openedAt: Instant,
        now: Instant,
        maxHoldMinutes: Long,
    ): Boolean {
        if (maxHoldMinutes <= 0) return false
        return Duration.between(openedAt, now).toMinutes() >= maxHoldMinutes
    }

    private fun hasSoftCollapsePersistence(input: EvaluateInput): Boolean {
        val requiredCycles = input.config.participationConfidenceCollapsePersistenceCycles
        if (requiredCycles <= 1) return true
        val oppositeSignalName = input.signal.name
        val recentSameOppositeSignals =
            input.trackRecords
                .asReversed()
                .takeWhile { it.tradeSignal == oppositeSignalName }
                .count()
        return recentSameOppositeSignals + 1 >= requiredCycles
    }
}

private fun isRangeSellTacticalExit(
    positionAmt: Double,
    signal: TradeSignal,
    state: FuturesLifecycleState,
): Boolean =
    positionAmt < 0.0 &&
        signal == TradeSignal.WOULD_BUY &&
        state.side == "SHORT" &&
        state.entryRegime == MarketRegime.RANGE.name &&
        isBullishDriftRangeOrLegacyState(state) &&
        hasProtectedMilestone(state)

private fun hasProtectedMilestone(state: FuturesLifecycleState): Boolean =
    state.tp1Reached ||
        state.partialTpTaken ||
        state.partialTpSkippedSmallPosition ||
        state.runnerProtectionActivated

private fun isProtectedRangeRunner(state: FuturesLifecycleState): Boolean =
    state.entryRegime == MarketRegime.RANGE.name &&
        hasProtectedMilestone(state)

private fun isBullishDriftRangeOrLegacyState(state: FuturesLifecycleState): Boolean =
    state.entryRangeBias == null || state.entryRangeBias == RangeBias.RANGE_BULLISH_DRIFT.name
