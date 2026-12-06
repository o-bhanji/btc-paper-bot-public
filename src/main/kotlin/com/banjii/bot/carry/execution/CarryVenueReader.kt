package com.banjii.bot.carry.execution

import com.banjii.bot.carry.CarryPhase
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import tools.jackson.module.kotlin.jacksonObjectMapper

/** What one coin actually looks like at the venue right now, across both portfolios. */
data class CarryVenueHolding(
    val asset: String,
    /** Units in the spot portfolio, where a buy lands and a sale must happen. */
    val spotUnits: Double,
    /** Units inside INTX, counting as collateral for a short. */
    val collateralUnits: Double,
    /** Units held against transfer or open orders, and therefore not movable. */
    val heldUnits: Double,
    /** Perp units short. Positive means a hedge exists. */
    val shortUnits: Double,
)

/**
 * Reads the truth from Coinbase, every invocation, for every coin under management.
 *
 * The position state machine never trusts stored holdings — only stored *intent*. This is the other
 * half: what is actually there. A coin in INTX with no perp against it is unhedged whatever our
 * records claim, and only the venue can say so.
 *
 * Spot and INTX are separate portfolios with separate ledgers, so both are read and reported
 * separately. A coin sitting in the wrong one earns nothing and hedges nothing.
 *
 * **Two clients, because a Coinbase key binds to exactly one portfolio.** The Perpetuals key cannot see
 * the spot balance and the Primary key cannot see INTX, so a single-client reader would report one half
 * of every coin as zero — which reads identically to "sold" or "never bought" and would drive the state
 * machine into unwinding positions that are fine.
 */
class CarryVenueReader(
    private val spotClient: CoinbaseReadOnlyClient,
    private val intxClient: CoinbaseReadOnlyClient,
    private val portfolioUuid: String,
) {
    private val objectMapper = jacksonObjectMapper()

    /**
     * Reads that fail must never read as zero.
     *
     * An empty ledger on error turns "I could not see the venue" into "there is nothing there", and
     * those two drive opposite actions. The worst pairing is real: if the balance call succeeds and the
     * position call fails, every hedged coin reports collateral with no short, which the engine unwinds
     * — moving collateral out from under a live short. Throwing instead stands the whole cycle down,
     * which is the one response that is safe from every partial state, and [CarryRunner] already does
     * exactly that with the exception.
     */
    private fun <T> mustRead(
        what: String,
        read: () -> T,
    ): T =
        runCatching(read).getOrElse { failure ->
            throw IllegalStateException("$what unreadable: ${failure.message}", failure)
        }

    fun read(assets: Collection<String>): Map<String, CarryVenueHolding> {
        val spot = spotUnits()
        val collateral = collateralUnits()
        val shorts = shortUnits()
        return assets.associateWith { asset ->
            val posted = collateral[asset]
            CarryVenueHolding(
                asset = asset,
                spotUnits = spot[asset] ?: 0.0,
                collateralUnits = posted?.quantity ?: 0.0,
                heldUnits = posted?.held ?: 0.0,
                shortUnits = shorts[asset] ?: 0.0,
            )
        }
    }

    /**
     * Balances in the spot portfolio, read with the Primary key.
     *
     * INTX-platform accounts are dropped even though this key should not see any: if the scoping ever
     * changes, counting a coin twice would make an unhedged position look hedged. The INTX ledger is
     * read from its own endpoint rather than inferred from a platform label.
     */
    private fun spotUnits(): Map<String, Double> =
        mustRead("spot balances") { spotClient.listAccounts() }
            .filterNot { it.platform == INTX_PLATFORM }
            .mapNotNull { account ->
                val units = account.availableValue.toDoubleOrNull() ?: return@mapNotNull null
                account.currency to units
            }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, units) -> units.sum() }

    private class PostedCollateral(val quantity: Double, val held: Double)

    /**
     * INTX balances. `quantity` is units, which is what confirms a transfer landed — never a euro value.
     *
     * A response we cannot interpret is a failure, not an empty portfolio. Reading a real collateral
     * balance as zero makes a hedged position look flat, and the book would then drop the row for a
     * position that is very much open.
     */
    private fun collateralUnits(): Map<String, PostedCollateral> {
        val body = mustRead("INTX balances") { intxClient.fetchIntxBalancesRaw(portfolioUuid) }
        val portfolios =
            objectMapper.readTree(body)[PORTFOLIO_BALANCES]
                ?: error("INTX balances response has no $PORTFOLIO_BALANCES; venue schema changed")
        return portfolios.flatMap { portfolio -> portfolio[BALANCES]?.toList().orEmpty() }
            .map { balance ->
                val asset =
                    balance[ASSET]?.get(ASSET_NAME)?.asString()
                        ?: error("INTX balance entry has no $ASSET.$ASSET_NAME; venue schema changed")
                val quantity =
                    balance[QUANTITY]?.asString()?.toDoubleOrNull()
                        ?: error("INTX balance for $asset has no readable $QUANTITY")
                val hold = balance[HOLD]?.asString()?.toDoubleOrNull() ?: 0.0
                val transferHold = balance[TRANSFER_HOLD]?.asString()?.toDoubleOrNull() ?: 0.0
                asset to PostedCollateral(quantity, hold + transferHold)
            }.toMap()
    }

    /** Account-specific historical notes omitted from the public source. */
    private fun shortUnits(): Map<String, Double> {
        val body = mustRead("INTX positions") { intxClient.fetchIntxPositionsRaw(portfolioUuid) }
        val positions =
            objectMapper.readTree(body)[POSITIONS]
                ?: error("INTX positions response has no $POSITIONS; venue schema changed")
        return positions.map { position ->
            val symbol =
                SYMBOL_FIELDS.firstNotNullOfOrNull { position[it]?.asString() }
                    ?: error("INTX position has none of $SYMBOL_FIELDS; venue schema changed")
            val size =
                SIZE_FIELDS.firstNotNullOfOrNull { position[it]?.asString()?.toDoubleOrNull() }
                    ?: error("INTX position $symbol has none of $SIZE_FIELDS; venue schema changed")
            symbol.substringBefore(PERP_SEPARATOR) to size
        }.toMap()
    }

    private companion object {
        const val INTX_PLATFORM = "ACCOUNT_PLATFORM_INTX"
        const val PORTFOLIO_BALANCES = "portfolio_balances"
        const val BALANCES = "balances"
        const val ASSET = "asset"
        const val ASSET_NAME = "asset_name"
        const val QUANTITY = "quantity"
        const val HOLD = "hold"
        const val TRANSFER_HOLD = "transfer_hold"
        const val POSITIONS = "positions"
        const val PERP_SEPARATOR = "-"
        val SYMBOL_FIELDS = listOf("symbol", "instrument_id", "product_id")
        val SIZE_FIELDS = listOf("net_size", "size", "quantity", "position_size")
    }
}

/** Account-specific historical notes omitted from the public source. */
fun CarryVenueHolding.phase(
    dustUnits: Double,
    transferPending: Boolean = false,
): CarryPhase {
    val hasSpot = spotUnits > dustUnits
    val hasCollateral = collateralUnits > dustUnits
    val hasShort = shortUnits > dustUnits
    return when {
        hasCollateral && hasShort -> CarryPhase.HEDGED
        hasCollateral -> CarryPhase.COLLATERAL_POSTED
        hasSpot && transferPending -> CarryPhase.COLLATERAL_PENDING
        hasSpot -> CarryPhase.SPOT_HELD
        else -> CarryPhase.FLAT
    }
}
