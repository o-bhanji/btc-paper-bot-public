package com.banjii.bot.exchange.deribit

import tools.jackson.databind.JsonNode

/** A perpetual the gateway lists, named in the new format: `{BASE}_USDC-PERPETUAL`. */
data class DeribitPerpetual(
    val instrumentName: String,
    val baseCurrency: String,
    /** Smallest price step. Needed before an order can be priced; unknown until the venue lists it. */
    val tickSize: Double?,
    /** Smallest order size. A short below this cannot be placed, so a position cannot be opened. */
    val minTradeAmount: Double?,
)

/** An open perp position. [size] is signed — negative is short, which is the only side carry uses. */
data class DeribitPosition(
    val instrumentName: String,
    val baseCurrency: String,
    val size: Double,
    val markPrice: Double?,
) {
    val isShort: Boolean get() = size < 0.0

    /** Magnitude, for comparison against a spot holding that has no sign. */
    val units: Double get() = kotlin.math.abs(size)
}

/**
 * What the account looks like to the margin engine.
 *
 * [marginModel] is the field the whole carry strategy now waits on. Coinbase's migration guide says
 * `private/change_margin_model` replaces `POST /intx/multi_asset_collateral`, so this is where a coin's
 * eligibility as its own collateral becomes visible — or fails to.
 */
data class DeribitAccountSummary(
    val currency: String?,
    val equity: Double?,
    val availableFunds: Double?,
    val marginBalance: Double?,
    val marginModel: String?,
    /** The whole payload, because the fields that matter here are the ones not yet known to matter. */
    val raw: JsonNode,
)

/**
 * The perpetual half of the carry strategy, against the Deribit-powered gateway.
 *
 * **Nothing here has met a live venue.** Coinbase confirmed the gateway serves no traffic until
 * 2026-09-09, so method names and parameters come from the migration guide's endpoint mapping and the
 * response fields from Deribit's published schema. The field names are the least certain part and
 * should be checked first — [DeribitAccountSummary.raw] exists so that check needs no code change.
 *
 * Reads and orders live together because they are one conversation: a short is placed, then confirmed
 * by reading positions back. Splitting them would put the confirmation in a different object from the
 * thing it confirms.
 */
class DeribitPerpetualClient(
    private val rpc: DeribitJsonRpcClient,
) {
    /**
     * Every perpetual the venue lists.
     *
     * `kind=future` filtered to `settlement_period == "perpetual"`, because `kind=perpetual` is
     * rejected as an invalid enum — established against the live public endpoint, one of the few
     * things here that is verified.
     */
    fun perpetuals(currency: String = SETTLEMENT_CURRENCY): List<DeribitPerpetual> {
        val result = rpc.public("public/get_instruments", mapOf("currency" to currency, "kind" to "future"))
        return result.filter { it.text("settlement_period") == "perpetual" }
            .mapNotNull { node ->
                val name = node.text("instrument_name") ?: return@mapNotNull null
                DeribitPerpetual(
                    instrumentName = name,
                    baseCurrency = node.text("base_currency") ?: name.substringBefore(BASE_SEPARATOR),
                    tickSize = node.decimal("tick_size"),
                    minTradeAmount = node.decimal("min_trade_amount"),
                )
            }
    }

    /**
     * Open positions, keyed by base asset.
     *
     * Keyed by base rather than instrument name so callers compare against a spot holding without
     * knowing the venue's naming. An unparseable entry is dropped rather than defaulted: a position
     * that cannot be read is not the same as no position, but treating it as absent drives the state
     * machine towards unwinding, which is the safe direction.
     */
    fun positions(currency: String = SETTLEMENT_CURRENCY): Map<String, DeribitPosition> =
        rpc.private("private/get_positions", mapOf("currency" to currency, "kind" to "future"))
            .mapNotNull { node ->
                val name = node.text("instrument_name") ?: return@mapNotNull null
                val size = node.decimal("size") ?: return@mapNotNull null
                val base = node.text("base_currency") ?: name.substringBefore(BASE_SEPARATOR)
                base to
                    DeribitPosition(
                        instrumentName = name,
                        baseCurrency = base,
                        size = size,
                        markPrice = node.decimal("mark_price"),
                    )
            }.toMap()

    /** The margin engine's view of the account — including, crucially, the margin model. */
    fun accountSummary(currency: String = SETTLEMENT_CURRENCY): DeribitAccountSummary {
        val result = rpc.private("private/get_account_summary", mapOf("currency" to currency))
        return DeribitAccountSummary(
            currency = result.text("currency"),
            equity = result.decimal("equity"),
            availableFunds = result.decimal("available_funds"),
            marginBalance = result.decimal("margin_balance"),
            marginModel = result.text("margin_model"),
            raw = result,
        )
    }

    /**
     * Opens the hedge: a market sell of [amount] base units.
     *
     * Market rather than limit because the leg exists to neutralise price, not to capture it, and an
     * unfilled limit leaves the spot side unhedged for as long as it rests. `amount` is in base coin
     * units, matching the spot holding it offsets.
     *
     * Returns the venue's order id. `label` carries the client id but the guide warns it is not
     * guaranteed unique, so it must not be used as an idempotency key.
     */
    fun sellToOpen(
        instrumentName: String,
        amount: Double,
        label: String,
    ): String? =
        rpc.private(
            "private/sell",
            mapOf("instrument_name" to instrumentName, "amount" to amount, "type" to "market", "label" to label),
        ).let { it["order"].text("order_id") }

    /**
     * Closes the hedge, letting the venue size it.
     *
     * `private/close_position` rather than a matching buy, so the venue closes exactly what is open.
     * Computing the size ourselves means reading it, then racing a funding settlement or a partial
     * fill between the read and the order — and a close that misses by a fraction leaves a residual
     * short against no spot.
     */
    fun closePosition(instrumentName: String): String? =
        rpc.private(
            "private/close_position",
            mapOf("instrument_name" to instrumentName, "type" to "market"),
        ).let { it["order"].text("order_id") }

    private companion object {
        const val SETTLEMENT_CURRENCY = "USDC"
        const val BASE_SEPARATOR = "_"
    }
}

/** `AERO` becomes `AERO_USDC-PERPETUAL`. Replaces the retiring `AERO-PERP-INTX`. */
fun perpetualInstrumentName(baseAsset: String): String = "${baseAsset}_USDC-PERPETUAL"
