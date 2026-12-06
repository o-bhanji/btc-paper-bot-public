package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderResult
import com.banjii.bot.exchange.coinbase.CoinbaseCreateStopOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseOrderExecutionClient
import com.banjii.bot.exchange.coinbase.CoinbaseProductRules
import com.banjii.bot.execution.futures.ports.CoinbaseIntxOrderSubmissionPort
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.portfolio.PaperTradeResult
import java.math.BigDecimal
import java.time.Instant
import kotlin.math.min

internal data class CoinbaseIntxProtectiveStopCoordinatorDependencies(
    val productId: String,
    val orderSubmitEnabled: Boolean,
    val orderExecutionClient: CoinbaseOrderExecutionClient?,
    val orderIntentRepository: OrderIntentRepository?,
    val realExecutionCostCaptureService: CoinbaseIntxRealExecutionCostCaptureService,
    val snapshotProvider: () -> FuturesLiveExecutionService.AccountSnapshot,
    val snapshotAvailable: () -> Boolean,
    val productRulesProvider: () -> CoinbaseProductRules?,
    val orderSubmissionPort: CoinbaseIntxOrderSubmissionPort?,
)

internal class CoinbaseIntxProtectiveStopCoordinator(
    private val dependencies: CoinbaseIntxProtectiveStopCoordinatorDependencies,
) {
    private val protectiveStopManager =
        CoinbaseIntxProtectiveStopManager(
            productId = dependencies.productId,
            orderExecutionClient = dependencies.orderExecutionClient,
            orderSubmissionPort = dependencies.orderSubmissionPort,
        )
    private val protectiveStopPlanner =
        CoinbaseIntxProtectiveStopPlanner(
            stopLimitOffsetPercent = STOP_LIMIT_OFFSET_PERCENT,
            percentBase = PERCENT_BASE,
            defaultQuoteIncrement = DEFAULT_INTX_QUOTE_INCREMENT,
        )

    fun submitProtectiveStop(request: FuturesLiveExecutionService.Request): PaperTradeResult {
        val preparedStop = prepareProtectiveStop(request) ?: return PaperTradeResult(portfolio = request.portfolio)
        val plannedStop = preparedStop.plannedStop
        val now = Instant.now().toString()
        val createdIntent = buildProtectiveStopIntent(request, plannedStop, now)

        if (!request.replaceProtectiveStopBeforeSubmit) {
            when (tryEditExistingAttachedProtectiveStop(createdIntent, preparedStop)) {
                AttachedProtectiveStopEditOutcome.EDITED ->
                    return PaperTradeResult(portfolio = request.portfolio, futuresProtectiveStopUpdated = true)
                AttachedProtectiveStopEditOutcome.FAILED ->
                    return PaperTradeResult(portfolio = request.portfolio, futuresProtectiveStopUpdated = false)
                AttachedProtectiveStopEditOutcome.NOT_FOUND -> Unit
            }
        }

        if (!protectiveStopManager.cancelExistingProtectiveStops(side = plannedStop.side)) {
            return PaperTradeResult(portfolio = request.portfolio)
        }

        dependencies.orderIntentRepository?.save(createdIntent)

        val result =
            submitPreparedProtectiveStop(
                createdIntent = createdIntent,
                plannedStop = plannedStop,
                preparedStop = preparedStop,
            )
        persistProtectiveStopResult(
            intent = createdIntent,
            result = result,
            request = request,
            plannedStop = plannedStop,
        )
        return PaperTradeResult(portfolio = request.portfolio, futuresProtectiveStopUpdated = result.success)
    }

    private fun tryEditExistingAttachedProtectiveStop(
        intent: OrderIntent,
        preparedStop: PreparedProtectiveStop,
    ): AttachedProtectiveStopEditOutcome {
        val plannedStop = preparedStop.plannedStop
        val result =
            protectiveStopManager.editExistingAttachedProtectiveStop(
                CoinbaseAttachedProtectiveStopEditRequest(
                    side = plannedStop.side,
                    stopPrice = plannedStop.normalizedStopPrice.stripTrailingZeros().toPlainString(),
                    plannedReplacementLimitPrice = plannedStop.normalizedLimitPrice.stripTrailingZeros().toPlainString(),
                    size = "%.8f".format(plannedStop.normalizedQuantity),
                    averageEntryPrice =
                        preparedStop.position.entryPrice
                            .takeIf { it > 0.0 }
                            ?.let { "%.2f".format(it) },
                ),
            ) ?: return AttachedProtectiveStopEditOutcome.NOT_FOUND
        if (!result.success) {
            dependencies.orderIntentRepository?.save(
                intent.copy(
                    status = OrderIntentStatus.FAILED,
                    statusReason = result.errorMessage ?: "UNKNOWN: protective stop edit failed",
                    updatedAt = Instant.now().toString(),
                ),
            )
            return AttachedProtectiveStopEditOutcome.FAILED
        }
        dependencies.orderIntentRepository?.save(
            intent.copy(
                status = OrderIntentStatus.SUBMITTED,
                statusReason = "Protective stop edited. orderId=${result.orderId ?: "unknown"}",
                updatedAt = Instant.now().toString(),
            ),
        )
        return AttachedProtectiveStopEditOutcome.EDITED
    }

    /**
     * The tightest protective stop resting at the venue for [side], or null if it cannot be read.
     *
     * Exists for the position guardian, which decides from its own memory of what it submitted and
     * replaces a stop by cancelling it. Null is deliberately indistinguishable from "none": the
     * caller treats it as unknown and proceeds as before, so a venue that cannot be reached never
     * suppresses a stop improvement.
     */
    fun liveProtectiveStopPrice(side: OrderSide): Double? =
        runCatching { protectiveStopManager.liveProtectiveStopPrice(side) }
            .onFailure {
                BotLogger.error(
                    "FUTURES_LIVE(COINBASE_PERP_INTX) could not read the venue's protective stop for " +
                        "side=${side.name} (${it.message}). Treating as unknown.",
                )
            }
            .getOrNull()

    fun reconcileMissingProtectiveStopIfNeeded(request: FuturesLiveExecutionService.Request) {
        if (!isMissingStopReconciliationEligible(request, dependencies)) return
        val snapshot = dependencies.snapshotProvider()
        val position = findTrackedPosition(snapshot, request.symbol, dependencies.productId)
        if (position == null || position.positionAmt == 0.0) return
        val stopSide = protectiveStopSide(position)
        if (protectiveStopManager.hasOpenProtectiveStop(side = stopSide)) return

        val reconciledStopTriggerPrice =
            protectiveStopPlanner.reconcileMissingStopTriggerPrice(
                position = position,
                latestPrice = request.latestPrice,
                stopLossPercent = request.stopLossPercent,
            ) ?: return
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX) missing protective stop detected; submitting reconciliation stop " +
                "for side=${stopSide.name} at ${"%.2f".format(reconciledStopTriggerPrice)}.",
        )
        submitProtectiveStop(
            request.copy(
                executionIntent = FuturesExecutionIntent.STOP_UPDATE,
                stopTriggerPrice = reconciledStopTriggerPrice,
            ),
        )
    }

    fun maybeSubmitInitialProtectiveStopAfterEntry(request: FuturesLiveExecutionService.Request) {
        if (!isInitialStopSyncEligible(request)) return
        if (!dependencies.snapshotAvailable()) {
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX) initial stop sync skipped: no snapshot source configured.",
            )
            return
        }
        val postTradeSnapshot = dependencies.snapshotProvider()
        val postTradePosition = findTrackedPosition(postTradeSnapshot, request.symbol, dependencies.productId)
        if (postTradePosition == null || postTradePosition.positionAmt == 0.0) {
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX) initial stop sync skipped: no post-trade position found.",
            )
            return
        }
        val initialStopPrice = computeInitialStopPrice(request, postTradePosition) ?: return
        val stopSyncResult =
            submitProtectiveStop(
                request.copy(
                    executionIntent = FuturesExecutionIntent.STOP_UPDATE,
                    stopTriggerPrice = initialStopPrice,
                ),
            )
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX) initial stop sync attempt finished: " +
                "signal=${request.signal.name}, stop=${"%.2f".format(initialStopPrice)}, " +
                "portfolio=${"%.2f".format(stopSyncResult.portfolio.portfolioValue)}",
        )
    }

    fun cleanupStaleProtectiveStopsAfterExecution(request: FuturesLiveExecutionService.Request) {
        if (!request.tpSlExchangeSyncEnabled || request.dryRunEnabled || !dependencies.orderSubmitEnabled) return
        val postTradeSnapshot = dependencies.snapshotProvider()
        val postTradePosition = findTrackedPosition(postTradeSnapshot, request.symbol, dependencies.productId)
        if (postTradePosition == null || postTradePosition.positionAmt == 0.0) {
            protectiveStopManager.cancelAllProtectiveStops()
            return
        }
        val activeStopSide = protectiveStopSide(postTradePosition)
        val staleSide = if (activeStopSide == OrderSide.SELL) OrderSide.BUY else OrderSide.SELL
        protectiveStopManager.cancelProtectiveStops(side = staleSide, abortOnFailure = false)
    }

    private data class PreparedProtectiveStop(
        val executionClient: CoinbaseOrderExecutionClient,
        val position: FuturesLiveExecutionService.PositionSnapshot,
        val plannedStop: CoinbaseIntxPlannedProtectiveStop,
    )

    private fun prepareProtectiveStop(request: FuturesLiveExecutionService.Request): PreparedProtectiveStop? {
        if (!request.tpSlExchangeSyncEnabled) {
            BotLogger.info("FUTURES_LIVE(COINBASE_PERP_INTX) stop update skipped: TP/SL exchange sync disabled.")
            return null
        }
        val stopTriggerPrice = request.stopTriggerPrice
        if (stopTriggerPrice == null || stopTriggerPrice <= 0.0) {
            BotLogger.info("FUTURES_LIVE(COINBASE_PERP_INTX) stop update skipped: missing stopTriggerPrice.")
            return null
        }
        if (isOrderSubmissionInactive(request, dependencies.orderSubmitEnabled)) {
            BotLogger.info("FUTURES_LIVE(COINBASE_PERP_INTX) stop update skipped: submit disabled or dry-run.")
            return null
        }
        val executionClient = dependencies.orderExecutionClient
        if (executionClient == null) {
            BotLogger.error("FUTURES_LIVE(COINBASE_PERP_INTX) stop update failed: no execution client configured.")
            return null
        }
        val position = findTrackedPosition(dependencies.snapshotProvider(), request.symbol, dependencies.productId)
        if (position == null || position.positionAmt == 0.0) {
            BotLogger.info("FUTURES_LIVE(COINBASE_PERP_INTX) stop update skipped: no open position.")
            return null
        }
        val productRules = dependencies.productRulesProvider()
        val plannedStop =
            protectiveStopPlanner.plan(
                position = position,
                stopTriggerPrice = stopTriggerPrice,
                latestPrice = request.latestPrice,
                productRules = productRules,
            )
        if (plannedStop == null) {
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX) stop update skipped: normalized base size is non-positive.",
            )
            return null
        }
        return PreparedProtectiveStop(
            executionClient = executionClient,
            position = position,
            plannedStop = plannedStop,
        )
    }

    private fun submitPreparedProtectiveStop(
        createdIntent: OrderIntent,
        plannedStop: CoinbaseIntxPlannedProtectiveStop,
        preparedStop: PreparedProtectiveStop,
    ): CoinbaseCreateOrderResult =
        submitStopOrderWithRetry(
            request =
                CoinbaseCreateStopOrderRequest(
                    clientOrderId = createdIntent.intentId.takeLast(MAX_CLIENT_ORDER_ID_LENGTH),
                    productId = dependencies.productId,
                    side = plannedStop.side.name,
                    baseSize = "%.8f".format(plannedStop.normalizedQuantity),
                    stopPrice = plannedStop.normalizedStopPrice.stripTrailingZeros().toPlainString(),
                    limitPrice = plannedStop.normalizedLimitPrice.stripTrailingZeros().toPlainString(),
                    stopDirection = plannedStop.stopDirection,
                    leverage = "%.2f".format(preparedStop.position.leverage.toDouble().coerceAtLeast(MIN_LEVERAGE)),
                ),
            orderExecutionClient = preparedStop.executionClient,
        )

    private fun persistProtectiveStopResult(
        intent: OrderIntent,
        result: CoinbaseCreateOrderResult,
        request: FuturesLiveExecutionService.Request,
        plannedStop: CoinbaseIntxPlannedProtectiveStop,
    ) {
        if (!result.success) {
            dependencies.orderIntentRepository?.save(
                intent.copy(
                    status = OrderIntentStatus.FAILED,
                    statusReason = result.errorMessage ?: "UNKNOWN: protective stop submission failed",
                    updatedAt = Instant.now().toString(),
                ),
            )
            BotLogger.error(
                "FUTURES_LIVE(COINBASE_PERP_INTX): protective stop rejected: ${result.errorMessage ?: "unknown"}",
            )
            return
        }
        dependencies.orderIntentRepository?.save(
            intent.copy(
                status = OrderIntentStatus.SUBMITTED,
                statusReason = "Protective stop submitted. orderId=${result.orderId ?: "unknown"}",
                updatedAt = Instant.now().toString(),
            ),
        )
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX): protective stop submitted orderId=${result.orderId ?: "unknown"}, " +
                "stop=${plannedStop.normalizedStopPrice.stripTrailingZeros().toPlainString()}, " +
                "limit=${plannedStop.normalizedLimitPrice.stripTrailingZeros().toPlainString()}",
        )
        dependencies.realExecutionCostCaptureService.capture(
            intent = intent,
            executionIntent = request.executionIntent,
            orderId = result.orderId,
        )
    }

    private fun buildProtectiveStopIntent(
        request: FuturesLiveExecutionService.Request,
        plannedStop: CoinbaseIntxPlannedProtectiveStop,
        now: String,
    ): OrderIntent =
        OrderIntent(
            intentId = "${request.symbol}#$now#${plannedStop.side.name}#${request.executionIntent.name}",
            sourceDecisionTimestamp = now,
            symbol = request.symbol,
            strategyVersion = "FUTURES_LIVE",
            experimentName = null,
            executionMode = ExecutionMode.FUTURES_LIVE,
            side = plannedStop.side,
            estimatedPrice = plannedStop.normalizedStopPrice.toDouble(),
            requestedTradeAllocationPercent = 100.0,
            estimatedNotionalEur = plannedStop.normalizedQuantity * plannedStop.normalizedStopPrice.toDouble(),
            estimatedQuantityBtc = plannedStop.normalizedQuantity,
            riskApproved = true,
            strategyReason = "INTX PERP protective stop update ${request.executionIntent.name}",
            riskReason = "Protective stop synchronization",
            status = OrderIntentStatus.CREATED,
            statusReason = "Ready for protective stop submission",
            createdAt = now,
            updatedAt = now,
        )

    private fun submitStopOrderWithRetry(
        request: CoinbaseCreateStopOrderRequest,
        orderExecutionClient: CoinbaseOrderExecutionClient,
    ): CoinbaseCreateOrderResult {
        var attempt = 1
        var lastResult: CoinbaseCreateOrderResult? = null
        while (attempt <= SUBMISSION_MAX_ATTEMPTS) {
            val result =
                dependencies.orderSubmissionPort?.createStopOrder(request)
                    ?: orderExecutionClient.createStopLimitOrder(request)
            if (result.success) return result
            lastResult = result
            val classifiedReason = CoinbaseExecutionFailureClassifier.classify(result.errorMessage)
            val retryable = CoinbaseExecutionFailureClassifier.isRetryable(classifiedReason)
            if (!retryable || attempt == SUBMISSION_MAX_ATTEMPTS) {
                return result.copy(errorMessage = classifiedReason)
            }
            val sleepMs = min(SUBMISSION_BASE_BACKOFF_MS * (1L shl (attempt - 1)), SUBMISSION_MAX_BACKOFF_MS)
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX) stop-submit retry scheduled: attempt=$attempt, " +
                    "reason=$classifiedReason, backoffMs=$sleepMs",
            )
            Thread.sleep(sleepMs)
            attempt++
        }
        return lastResult
            ?: CoinbaseCreateOrderResult(
                success = false,
                orderId = null,
                errorMessage = "UNKNOWN: Unknown stop submission failure",
            )
    }

    private fun isStopSyncDisabled(request: FuturesLiveExecutionService.Request): Boolean = !request.tpSlExchangeSyncEnabled
}

private enum class AttachedProtectiveStopEditOutcome {
    EDITED,
    FAILED,
    NOT_FOUND,
}

private fun isInitialStopSyncEligible(request: FuturesLiveExecutionService.Request): Boolean =
    request.executionIntent == FuturesExecutionIntent.NORMAL_ENTRY &&
        request.requireExchangeStopLoss &&
        request.tpSlExchangeSyncEnabled

private fun computeInitialStopPrice(
    request: FuturesLiveExecutionService.Request,
    position: FuturesLiveExecutionService.PositionSnapshot,
): Double? {
    if (request.stopLossPercent <= 0.0 || request.latestPrice <= 0.0) {
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX) initial stop sync skipped: invalid stop-loss inputs " +
                "(stopLossPercent=${request.stopLossPercent}, price=${request.latestPrice}).",
        )
        return null
    }
    val lossFraction = request.stopLossPercent / PERCENT_BASE
    return if (position.positionAmt > 0.0) {
        request.latestPrice * (1.0 - lossFraction)
    } else {
        request.latestPrice * (1.0 + lossFraction)
    }
}

private fun findTrackedPosition(
    snapshot: FuturesLiveExecutionService.AccountSnapshot,
    requestSymbol: String,
    productId: String,
): FuturesLiveExecutionService.PositionSnapshot? =
    snapshot.positions.firstOrNull { it.symbol.equals(productId, ignoreCase = true) }
        ?: snapshot.positions.firstOrNull { it.symbol.equals(requestSymbol, ignoreCase = true) }

private fun isMissingStopReconciliationEligible(
    request: FuturesLiveExecutionService.Request,
    dependencies: CoinbaseIntxProtectiveStopCoordinatorDependencies,
): Boolean =
    request.executionIntent == FuturesExecutionIntent.NORMAL_ENTRY &&
        request.tpSlExchangeSyncEnabled &&
        request.requireExchangeStopLoss &&
        request.stopLossPercent > 0.0 &&
        !isOrderSubmissionInactive(request, dependencies.orderSubmitEnabled) &&
        dependencies.orderExecutionClient != null

private fun isOrderSubmissionInactive(
    request: FuturesLiveExecutionService.Request,
    orderSubmitEnabled: Boolean,
): Boolean = !orderSubmitEnabled || request.dryRunEnabled

private fun protectiveStopSide(position: FuturesLiveExecutionService.PositionSnapshot): OrderSide =
    when {
        position.positionAmt > 0.0 -> OrderSide.SELL
        else -> OrderSide.BUY
    }

private const val PERCENT_BASE = 100.0
private const val MIN_LEVERAGE = 1.0
private const val SUBMISSION_MAX_ATTEMPTS = 3
private const val SUBMISSION_BASE_BACKOFF_MS = 500L
private const val SUBMISSION_MAX_BACKOFF_MS = 4_000L
private const val MAX_CLIENT_ORDER_ID_LENGTH = 36
private const val STOP_LIMIT_OFFSET_PERCENT = 0.10
private val DEFAULT_INTX_QUOTE_INCREMENT: BigDecimal = BigDecimal("0.1")
