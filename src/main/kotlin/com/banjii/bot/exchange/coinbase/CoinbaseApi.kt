package com.banjii.bot.exchange.coinbase

object CoinbaseApi {
    const val BASE_URL = "https://api.coinbase.com"

    const val KEY_PERMISSIONS_PATH = "/api/v3/brokerage/key_permissions"
    const val BROKERAGE_ACCOUNTS_PATH = "/api/v3/brokerage/accounts"
    const val PRODUCTS_PATH = "/api/v3/brokerage/products"
    const val ORDERS_PATH = "/api/v3/brokerage/orders"
    const val EDIT_ORDER_PATH = "/api/v3/brokerage/orders/edit"
    const val HISTORICAL_ORDERS_PATH = "/api/v3/brokerage/orders/historical"
    const val HISTORICAL_ORDERS_BATCH_PATH = "/api/v3/brokerage/orders/historical/batch"
    const val CANCEL_ORDERS_PATH = "/api/v3/brokerage/orders/batch_cancel"

    /**
     * Closes a position without submitting an offsetting order.
     *
     * Distinct from a matching market buy, which against a position that has already gone flat opens a
     * **long**. Maps to `private/close_position` after the cutover.
     *
     * `size` is documented as optional — "the amount of contracts that should be closed" — but the
     * behaviour when it is **omitted is undocumented**. Asked directly, the reference page has no
     * sentence describing it, and the derivatives guide does not cover closing at all.
     *
     * We omit it, because computing the size ourselves races a funding settlement or a partial fill
     * between the read and the order, and a close that misses by a fraction leaves a residual short
     * against no spot.
     *
     * **Probed against the sandbox 2026-08-16:** a sizeless close is schema-valid — it returns 200 where
     * a malformed one (`"size": true`) returns 400 with a protobuf type error, so the validator is real
     * and the 200 is meaningful. That rules out an outright rejection. It proves nothing about the
     * semantics: sandbox responses are static fixtures describing an unrelated product, so no business
     * logic is exercised. Whether omitting `size` closes the whole position is settled by the first live
     * unwind, and until then a failure is loud — the leg reports it, the position stays CLOSING, and the
     * next cycle retries.
     */
    const val CLOSE_POSITION_PATH = "/api/v3/brokerage/orders/close_position"
    const val PUBLIC_MARKET_PRODUCTS_PATH = "/api/v3/brokerage/market/products"

    /**
     * The account's portfolios, and the endpoint that moves funds between them.
     *
     * These are **not** part of the INTX deprecation below. Coinbase's derivatives migration guide
     * keeps collateral funding on Coinbase itself — "use `GET /api/v3/brokerage/portfolios` and
     * `POST /api/v3/brokerage/portfolios/move_funds`" — while order flow moves to the Deribit gateway.
     * A transfer path built here therefore survives the cutover; one built on [INTX_ALLOCATE_PATH]
     * does not.
     */
    const val PORTFOLIOS_PATH = "/api/v3/brokerage/portfolios"
    const val MOVE_FUNDS_PATH = "/api/v3/brokerage/portfolios/move_funds"

    // Deprecated by Coinbase, retiring 2026-09-09, when derivatives move to a Deribit-powered
    // JSON-RPC gateway at https://drb.coinbase.com/api/v2. Do not build new paths on these.
    const val INTX_PORTFOLIO_PATH = "/api/v3/brokerage/intx/portfolio"
    const val INTX_POSITIONS_PATH = "/api/v3/brokerage/intx/positions"
    const val INTX_BALANCES_PATH = "/api/v3/brokerage/intx/balances"
    const val INTX_ALLOCATE_PATH = "/api/v3/brokerage/intx/allocate"

    /** Reports the account's current maker and taker fee rates for its volume tier. */
    const val TRANSACTION_SUMMARY_PATH = "/api/v3/brokerage/transaction_summary"

    /** Top of book. A resting order must be priced against the touch, not the last trade. */
    const val BEST_BID_ASK_PATH = "/api/v3/brokerage/best_bid_ask"
}
