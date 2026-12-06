package com.banjii.bot.carry.execution

import com.banjii.bot.carry.CarryAction
import com.banjii.bot.carry.CarryDecision
import com.banjii.bot.logging.BotLogger

/** What one venue leg did. Never an exception: a failed leg is a fact the next cycle acts on. */
data class CarryLegResult(
    val asset: String,
    val action: CarryAction,
    val performed: Boolean,
    val detail: String,
    /**
     * Units the leg **asked** for, where it moves units. Not a fill: market IOC orders settle after they
     * acknowledge, so the filled quantity is read from the balance on the next cycle.
     */
    val units: Double? = null,
) {
    fun describe(): String =
        "%s %s %s — %s%s".format(
            asset,
            action,
            if (performed) "OK" else "FAILED",
            detail,
            units?.let { " (%.8f units)".format(it) }.orEmpty(),
        )
}

/**
 * Turns one [CarryDecision] into one venue call.
 *
 * **One leg per invocation, deliberately.** The phase that drives the next decision is re-observed from
 * the venue every cycle, so the sequence is restartable from whatever actually happened rather than from
 * what this process believed. Performing several legs here would mean holding a belief about the venue
 * across calls, which is the failure the phase machine exists to prevent.
 *
 * **Failure never propagates.** A rejected order, a timeout, an unreachable host — all become a
 * [CarryLegResult] with `performed = false`. The strategy then re-observes and re-decides, which is the
 * same path a cold start takes and is therefore the path that already works. Throwing would abort the
 * whole cycle and leave the other positions unevaluated.
 *
 * **Sizing comes from the venue, not from memory.** Every leg after the first buy is sized from the
 * observed holding, so a partial fill or a manual intervention is absorbed rather than compounded. For
 * the same reason no leg reports a fill: what actually landed is whatever the next observation shows.
 */
class CarryExecutor(
    private val gateway: CarryVenueGateway,
    private val positionUsd: Double,
) {
    fun execute(
        decision: CarryDecision,
        holding: CarryVenueHolding,
    ): CarryLegResult {
        val asset = decision.asset
        val action = decision.action
        return when (action) {
            CarryAction.NONE -> skipped(asset, action, "nothing to do")
            CarryAction.OPEN_AWAIT_COLLATERAL ->
                skipped(asset, action, "waiting for the transfer to post, deliberately idle")

            CarryAction.OPEN_BUY_SPOT -> buy(asset, action)
            CarryAction.OPEN_TRANSFER_IN -> transferIn(asset, action, holding)
            CarryAction.OPEN_SHORT_PERP -> short(asset, action, holding)
            CarryAction.CLOSE_PERP -> closeHedge(asset, action, holding)
            CarryAction.CLOSE_TRANSFER_OUT -> transferOut(asset, action, holding)
            CarryAction.CLOSE_SELL_SPOT, CarryAction.ABORT_ENTRY -> sell(asset, action, holding)
        }
    }

    private fun buy(
        asset: String,
        action: CarryAction,
    ): CarryLegResult =
        attempt(asset, action, "bought %.2f USD".format(positionUsd), requested = null) {
            gateway.buySpot(asset, positionUsd)
        }

    private fun transferIn(
        asset: String,
        action: CarryAction,
        holding: CarryVenueHolding,
    ): CarryLegResult =
        movable(holding)?.let { units ->
            attempt(asset, action, "moved to collateral", requested = units) {
                gateway.transferToPerp(asset, units)
            }
        } ?: skipped(asset, action, "no free spot units to move")

    /**
     * Sized from **posted collateral**, never from the spot balance. Shorting against coins that have not
     * arrived in the derivatives portfolio is an unhedged short, which is the one outcome this strategy
     * must never produce.
     */
    private fun short(
        asset: String,
        action: CarryAction,
        holding: CarryVenueHolding,
    ): CarryLegResult =
        holding.collateralUnits.takeIf { it > 0.0 }?.let { units ->
            attempt(asset, action, "shorted against collateral", requested = units) {
                gateway.shortPerp(asset, units)
            }
        } ?: skipped(asset, action, "no collateral posted to short against")

    private fun closeHedge(
        asset: String,
        action: CarryAction,
        holding: CarryVenueHolding,
    ): CarryLegResult =
        holding.shortUnits.takeIf { it > 0.0 }?.let { units ->
            attempt(asset, action, "hedge closed", requested = units) { gateway.closePerp(asset) }
        } ?: skipped(asset, action, "no short open")

    private fun transferOut(
        asset: String,
        action: CarryAction,
        holding: CarryVenueHolding,
    ): CarryLegResult =
        holding.collateralUnits.takeIf { it > 0.0 }?.let { units ->
            attempt(asset, action, "moved out of collateral", requested = units) {
                gateway.transferToSpot(asset, units)
            }
        } ?: skipped(asset, action, "no collateral to move out")

    private fun sell(
        asset: String,
        action: CarryAction,
        holding: CarryVenueHolding,
    ): CarryLegResult =
        movable(holding)?.let { units ->
            attempt(asset, action, "sold", requested = units) { gateway.sellSpot(asset, units) }
        } ?: skipped(asset, action, "no free spot units to sell")

    /**
     * Units that can actually be sold or moved right now.
     *
     * Held units are committed to an open order or an in-flight transfer. Sizing against the gross
     * balance would submit an order the venue rejects for insufficient funds, and that rejection reads
     * in the log like a venue problem rather than an accounting one.
     */
    private fun movable(holding: CarryVenueHolding): Double? = (holding.spotUnits - holding.heldUnits).takeIf { it > 0.0 }

    private fun attempt(
        asset: String,
        action: CarryAction,
        success: String,
        requested: Double?,
        leg: () -> Unit,
    ): CarryLegResult =
        runCatching(leg).fold(
            onSuccess = {
                CarryLegResult(asset, action, performed = true, detail = success, units = requested)
                    .also { BotLogger.info("$PREFIX ${it.describe()}") }
            },
            onFailure = { failure ->
                // Logged at error and returned as data. The next cycle re-observes the venue and decides
                // again from what is actually there, which is the same path a cold start takes.
                CarryLegResult(
                    asset,
                    action,
                    performed = false,
                    detail = failure.message ?: failure::class.simpleName.orEmpty(),
                )
                    .also { BotLogger.error("$PREFIX ${it.describe()}") }
            },
        )

    private fun skipped(
        asset: String,
        action: CarryAction,
        why: String,
    ): CarryLegResult =
        CarryLegResult(asset, action, performed = true, detail = why)
            .also { BotLogger.info("$PREFIX $asset $action SKIP — $why") }

    private companion object {
        const val PREFIX = "CARRY_EXEC:"
    }
}
