package com.banjii.bot.backtest

import com.banjii.bot.config.FuturesTpSlConfig
import com.banjii.bot.execution.futures.FuturesTpSlPolicyEngine
import com.banjii.bot.model.MarketRegime
import kotlin.math.max
import kotlin.math.min

/**
 * Replays the deployed futures exit path over a recorded price series.
 *
 * This harness exists because every futures conclusion in this repo came from ad-hoc scripts that
 * re-implemented the exit geometry by hand from a written description, and that description was
 * wrong. So this deliberately *drives* [FuturesTpSlPolicyEngine] rather than modelling it: the
 * engine is the reference behaviour, and the only thing reproduced here is the state threading
 * that [FuturesLifecycleManager] performs between calls.
 *
 * Mirrored from the live path, and the places to check first if fidelity drifts:
 *  - `bestFavorablePrice` ratchets via max/min, seeded at entry (FuturesLifecycleManager:799-814)
 *  - `PartialTp` sets `tp1Reached` and `partialTpTaken` (FuturesLifecycleManager:242-250)
 *  - `StopUpdate` for the pre-TP1 lock and runner-only protection is confirmed only after the
 *    venue accepts; every other `StopUpdate` sets `stopMovedToProfitLock` immediately
 *    (FuturesLifecycleManager:259-296)
 *  - `TrailUpdate` moves `suggestedStopPrice` (FuturesLifecycleManager:298-305)
 *
 * Deliberate simplifications, each of which biases the result in a stated direction:
 *  - Stop submissions are assumed to succeed. Live, they can be rejected or overshoot, so replayed
 *    exits are *better* than reality on the trades where that happens.
 *  - Only the TP/SL path is modelled. Lifecycle and thesis-invalidation closes exit through a
 *    different route and are reported separately rather than silently mixed in.
 *  - Fills happen at the recorded price that breached the stop; slippage and fees are excluded.
 */
class FuturesExitReplayHarness(
    private val engine: FuturesTpSlPolicyEngine = FuturesTpSlPolicyEngine(),
) {
    data class Entry(
        val side: FuturesTpSlPolicyEngine.Side,
        val regime: MarketRegime,
        val entryPrice: Double,
        val positionSize: Double,
        val initialStopPercent: Double,
        val entryRangeBias: String? = null,
        val entryRangeNeutralContext: String? = null,
    )

    data class Result(
        val exitPrice: Double,
        val exitReason: String,
        val pnlPercent: Double,
        val stepsHeld: Int,
        val reachedTp1: Boolean,
        val runnerProtectionActivated: Boolean,
        val preTp1LockActivated: Boolean,
        val finalStopPrice: Double,
        val bestFavorablePercent: Double,
    )

    /**
     * @param prices ordered price observations from entry onward, at the cadence the bot evaluates.
     * @return the replayed exit, or a [Result] marked `still-open` if the series ends first.
     */
    @Suppress("LongMethod")
    fun replay(
        entry: Entry,
        prices: List<Double>,
        config: FuturesTpSlConfig,
    ): Result {
        require(entry.entryPrice > 0.0) { "entryPrice must be positive" }
        require(entry.positionSize > 0.0) { "positionSize must be positive" }

        val isLong = entry.side == FuturesTpSlPolicyEngine.Side.LONG
        val initialStop =
            if (isLong) {
                entry.entryPrice * (1.0 - entry.initialStopPercent / PERCENT)
            } else {
                entry.entryPrice * (1.0 + entry.initialStopPercent / PERCENT)
            }

        var state =
            FuturesTpSlPolicyEngine.State(
                bestFavorablePrice = entry.entryPrice,
                entryRangeBias = entry.entryRangeBias,
                entryRangeNeutralContext = entry.entryRangeNeutralContext,
            )
        var activeStop = initialStop
        // Distinguishes "the trail actually ratcheted" from "protection merely armed". Without it
        // every protected trade reports as a trailing exit even when the stop never left +0.08%,
        // which badly overstates how often the runner logic engages.
        var trailRatcheted = false

        prices.forEachIndexed { step, price ->
            if (price <= 0.0) return@forEachIndexed

            state =
                state.copy(
                    bestFavorablePrice =
                        nextBestFavorablePrice(
                            previousBest = state.bestFavorablePrice ?: entry.entryPrice,
                            isLong = isLong,
                            price = price,
                        ),
                )

            val recommendation =
                engine.evaluate(
                    FuturesTpSlPolicyEngine.Input(
                        side = entry.side,
                        regime = entry.regime,
                        entryPrice = entry.entryPrice,
                        latestPrice = price,
                        positionSize = entry.positionSize,
                        minExecutableSize = null,
                        state = state,
                        config = config,
                    ),
                )
            if (recommendation is FuturesTpSlPolicyEngine.Recommendation.TrailUpdate) trailRatcheted = true
            state = applyRecommendation(state, recommendation)
            activeStop = betterStop(current = activeStop, suggested = state.suggestedStopPrice, isLong = isLong)

            val breached = if (isLong) price <= activeStop else price >= activeStop
            if (breached) {
                return result(
                    entry,
                    state,
                    exitPrice = activeStop,
                    reason = exitReason(state, trailRatcheted),
                    steps = step,
                )
            }
        }

        val last = prices.lastOrNull { it > 0.0 } ?: entry.entryPrice
        return result(entry, state, exitPrice = last, reason = "never-exited", steps = prices.size)
    }

    private fun applyRecommendation(
        state: FuturesTpSlPolicyEngine.State,
        recommendation: FuturesTpSlPolicyEngine.Recommendation,
    ): FuturesTpSlPolicyEngine.State =
        when (recommendation) {
            is FuturesTpSlPolicyEngine.Recommendation.None -> state

            is FuturesTpSlPolicyEngine.Recommendation.PartialTp ->
                state.copy(tp1Reached = true, partialTpTaken = true)

            is FuturesTpSlPolicyEngine.Recommendation.StopUpdate ->
                when (recommendation.reason) {
                    // Confirmed only once the venue accepts the stop; assumed to succeed here.
                    PRE_TP1_PROFIT_LOCK_REASON ->
                        state.copy(
                            preTp1ProfitLockActivated = true,
                            suggestedStopPrice = recommendation.stopPrice,
                        )

                    RUNNER_ONLY_PROTECTION_REASON ->
                        state.copy(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = recommendation.stopPrice,
                        )

                    else ->
                        state.copy(
                            stopMovedToProfitLock = true,
                            suggestedStopPrice = recommendation.stopPrice,
                        )
                }

            is FuturesTpSlPolicyEngine.Recommendation.TrailUpdate ->
                state.copy(suggestedStopPrice = recommendation.suggestedStopPrice)
        }

    private fun nextBestFavorablePrice(
        previousBest: Double,
        isLong: Boolean,
        price: Double,
    ): Double = if (isLong) max(previousBest, price) else min(previousBest, price)

    /** Stops only ever ratchet toward the position, matching the live `improvesStop` guard. */
    private fun betterStop(
        current: Double,
        suggested: Double?,
        isLong: Boolean,
    ): Double {
        if (suggested == null || suggested <= 0.0) return current
        return if (isLong) max(current, suggested) else min(current, suggested)
    }

    private fun exitReason(
        state: FuturesTpSlPolicyEngine.State,
        trailRatcheted: Boolean,
    ): String =
        when {
            trailRatcheted -> "trailing-stop"
            state.runnerProtectionActivated -> "protection-stop"
            state.preTp1ProfitLockActivated -> "pre-tp1-profit-lock"
            state.stopMovedToProfitLock -> "profit-lock"
            else -> "initial-stop"
        }

    private fun result(
        entry: Entry,
        state: FuturesTpSlPolicyEngine.State,
        exitPrice: Double,
        reason: String,
        steps: Int,
    ): Result {
        val isLong = entry.side == FuturesTpSlPolicyEngine.Side.LONG
        val pnl =
            if (isLong) {
                (exitPrice / entry.entryPrice - 1.0) * PERCENT
            } else {
                (entry.entryPrice / exitPrice - 1.0) * PERCENT
            }
        val best = state.bestFavorablePrice ?: entry.entryPrice
        val bestPercent =
            if (isLong) {
                (best / entry.entryPrice - 1.0) * PERCENT
            } else {
                (entry.entryPrice / best - 1.0) * PERCENT
            }
        return Result(
            exitPrice = exitPrice,
            exitReason = reason,
            pnlPercent = pnl,
            stepsHeld = steps,
            reachedTp1 = state.tp1Reached,
            runnerProtectionActivated = state.runnerProtectionActivated,
            preTp1LockActivated = state.preTp1ProfitLockActivated,
            finalStopPrice = state.suggestedStopPrice ?: 0.0,
            bestFavorablePercent = bestPercent,
        )
    }

    companion object {
        /**
         * Mirrors of the reason strings [FuturesTpSlPolicyEngine] emits. They are duplicated rather
         * than imported because the constants live in a private companion on
         * `FuturesLifecycleManager`, and widening live-path visibility for research tooling is not
         * worth the boundary. `FuturesExitReplayHarnessTest` drives the engine directly and fails
         * if these ever stop matching what it actually emits.
         */
        const val PRE_TP1_PROFIT_LOCK_REASON = "pre-tp1-profit-lock"
        const val RUNNER_ONLY_PROTECTION_REASON = "runner-only-protection"

        internal const val PERCENT = 100.0
    }
}
