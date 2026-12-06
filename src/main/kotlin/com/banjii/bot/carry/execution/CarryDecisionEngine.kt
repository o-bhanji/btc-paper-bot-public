package com.banjii.bot.carry.execution

import com.banjii.bot.carry.CarryAction
import com.banjii.bot.carry.CarryDecision
import com.banjii.bot.carry.CarryIntent
import com.banjii.bot.carry.CarryPhase
import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.carry.signal.SignalVerdict
import com.banjii.bot.carry.signal.verdict

/**
 * Decides what to do about one coin from three inputs: where its assets are, where it was trying to
 * get to, and what funding is paying.
 *
 * Pure, so every partial state can be exercised without a venue. That matters more here than anywhere
 * else in the strategy — the dangerous states are the ones that only occur when something fails
 * halfway, which is exactly what is hard to reproduce live.
 *
 * Two invariants run through the table:
 *
 * **Unwinding beats opening.** Any holding that is neither flat nor hedged is exposed to price, so
 * finishing or reversing it takes priority over a fresh entry however good the funding looks.
 *
 * **A position never abandons a sequence.** Every state maps to an action that either completes the
 * journey or retreats from it. Nothing returns `NONE` while assets sit half-moved.
 */
fun decide(
    asset: String,
    phase: CarryPhase,
    intent: CarryIntent?,
    annualisedFunding: Double,
    config: CarryConfig,
    openPositions: Int,
): CarryDecision {
    val signal = verdict(annualisedFunding, intent, config, openPositions)
    val (action, reason) = action(phase, intent, signal)
    return CarryDecision(
        asset = asset,
        action = action,
        phase = phase,
        intent = intent ?: CarryIntent.HOLDING,
        signalAnnualised = annualisedFunding,
        reason = reason,
    )
}

private fun action(
    phase: CarryPhase,
    intent: CarryIntent?,
    signal: SignalVerdict,
): Pair<CarryAction, String> =
    when (intent) {
        null -> untracked(phase, signal)
        CarryIntent.OPENING -> if (signal == SignalVerdict.EXIT) retreat(phase) else advance(phase)
        CarryIntent.HOLDING -> holding(phase, signal)
        CarryIntent.CLOSING -> retreat(phase)
    }

/**
 * A coin the strategy has no record of.
 *
 * Flat is the normal case. Anything else is a holding we did not put there, or one whose record was
 * lost — either way it is reported rather than silently adopted or silently unwound, because both of
 * those are decisions a reconciler should not make alone about real assets.
 */
private fun untracked(
    phase: CarryPhase,
    signal: SignalVerdict,
): Pair<CarryAction, String> =
    when {
        phase != CarryPhase.FLAT ->
            CarryAction.NONE to "UNMANAGED: venue holding with no stored intent, left alone for a human"
        signal == SignalVerdict.ENTER -> CarryAction.OPEN_BUY_SPOT to "funding above entry, opening"
        else -> CarryAction.NONE to "flat, funding below entry"
    }

/** Working towards hedged: take the next step from wherever the assets actually are. */
private fun advance(phase: CarryPhase): Pair<CarryAction, String> =
    when (phase) {
        CarryPhase.FLAT -> CarryAction.OPEN_BUY_SPOT to "no coin yet, buying"
        CarryPhase.SPOT_HELD -> CarryAction.OPEN_TRANSFER_IN to "coin in spot, moving to collateral"
        CarryPhase.COLLATERAL_PENDING ->
            CarryAction.OPEN_AWAIT_COLLATERAL to "transfer accepted, INTX balance has not moved yet"
        CarryPhase.COLLATERAL_POSTED -> CarryAction.OPEN_SHORT_PERP to "collateral posted, shorting to hedge"
        CarryPhase.HEDGED -> CarryAction.NONE to "hedged, collecting funding"
    }

/**
 * Working towards flat, whether by choice or by abandoning a half-built entry.
 *
 * Ordering is forced: the perp must close before the coin can leave INTX, and the coin must leave INTX
 * before it can be sold. The window between closing the perp and selling the spot is the one moment
 * the position is knowingly unhedged, which is why that sale is retried to completion rather than
 * deferred to the next invocation.
 */
private fun retreat(phase: CarryPhase): Pair<CarryAction, String> =
    when (phase) {
        CarryPhase.HEDGED -> CarryAction.CLOSE_PERP to "unwinding, closing the hedge first"
        CarryPhase.COLLATERAL_POSTED -> CarryAction.CLOSE_TRANSFER_OUT to "no hedge, moving coin out of INTX"
        CarryPhase.COLLATERAL_PENDING ->
            CarryAction.OPEN_AWAIT_COLLATERAL to "transfer in flight, cannot unwind until it settles"
        CarryPhase.SPOT_HELD -> CarryAction.CLOSE_SELL_SPOT to "coin in spot and unhedged, selling"
        CarryPhase.FLAT -> CarryAction.NONE to "flat, position complete"
    }

/**
 * Hedged and collecting, or believed to be.
 *
 * A `HOLDING` intent on any phase but `HEDGED` means the hedge is gone while the coin remains — a perp
 * force-closed by a delisting looks exactly like this. Unwinding is the safe response: re-shorting
 * would rebuild a position the venue may have removed for a reason.
 */
private fun holding(
    phase: CarryPhase,
    signal: SignalVerdict,
): Pair<CarryAction, String> =
    when {
        phase != CarryPhase.HEDGED ->
            retreat(phase).first to "hedge missing while holding, unwinding rather than re-shorting"
        signal == SignalVerdict.EXIT -> CarryAction.CLOSE_PERP to "funding below exit, unwinding"
        else -> CarryAction.NONE to "hedged, collecting funding"
    }
