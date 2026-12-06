package com.banjii.bot.carry.execution

/**
 * The six venue operations a carry position needs, and nothing else.
 *
 * The seam exists because the venue is changing underneath this strategy on 2026-09-09 and the
 * sequencing is not. Coinbase confirmed that spot trading and portfolio transfers stay on Coinbase and
 * only derivatives move to the Deribit gateway, so an implementation composes two hosts rather than
 * wrapping one — which is exactly the kind of detail [CarryExecutor] must not know about.
 *
 * **Implementations throw on failure; they do not return a status.** A venue call either did the thing
 * or it did not, and [CarryExecutor] is the single place that decides what a failure means. Threading a
 * result type through six methods would put that judgement in six places instead.
 *
 * Every method must be safe to retry after an ambiguous failure. The next cycle re-observes the venue
 * and re-derives the phase, so a call that succeeded but whose response was lost simply becomes a
 * no-op — it must not become a second position.
 *
 * **Nothing returns a fill.** Market IOC orders acknowledge with an order id and settle afterwards, so a
 * synchronous "units filled" would be a number the venue never promised. The filled quantity is read
 * from the balance on the next cycle, which is the same mechanism that absorbs partial fills and manual
 * intervention.
 */
interface CarryVenueGateway {
    /**
     * Buys [quoteUsd] worth of the coin on the spot venue.
     *
     * Quote-sized rather than base-sized: the strategy sizes in dollars and the venue's minimum order is
     * a dollar amount, so converting to units here would round twice against a price that has already
     * moved.
     */
    fun buySpot(
        asset: String,
        quoteUsd: Double,
    )

    /** Moves [units] from the spot portfolio into the derivatives portfolio, where they can margin. */
    fun transferToPerp(
        asset: String,
        units: Double,
    )

    /** Opens a short of [units] against posted collateral. */
    fun shortPerp(
        asset: String,
        units: Double,
    )

    /** Closes the whole perp position, reduce-only. The first step out, always. */
    fun closePerp(asset: String)

    /** Moves [units] back out of the derivatives portfolio once no short depends on them. */
    fun transferToSpot(
        asset: String,
        units: Double,
    )

    /** Sells [units] on the spot venue. */
    fun sellSpot(
        asset: String,
        units: Double,
    )
}
