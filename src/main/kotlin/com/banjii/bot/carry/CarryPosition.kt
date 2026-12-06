package com.banjii.bot.carry

import java.time.Instant

/**
 * Where a coin's assets actually sit, **derived from the venue** on every invocation.
 *
 * This is never persisted and never trusted from memory. It is read fresh each run from the spot
 * balance, the INTX balance and the open perp position, because a state machine that believes its own
 * record will eventually act on a position that no longer exists.
 *
 * The phases are the same going in and coming out — what differs is [CarryIntent], the direction of
 * travel. Splitting the two is what keeps the model small: five phases and three intents describe every
 * situation, including the partial ones.
 */
enum class CarryPhase {
    /** Nothing held, or only unsellable dust. */
    FLAT,

    /** Coin bought and sitting in the spot portfolio, backing nothing. */
    SPOT_HELD,

    /** Transfer accepted but the INTX balance has not moved yet. The short must wait. */
    COLLATERAL_PENDING,

    /** Coin is in INTX and counts as collateral, but no perp is open. Price is unhedged. */
    COLLATERAL_POSTED,

    /** Coin in INTX, perp short open against it. The only phase that earns funding. */
    HEDGED,
}

/**
 * Where the position is trying to get to. **This is the only thing persisted**, because it is the only
 * thing the venue cannot tell us: a coin sitting in INTX with no perp looks identical whether we are
 * halfway in or halfway out.
 */
enum class CarryIntent {
    /** Working towards [CarryPhase.HEDGED]. Abortable — unwinding costs only fees. */
    OPENING,

    /** Hedged and collecting. No action until funding drops below the exit threshold. */
    HOLDING,

    /** Working towards [CarryPhase.FLAT]. Not abortable once the perp is closed. */
    CLOSING,
}

/**
 * A position as the strategy understands it: the persisted intent, plus the phase observed this run.
 *
 * [phase] is transient and [intent] is durable, so a cold start reloads intent and re-derives phase.
 * That asymmetry is deliberate — it means stale storage can misremember *where we were going*, which is
 * recoverable, but never *what we hold*, which is not.
 */
data class CarryPosition(
    val asset: String,
    val intent: CarryIntent,
    val phase: CarryPhase,
    /** Spot units held outside INTX. */
    val spotUnits: Double,
    /**
     * Units held inside INTX, counting as collateral.
     *
     * **Units, never value.** A transfer can take tens of seconds to post, and the coin's price moves
     * in that window while the quantity does not. Resolving [CarryPhase.COLLATERAL_PENDING] against a
     * euro figure would fail spuriously on a price dip and — worse — could pass on a spike before the
     * collateral had actually landed.
     *
     * The comparison is against units *transferred*, not units intended: spot fees can be taken in the
     * base asset, so buying €50 of a coin yields slightly fewer units than €50 bought, and a check
     * against the original target would never be satisfied.
     */
    val collateralUnits: Double,
    /** Perp units short. Zero means no hedge, whatever the intent says. */
    val shortUnits: Double,
    val openedAt: Instant?,
    val updatedAt: Instant,
) {
    /** Exposed to price with no offsetting hedge — the state this whole design exists to avoid. */
    val isUnhedged: Boolean
        get() = phase != CarryPhase.FLAT && phase != CarryPhase.HEDGED

    /** Mid-sequence: neither flat nor fully hedged, so this run must finish it or unwind it. */
    val isPartial: Boolean
        get() = isUnhedged
}

/**
 * What the strategy decided to do about one coin this run.
 *
 * Every run produces one of these per coin whether or not anything happens, so the dry-run logs read as
 * a continuous record rather than only showing activity. A quiet log is otherwise indistinguishable
 * from a broken one.
 */
data class CarryDecision(
    val asset: String,
    val action: CarryAction,
    val phase: CarryPhase,
    val intent: CarryIntent,
    /** Trailing-72h funding, annualised, that drove the decision. */
    val signalAnnualised: Double,
    val reason: String,
) {
    fun describe(): String =
        "%s %s phase=%s intent=%s signal=%+.1f%% — %s".format(
            asset,
            action,
            phase,
            intent,
            signalAnnualised * PERCENT,
            reason,
        )

    private companion object {
        const val PERCENT = 100.0
    }
}

enum class CarryAction {
    /** Nothing to do. */
    NONE,

    /** Buy spot and begin the sequence towards hedged. */
    OPEN_BUY_SPOT,

    /** Move the coin into INTX so it can collateralise its own short. */
    OPEN_TRANSFER_IN,

    /** Waiting for a transfer to post. Not an error — the short is deliberately withheld. */
    OPEN_AWAIT_COLLATERAL,

    /** Short the perp against the posted collateral. Completes the hedge. */
    OPEN_SHORT_PERP,

    /** Close the perp, the first step out. */
    CLOSE_PERP,

    /** Move the coin back out of INTX. */
    CLOSE_TRANSFER_OUT,

    /** Sell the coin. Retried to completion, because until it lands the leg is unhedged. */
    CLOSE_SELL_SPOT,

    /** Abandon a half-built entry before any perp existed. Costs fees, not exposure. */
    ABORT_ENTRY,
    ;

    /** Moves the position towards hedged. [OPEN_AWAIT_COLLATERAL] is excluded — waiting is not progress. */
    val isOpening: Boolean
        get() = this == OPEN_BUY_SPOT || this == OPEN_TRANSFER_IN || this == OPEN_SHORT_PERP

    /** Moves the position towards flat, whether by unwinding or by abandoning an entry. */
    val isClosing: Boolean
        get() =
            this == CLOSE_PERP || this == CLOSE_TRANSFER_OUT || this == CLOSE_SELL_SPOT ||
                this == ABORT_ENTRY
}
