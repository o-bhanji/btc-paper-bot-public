package com.banjii.bot.exchange.coinbase

import com.banjii.bot.carry.execution.CarryVenueGateway
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Carry legs against Coinbase INTX — the venue that exists **today**, and only until 2026-09-09.
 *
 * Deliberately short-lived; the migration has no parallel run or fallback.
 *
 * Only the two perp legs are INTX-specific. Spot and both transfers live in [CoinbaseCarrySpotLegs] and
 * are shared with [com.banjii.bot.exchange.deribit.DeribitCarryGateway] unchanged, because Coinbase
 * confirmed they do not move at the cutover.
 *
 * **Dies on 2026-09-09.** After that the INTX order path stops serving derivatives and every perp call
 * here fails. The position must be flat before then: the runner would stand down on the venue read and
 * hold a position it can neither see nor act on.
 */
class CoinbaseIntxCarryGateway(
    private val legs: CoinbaseCarrySpotLegs,
    private val orders: CoinbaseOrderExecutionClient,
    /**
     * The contract's trading rules, by perp product id.
     *
     * A seam rather than a client because the only thing the short leg needs is `base_increment`, and
     * the spot side of this gateway has no business holding a derivatives read client.
     */
    private val perpRules: (String) -> CoinbaseProductRules?,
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
     * The hedge: a market sell of [units] at **1x**.
     *
     * Leverage is 1 because the coin is collateralising its own short at matched notional — the position
     * is delta-neutral, not levered, and anything above 1 would size the short beyond the spot it
     * offsets. Market rather than limit because the leg exists to neutralise price, not to capture it: a
     * resting limit leaves the spot side unhedged for as long as it sits there.
     */
    override fun shortPerp(
        asset: String,
        units: Double,
    ) {
        val result =
            orders.createMarketOrder(
                CoinbaseCreateOrderRequest(
                    clientOrderId = newClientOrderId(),
                    productId = perpProductId(asset),
                    side = "SELL",
                    baseSize = contractSize(asset, units),
                    leverage = CARRY_LEVERAGE,
                ),
            )
        check(result.success) { "perp short of $asset rejected: ${result.errorMessage}" }
    }

    /**
     * The spot balance rounded **down** to a size the contract accepts.
     *
     * A perp can trade in whole increments even when the spot leg does not. The venue can report
     * `BASE_SIZE_TOO_SMALL` alongside a precision fault.
     *
     * **Down, never up.** Rounding up would short more than the spot it offsets, turning a hedged
     * position into a small naked short — the one exposure this strategy must not create. The remainder
     * stays unhedged instead, at most one increment, subject to the configured dust threshold.
     */
    private fun contractSize(
        asset: String,
        units: Double,
    ): String {
        val product = perpProductId(asset)
        val rules =
            runCatching { perpRules(product) }.getOrNull()
                ?: error("perp rules for $product unreadable; refusing to size a short by guesswork")
        val increment =
            rules.baseIncrement.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO }
                ?: error("perp rules for $product report no usable base_increment")
        val rounded =
            BigDecimal.valueOf(units)
                .divide(increment, 0, RoundingMode.DOWN)
                .multiply(increment)
        val minimum = rules.baseMinSize?.toBigDecimalOrNull() ?: BigDecimal.ZERO
        check(rounded > BigDecimal.ZERO && rounded >= minimum) {
            "$asset rounds to $rounded at increment $increment, below the $minimum minimum — too little " +
                "collateral to hedge at this contract's granularity"
        }
        return rounded.toPlainString()
    }

    /**
     * Closed through `close_position`, not an offsetting buy.
     *
     * A matching market buy against a position that has already gone flat opens a **long**, and computing
     * the size here races a funding settlement or a partial fill between the read and the order.
     *
     * **Unverified:** the API documents `size` as optional but not what omitting it does. If a sizeless
     * close is rejected, this leg fails as data, the position stays `CLOSING`, and the next cycle retries
     * — visible in the log rather than silent. The first live unwind settles it.
     */
    override fun closePerp(asset: String) {
        val result = orders.closePosition(perpProductId(asset), newClientOrderId())
        check(result.success) { "perp close of $asset rejected: ${result.errorMessage}" }
    }

    private companion object {
        /** `AERO` becomes `AERO-PERP-INTX`. Renamed to `AERO_USDC-PERPETUAL` after the cutover. */
        fun perpProductId(asset: String) = "$asset-PERP-INTX"

        const val CARRY_LEVERAGE = "1"
        const val PERP_UNIT_SCALE = 8
    }
}
