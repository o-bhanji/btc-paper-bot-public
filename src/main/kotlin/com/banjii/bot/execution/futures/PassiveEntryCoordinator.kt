package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseAttachedTriggerBracketGtc
import com.banjii.bot.exchange.coinbase.CoinbaseBestQuote
import com.banjii.bot.exchange.coinbase.CoinbaseCreateLimitOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderResult
import com.banjii.bot.exchange.coinbase.CoinbaseGetOrderResult
import com.banjii.bot.exchange.coinbase.CoinbaseOpenOrderSummary
import com.banjii.bot.exchange.coinbase.CoinbaseProductRules
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import com.banjii.bot.persistence.OrderIntentRepository
import java.time.Instant

/**
 * Owns everything about an entry that waits on the book.
 *
 * Split out of the execution service rather than added to it, because the two halves answer
 * unrelated questions. The service decides *whether and what* to trade; this decides only *how the
 * order is submitted and what happened to it afterwards*. Passive entry also has a lifetime the
 * service does not — it spans invocations — and mixing that into a method that assumes submission and
 * outcome are the same event is how the six-entries bug gets written.
 *
 * Entirely inert while `waitMinutes` is 0, which is how every deployed Lambda is configured.
 */
internal class PassiveEntryCoordinator(
    private val dependencies: Dependencies,
) {
    data class Dependencies(
        val productId: String,
        /** Minutes to rest an entry. 0 disables every path in this class. */
        val waitMinutes: Long,
        val orderIntentRepository: OrderIntentRepository?,
        val bestQuoteProvider: (String) -> CoinbaseBestQuote?,
        val productRulesProvider: (String) -> CoinbaseProductRules?,
        val openOrdersProvider: (String) -> List<CoinbaseOpenOrderSummary>,
        val orderLookup: (String) -> CoinbaseGetOrderResult?,
        val limitOrderSubmitter: (CoinbaseCreateLimitOrderRequest) -> CoinbaseCreateOrderResult,
        /**
         * Records what a filled entry actually cost, given the resolved intent and its venue order
         * id.
         *
         * Needed because a passive entry never passes through the market path's capture call, and
         * the deferred-capture retry only looks at `SUBMITTED` intents — a resting entry goes
         * `RESTING` to `FILLED` and is invisible to it. Without this hook the experiment cannot
         * measure the one number it exists to measure.
         */
        val captureRealCost: (OrderIntent, String) -> Unit = { _, _ -> },
        /**
         * Tells the position guardian a position now exists, and where its stop is.
         *
         * The guardian is a separate Lambda holding no memory of what the bot decided; this write is
         * the only way it learns either fact. A market entry performs it inline because submission
         * and fill are one event, so the passive path is the only place a position can come into
         * existence without it — which is exactly what happened on the first live passive fill: the
         * guardian watched a protected position for 22 minutes reporting `currentStop=null`, and
         * never tightened the stop, because it could not see one.
         */
        val recordGuardianHandoff: (GuardianHandoff) -> Unit = { },
        val clock: () -> Instant = Instant::now,
    )

    /** Everything the guardian needs to adopt and protect a freshly filled entry. */
    data class GuardianHandoff(
        val intent: OrderIntent,
        val orderId: String,
        val entryPrice: Double,
        val quantity: Double,
        val stopPrice: Double,
    )

    val enabled: Boolean get() = dependencies.waitMinutes > 0

    /**
     * Resolves any previously resting entry and reports whether one is still working.
     *
     * Returns `true` when the caller must not submit a new entry. Errors resolve to `true` for the
     * same reason the resolver blocks on uncertainty: a wrongly skipped entry costs approximately
     * nothing at this system's measured edge, while a forgotten resting order multiplies position
     * size by the number of invocations its timeout spans.
     */
    fun blocksNewEntry(symbol: String): Boolean {
        if (!enabled) return false

        val openOrders =
            runCatching { dependencies.openOrdersProvider(dependencies.productId) }
                .getOrElse { failure ->
                    BotLogger.error(
                        "PASSIVE_ENTRY blocked: could not read open orders for $symbol " +
                            "(${failure.message ?: failure::class.simpleName}). Refusing to enter.",
                    )
                    return true
                }

        // Venue first, and independent of anything we persisted. A `limit_limit_gtd` open order on
        // this product can only be a passive entry — stops are `stop_limit_stop_limit_gtc` and
        // brackets are `trigger_bracket_gtc` — so its presence is proof an entry is working, even if
        // the intent that created it was never written. That makes the block survive a persistence
        // failure, which is the one way an order could otherwise go live and be forgotten.
        val restingOnVenue = openOrders.filter { it.orderConfigurationType == RESTING_ENTRY_CONFIGURATION }
        if (restingOnVenue.isNotEmpty()) {
            BotLogger.info(
                "PASSIVE_ENTRY resting: symbol=$symbol, orderIds=${restingOnVenue.joinToString { it.orderId }}. " +
                    "No new entry this cycle.",
            )
            return true
        }

        val repository = dependencies.orderIntentRepository ?: return false
        val outcome =
            runCatching {
                PendingEntryResolver.resolve(
                    intents = repository.findAll(symbol),
                    openOrders = openOrders,
                    fetchOrder = dependencies.orderLookup,
                )
            }.getOrElse { failure ->
                BotLogger.error(
                    "PASSIVE_ENTRY blocked: could not establish pending-entry state for $symbol " +
                        "(${failure.message ?: failure::class.simpleName}). Refusing to enter.",
                )
                return true
            }

        return when (outcome) {
            is PendingEntryResolver.Outcome.None -> false

            is PendingEntryResolver.Outcome.StillResting -> {
                BotLogger.info(
                    "PASSIVE_ENTRY resting: symbol=$symbol, orderId=${outcome.orderId}, " +
                        "expiresAt=${outcome.intent.restingExpiresAt ?: "unknown"}, reason=${outcome.reason}. " +
                        "No new entry this cycle.",
                )
                true
            }

            is PendingEntryResolver.Outcome.Resolved -> {
                persistResolution(repository, outcome)
                false
            }
        }
    }

    private fun persistResolution(
        repository: OrderIntentRepository,
        outcome: PendingEntryResolver.Outcome.Resolved,
    ) {
        BotLogger.info(
            "PASSIVE_ENTRY resolved: symbol=${outcome.intent.symbol}, orderId=${outcome.orderId}, " +
                "status=${outcome.status.name}, reason=${outcome.reason}",
        )
        val resolved =
            outcome.intent.copy(
                status = outcome.status,
                // The order id stays in the reason as well as in venueOrderId, because the deferred
                // real-cost retry finds orders by parsing this field.
                statusReason =
                    "Resting entry ${outcome.status.name.lowercase()}: ${outcome.reason}. " +
                        "orderId=${outcome.orderId}",
                updatedAt = dependencies.clock().toString(),
            )
        if (outcome.status == OrderIntentStatus.FILLED || outcome.status == OrderIntentStatus.PARTIALLY_FILLED) {
            // A passive fill never passes through the market path's capture call, and it is the only
            // place the maker fee can be observed. Capture before persisting: if the write below
            // fails, the cost row is still what the experiment is judged on.
            runCatching { dependencies.captureRealCost(resolved, outcome.orderId) }
                .onFailure {
                    BotLogger.error(
                        "PASSIVE_ENTRY: failed to capture real cost for ${outcome.orderId} " +
                            "(${it.message}). The fill is unpriced and the fee comparison will be short one entry.",
                    )
                }
            handOffToGuardian(resolved, outcome)
        }
        runCatching {
            repository.save(resolved)
        }.onFailure {
            // The venue already ended the order, so exposure is unaffected; the cost is a stale
            // RESTING row that will block entries until the next successful resolution.
            BotLogger.error("PASSIVE_ENTRY: failed to persist resolution for ${outcome.orderId}: ${it.message}")
        }
    }

    /**
     * Hands a filled entry to the position guardian, or explains why it could not.
     *
     * Every field is required, and an incomplete handoff is refused rather than approximated.
     * Guessing the entry price or the stop would be worse than the gap it replaces: the guardian
     * trails a stop *relative to the entry*, so a plausible-looking wrong number moves a real stop
     * to the wrong price, while a missing one only leaves the venue's own bracket in charge — which
     * is the behaviour that has protected every passive fill to date.
     */
    private fun handOffToGuardian(
        resolved: OrderIntent,
        outcome: PendingEntryResolver.Outcome.Resolved,
    ) {
        val entryPrice = outcome.fillPrice
        val quantity = outcome.filledQuantity
        val stopPrice = resolved.attachedStopPrice
        if (entryPrice == null || quantity == null || stopPrice == null) {
            BotLogger.error(
                "PASSIVE_ENTRY: no guardian handoff for ${outcome.orderId} — " +
                    "entryPrice=${entryPrice ?: "unknown"}, quantity=${quantity ?: "unknown"}, " +
                    "stop=${stopPrice ?: "unknown"}. The venue's attached stop still protects the " +
                    "position, but the guardian will not trail it.",
            )
            return
        }
        runCatching {
            dependencies.recordGuardianHandoff(
                GuardianHandoff(
                    intent = resolved,
                    orderId = outcome.orderId,
                    entryPrice = entryPrice,
                    quantity = quantity,
                    stopPrice = stopPrice,
                ),
            )
        }.onFailure {
            // Same reasoning as the cost capture above: the position exists either way, and the
            // venue's bracket is already protecting it. Losing the trailing is not worth losing the
            // intent write that stops the next cycle re-entering.
            BotLogger.error(
                "PASSIVE_ENTRY: failed to hand ${outcome.orderId} to the position guardian " +
                    "(${it.message}). The position is protected by its attached stop but will not be trailed.",
            )
        }
    }

    /**
     * Submits the entry as a resting limit order, or returns null when it cannot be rested.
     *
     * A null return is an instruction to fall back to the market order, not an error: that is
     * production behaviour today, so the fallback is always the safe branch.
     */
    fun submitRestingEntry(
        intent: OrderIntent,
        clientOrderId: String,
        side: OrderSide,
        baseSize: String,
        leverage: String,
        attachedTriggerBracketGtc: CoinbaseAttachedTriggerBracketGtc?,
    ): CoinbaseCreateOrderResult? {
        if (!enabled) return null

        val decision =
            PassiveEntryOrderPlanner.plan(
                clientOrderId = clientOrderId,
                productId = dependencies.productId,
                side = side,
                baseSize = baseSize,
                leverage = leverage,
                quote = runCatching { dependencies.bestQuoteProvider(dependencies.productId) }.getOrNull(),
                productRules = runCatching { dependencies.productRulesProvider(dependencies.productId) }.getOrNull(),
                waitMinutes = dependencies.waitMinutes,
                attachedTriggerBracketGtc = attachedTriggerBracketGtc,
                now = dependencies.clock(),
            )

        val plan = decision.plan
        if (plan == null) {
            BotLogger.info(
                "PASSIVE_ENTRY fallback: symbol=${intent.symbol} resting refused " +
                    "(${decision.refusal?.name ?: "UNKNOWN"}); submitting a market order instead.",
            )
            return null
        }

        BotLogger.info(
            "PASSIVE_ENTRY submit: symbol=${intent.symbol}, side=${side.name}, size=$baseSize, " +
                "limit=${plan.request.limitPrice}, expiresAt=${plan.expiresAt}, " +
                "attachedStop=${attachedTriggerBracketGtc?.stopTriggerPrice ?: "none"}",
        )
        val result = runCatching { dependencies.limitOrderSubmitter(plan.request) }.getOrNull()
        if (result == null || !result.success) {
            val reason = result?.errorMessage ?: "no response"
            val category = CoinbaseExecutionFailureClassifier.category(CoinbaseExecutionFailureClassifier.classify(reason))
            // A post-only rejection means the market moved and the order would have crossed. That is
            // the mechanism working, so the cycle is skipped rather than escalated to a market order
            // — crossing is exactly what the rejection prevented.
            BotLogger.info("PASSIVE_ENTRY rejected: symbol=${intent.symbol}, category=$category, reason=$reason")
            return result ?: CoinbaseCreateOrderResult(success = false, orderId = null, errorMessage = reason)
        }

        persistResting(
            intent = intent,
            orderId = result.orderId,
            expiresAt = plan.expiresAt,
            attachedStopPrice = attachedTriggerBracketGtc?.stopTriggerPrice?.toDoubleOrNull(),
        )
        return result
    }

    /**
     * Records the order as resting, so later cycles can attribute it and report how it ended.
     *
     * A failed write does not leave the bot exposed to a duplicate entry — [blocksNewEntry] reads the
     * venue's open orders first and blocks on the order itself, not on this row. What is lost is
     * attribution: the fill would arrive without a decision behind it, and the fill rate the
     * experiment measures would be short one observation.
     */
    private fun persistResting(
        intent: OrderIntent,
        orderId: String?,
        expiresAt: Instant,
        attachedStopPrice: Double?,
    ) {
        val repository = dependencies.orderIntentRepository ?: return
        val now = dependencies.clock().toString()
        runCatching {
            repository.save(
                intent.copy(
                    status = OrderIntentStatus.RESTING,
                    statusReason = "Resting on Coinbase INTX PERP until $expiresAt. orderId=${orderId ?: "unknown"}",
                    updatedAt = now,
                    venueOrderId = orderId,
                    restingExpiresAt = expiresAt.toString(),
                    // Carried so the fill, which happens in a later invocation, can hand the guardian
                    // the stop the venue is actually holding. See OrderIntent.attachedStopPrice.
                    attachedStopPrice = attachedStopPrice?.takeIf { it > 0.0 },
                ),
            )
        }.onFailure {
            BotLogger.error(
                "PASSIVE_ENTRY: failed to record resting order ${orderId ?: "unknown"} for ${intent.symbol} " +
                    "(${it.message}). The order is live and untracked; it will expire at $expiresAt.",
            )
        }
    }

    private companion object {
        /**
         * The venue's name for a good-till-date limit order. Nothing else this system submits uses
         * it — stops are `stop_limit_stop_limit_gtc`, brackets are `trigger_bracket_gtc`, and every
         * other entry is `market_market_ioc` — so an open order of this shape is unambiguously a
         * passive entry of ours.
         */
        const val RESTING_ENTRY_CONFIGURATION = "limit_limit_gtd"
    }
}
