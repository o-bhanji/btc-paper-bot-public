package com.banjii.bot.exchange.deribit

import com.banjii.bot.carry.execution.CarryVenueGateway
import com.banjii.bot.exchange.coinbase.CoinbaseCarrySpotLegs
import com.banjii.bot.exchange.coinbase.newClientOrderId

/**
 * A carry position spanning **two venues**, because after 2026-09-09 that is what it is.
 *
 * Coinbase confirmed on 2026-08-16: *"Funding stays on Coinbase. Only derivatives trading moves to the
 * new gateway."* So the spot leg and both portfolio transfers keep speaking REST to `api.coinbase.com`
 * exactly as they do today — they are [CoinbaseCarrySpotLegs], shared verbatim with the INTX gateway —
 * while the perp legs speak JSON-RPC to `drb.coinbase.com`.
 *
 * Four of six calls do not change at the cutover. That split is the whole reason [CarryVenueGateway]
 * exists: without it the executor would have to know which host each step belongs to, and the strategy
 * would be coupled to a migration it has no opinion about.
 *
 * **Untestable against the live venue until the cutover.** `drb.coinbase.com` answers `13004` for every
 * credential until 2026-09-09, so the perp legs here are exercised against fakes only. That is a stated
 * limitation of the plan, not an oversight.
 */
class DeribitCarryGateway(
    private val legs: CoinbaseCarrySpotLegs,
    private val perps: DeribitPerpetualClient,
) : CarryVenueGateway {
    override fun buySpot(
        asset: String,
        quoteUsd: Double,
    ) = legs.buySpot(asset, quoteUsd)

    override fun sellSpot(
        asset: String,
        units: Double,
    ) = legs.sellSpot(asset, units)

    override fun transferToPerp(
        asset: String,
        units: Double,
    ) = legs.transferToPerp(asset, units)

    override fun transferToSpot(
        asset: String,
        units: Double,
    ) = legs.transferToSpot(asset, units)

    /**
     * A market sell on the perp — the hedge leg.
     *
     * Market rather than limit because this leg exists to neutralise price, not to capture it. A resting
     * limit leaves the spot side unhedged for as long as it sits there, which is the exposure the whole
     * sequence is arranged to minimise.
     */
    override fun shortPerp(
        asset: String,
        units: Double,
    ) {
        perps.sellToOpen(perpetualInstrumentName(asset), units, label = newClientOrderId())
    }

    /** Venue-sized, so a funding settlement between a read and the order cannot leave a residual short. */
    override fun closePerp(asset: String) {
        perps.closePosition(perpetualInstrumentName(asset))
    }
}
