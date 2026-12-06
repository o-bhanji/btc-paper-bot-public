package com.banjii.bot.exchange.coinbase

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

/**
 * The four carry legs that stay on Coinbase, before and after the 2026-09-09 cutover.
 *
 * Coinbase confirmed it: *"Funding stays on Coinbase. Only derivatives trading moves to the new
 * gateway."* Buying spot, selling spot and both portfolio transfers are therefore identical whichever
 * venue holds the perp, so they live here once and are composed by both gateway implementations rather
 * than written twice and drifting apart.
 *
 * ## Two clients, because a Coinbase key binds to exactly one portfolio
 *
 * **A transfer is submitted by the key that owns the source portfolio.** Moving coins *into* the
 * derivatives portfolio is an outbound move from spot, so the [spot] key signs it; moving them *back* is
 * an outbound move from derivatives, so the [perpetuals] key does. Signing both with one key is the
 * mistake this class exists to make impossible — it would open cleanly and then fail on the unwind, with
 * collateral posted that cannot be retrieved, which is the worst place to discover a permission error.
 *
 * Each portfolio UUID is likewise resolved from the key that owns it, rather than assuming either key can
 * enumerate the other's.
 *
 * Throws on rejection. The caller — [com.banjii.bot.carry.execution.CarryExecutor] — is the single place
 * that decides what a failure means.
 */
class CoinbaseCarrySpotLegs(
    /** The Primary key: buys, sells, and moves coins out of the spot portfolio. */
    private val spot: CoinbaseSpotClient,
    /** The Perpetuals key: moves coins back out of the derivatives portfolio. */
    private val perpetuals: CoinbaseSpotClient,
    private val quoteCurrency: String = USDC_QUOTE,
    /**
     * The spot product's trading rules, by product id.
     *
     * Only the sell needs them. A buy is quote-sized and the venue converts, but a sale names a
     * quantity, and a quantity finer than the product's increment is rejected outright.
     */
    private val spotRules: (String) -> CoinbaseProductRules? = { null },
) {
    private val spotUuid: String by lazy { resolve(spot, DEFAULT_TYPE, "spot") }
    private val derivativesUuid: String by lazy { resolve(perpetuals, INTX_TYPE, "derivatives") }

    /**
     * Quote-sized: the strategy sizes positions in money, and the venue's minimum order is a dollar
     * amount. Converting to units here would round against a price that has already moved.
     */
    fun buySpot(
        asset: String,
        quoteUsd: Double,
    ) {
        val result = spot.buy(productId(asset), quoteUsd.toPlainAmount(CASH_SCALE), newClientOrderId())
        check(result.success) { "spot buy of $asset rejected: ${result.errorMessage}" }
    }

    /** Account-specific historical notes omitted from the public source. */
    fun sellSpot(
        asset: String,
        units: Double,
    ) {
        val result = spot.sell(productId(asset), sellSize(asset, units), newClientOrderId())
        check(result.success) { "spot sell of $asset rejected: ${result.errorMessage}" }
    }

    /** Round sales down to the product increment. */
    private fun sellSize(
        asset: String,
        units: Double,
    ): String {
        val product = productId(asset)
        val increment =
            runCatching { spotRules(product) }.getOrNull()?.baseIncrement?.toBigDecimalOrNull()
                ?.takeIf { it > java.math.BigDecimal.ZERO }
                ?: return units.toPlainAmount(UNIT_SCALE)
        return java.math.BigDecimal.valueOf(units)
            .divide(increment, 0, java.math.RoundingMode.DOWN)
            .multiply(increment)
            .toPlainString()
    }

    /** Outbound from spot, so the Primary key signs it. */
    fun transferToPerp(
        asset: String,
        units: Double,
    ) = move(spot, asset, units, from = spotUuid, to = derivativesUuid)

    /** Outbound from derivatives, so the **Perpetuals** key signs it. */
    fun transferToSpot(
        asset: String,
        units: Double,
    ) = move(perpetuals, asset, units, from = derivativesUuid, to = spotUuid)

    private fun move(
        client: CoinbaseSpotClient,
        asset: String,
        units: Double,
        from: String,
        to: String,
    ) {
        val result =
            client.moveFunds(
                CoinbaseMoveFundsRequest(
                    units = units.toPlainAmount(UNIT_SCALE),
                    currency = asset,
                    sourcePortfolioUuid = from,
                    targetPortfolioUuid = to,
                ),
            )
        // Accepted, not settled. COLLATERAL_PENDING exists because the balance moves afterwards.
        check(result.accepted) { "transfer of $asset rejected: ${result.errorMessage}" }
    }

    /**
     * Resolved by portfolio **type**, never by name — names are user-editable and a renamed portfolio
     * would silently send a transfer to the wrong place.
     */
    private fun resolve(
        client: CoinbaseSpotClient,
        type: String,
        label: String,
    ): String =
        client.portfolios()
            .filterNot { it.deleted }
            .firstOrNull { it.type == type }
            ?.uuid
            ?: error("this key reports no $label portfolio; transfers cannot be addressed")

    private fun productId(asset: String) = "$asset-$quoteCurrency"

    private companion object {
        /** Account-specific historical notes omitted from the public source. */
        const val USDC_QUOTE = "USDC"
        const val INTX_TYPE = "INTX"
        const val DEFAULT_TYPE = "DEFAULT"

        /** Cash to cents; units to eight places, finer than any base increment in this universe. */
        const val CASH_SCALE = 2
        const val UNIT_SCALE = 8
    }
}

/**
 * Plain decimal, never scientific notation.
 *
 * `Double.toString` renders small quantities as `1.0E-4`, which these venues reject as a malformed
 * amount. Coins in this universe trade at fractions of a cent, so the exponent form is the common case
 * rather than an edge one.
 *
 * Rounded **down**, so a sell can never ask for more units than are held.
 */
internal fun Double.toPlainAmount(scale: Int): String =
    BigDecimal(this).setScale(scale, RoundingMode.DOWN).stripTrailingZeros().toPlainString()

/** Fresh per call. The venue uses it to reject a duplicate submission of the same intent. */
internal fun newClientOrderId(): String = UUID.randomUUID().toString()
