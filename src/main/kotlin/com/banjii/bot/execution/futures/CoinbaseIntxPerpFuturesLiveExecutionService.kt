package com.banjii.bot.execution.futures

import com.banjii.bot.config.FuturesMultiAssetExposureAllocatorConfig
import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderResult
import com.banjii.bot.exchange.coinbase.CoinbaseIntxAllocateRequest
import com.banjii.bot.exchange.coinbase.CoinbaseOrderExecutionClient
import com.banjii.bot.exchange.coinbase.CoinbaseProductRules
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.execution.futures.ports.CoinbaseIntxAllocationPort
import com.banjii.bot.execution.futures.ports.CoinbaseIntxMarketRulesPort
import com.banjii.bot.execution.futures.ports.CoinbaseIntxOrderSubmissionPort
import com.banjii.bot.execution.futures.ports.CoinbaseIntxSnapshotPort
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.FuturesExecutionApproval
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.persistence.PositionGuardianStateRepository
import com.banjii.bot.persistence.RealExecutionCostRepository
import com.banjii.bot.portfolio.PaperTradeResult
import java.time.Instant
import kotlin.math.min

class CoinbaseIntxPerpFuturesLiveExecutionService(
    private val readOnlyClient: CoinbaseReadOnlyClient,
    private val intxProductId: String = "BTC-PERP-INTX",
    private val orderSubmitEnabled: Boolean,
    private val orderExecutionClient: CoinbaseOrderExecutionClient? = null,
    private val orderIntentRepository: OrderIntentRepository? = null,
    private val realExecutionCostRepository: RealExecutionCostRepository? = null,
    private val realCostCaptureEnabled: Boolean = false,
    private val intxPortfolioUuid: String? = null,
    private val intxAllocateEnabled: Boolean = false,
    private val intxAllocateCurrency: String = "USD",
    private val marginLimitReachedProvider: (() -> Boolean)? = null,
    private val snapshotAdapter: CoinbaseIntxSnapshotAdapter = CoinbaseIntxSnapshotAdapter(),
    private val snapshotPort: CoinbaseIntxSnapshotPort? = null,
    private val marketRulesPort: CoinbaseIntxMarketRulesPort? = null,
    private val orderSubmissionPort: CoinbaseIntxOrderSubmissionPort? = null,
    private val allocationPort: CoinbaseIntxAllocationPort? = null,
    private val multiAssetExposureAllocatorConfig: FuturesMultiAssetExposureAllocatorConfig =
        FuturesMultiAssetExposureAllocatorConfig(),
    /**
     * Minutes to rest an entry order on the book instead of crossing the spread. `0`, the default,
     * keeps the `market_market_ioc` path every entry has used to date and disables every passive
     * code path in this class. From `FPE_WAIT`.
     */
    private val passiveEntryWaitMinutes: Long = 0,
    /**
     * Where a filled passive entry is handed to the position guardian.
     *
     * A market entry does this from `TrackTradeExecutor`, which knows the track. A resting entry
     * fills in a later invocation with no signal behind it, so that path never runs and the guardian
     * would otherwise adopt the position with no stop and never trail it. Null leaves the venue's
     * attached bracket as the only protection, which is the behaviour before this was wired.
     */
    private val positionGuardianStateRepository: PositionGuardianStateRepository? = null,
) : FuturesLiveExecutionService, PositionGuardianFlatCloseBackfillCapable, VenueProtectiveStopReadable {
    private val multiAssetExposureAllocator = MultiAssetExposureAllocator(multiAssetExposureAllocatorConfig)
    private val realExecutionCostCaptureService =
        CoinbaseIntxRealExecutionCostCaptureService(
            enabled = realCostCaptureEnabled,
            orderExecutionClient = orderExecutionClient,
            orderIntentRepository = orderIntentRepository,
            realExecutionCostRepository = realExecutionCostRepository,
        )
    private val realCostCoordinator =
        CoinbaseIntxRealCostCoordinator(
            enabled = realCostCaptureEnabled,
            captureService = realExecutionCostCaptureService,
            orderIntentRepository = orderIntentRepository,
            realExecutionCostRepository = realExecutionCostRepository,
        )
    private val attachedStopCloseBackfillService =
        orderExecutionClient?.let { executionClient ->
            CoinbaseIntxAttachedStopCloseBackfillService(
                productId = intxProductId,
                capture = { intent, executionIntent, orderId ->
                    realExecutionCostCaptureService.capture(
                        intent = intent,
                        executionIntent = executionIntent,
                        orderId = orderId,
                    )
                },
                realExecutionCostRepository = realExecutionCostRepository,
                filledOrdersProvider = executionClient::listFilledOrders,
            )
        }
    private val protectiveStopCoordinator =
        CoinbaseIntxProtectiveStopCoordinator(
            CoinbaseIntxProtectiveStopCoordinatorDependencies(
                productId = intxProductId,
                orderSubmitEnabled = orderSubmitEnabled,
                orderExecutionClient = orderExecutionClient,
                orderIntentRepository = orderIntentRepository,
                realExecutionCostCaptureService = realExecutionCostCaptureService,
                snapshotProvider = ::fetchAccountSnapshot,
                snapshotAvailable = { snapshotPort != null || !intxPortfolioUuid.isNullOrBlank() },
                productRulesProvider = ::fetchProductRules,
                orderSubmissionPort = orderSubmissionPort,
            ),
        )

    private val passiveEntryCoordinator =
        PassiveEntryCoordinator(
            PassiveEntryCoordinator.Dependencies(
                productId = intxProductId,
                waitMinutes = passiveEntryWaitMinutes,
                orderIntentRepository = orderIntentRepository,
                bestQuoteProvider = { productId -> readOnlyClient.fetchBestQuote(productId) },
                productRulesProvider = { fetchProductRules() },
                openOrdersProvider = { productId ->
                    orderSubmissionPort?.listOpenOrders(productId)
                        ?: orderExecutionClient?.listOpenOrders(productId)
                        ?: emptyList()
                },
                orderLookup = { orderId -> orderExecutionClient?.getHistoricalOrder(orderId) },
                limitOrderSubmitter = { limitRequest ->
                    orderExecutionClient?.createLimitOrder(limitRequest)
                        ?: CoinbaseCreateOrderResult(
                            success = false,
                            orderId = null,
                            errorMessage = "no execution client configured",
                        )
                },
                captureRealCost = { filledIntent, orderId ->
                    realCostCoordinator.captureSubmittedOrder(
                        intent = filledIntent,
                        executionIntent = FuturesExecutionIntent.NORMAL_ENTRY,
                        orderId = orderId,
                    )
                },
                recordGuardianHandoff = { handoff ->
                    positionGuardianStateRepository?.let { repository ->
                        val state = PassiveEntryGuardianHandoffFactory.toGuardianState(handoff, Instant.now())
                        repository.save(state)
                        BotLogger.info(
                            "POSITION_GUARDIAN handoff saved: guardianId=${state.guardianId}, " +
                                "track=${state.trackId}, symbol=${state.symbol}, side=${state.side}, " +
                                "entry=${"%.2f".format(state.entryPrice)}, qty=${"%.8f".format(state.quantity)}, " +
                                "stop=${state.currentStopPrice}, orderId=${handoff.orderId}, source=PASSIVE_ENTRY",
                        )
                    }
                },
            ),
        )

    private data class LifecycleCloseSizing(
        val targetNotional: Double,
        val requestedQty: Double,
        val resultingPositionAfterClose: Double,
        val preventedFlip: Boolean,
    )

    private data class PreparedOrder(
        val request: FuturesLiveExecutionService.Request,
        val intent: CoinbaseIntxOrderIntent?,
        val lifecycleCloseSizing: LifecycleCloseSizing?,
        val productRules: CoinbaseProductRules? = null,
        val partialTpSkippedSmallPosition: Boolean = false,
    )

    override fun fetchAccountSnapshot(): FuturesLiveExecutionService.AccountSnapshot {
        snapshotPort?.let { return it.fetchAccountSnapshot().also(::logSnapshot) }
        val portfolioUuid =
            intxPortfolioUuid?.takeIf { it.isNotBlank() }
                ?: error("INTX portfolio UUID is required for Coinbase PERP INTX snapshot fetch.")
        val snapshot =
            snapshotAdapter.fetchAccountSnapshot(
                source =
                    object : CoinbaseIntxSnapshotAdapter.Source {
                        override fun fetchPortfolioRaw(): String = readOnlyClient.fetchIntxPortfolioRaw(portfolioUuid)

                        override fun fetchPositionsRaw(): String = readOnlyClient.fetchIntxPositionsRaw(portfolioUuid)
                    },
            )
        logSnapshot(snapshot)
        return snapshot
    }

    private fun logSnapshot(snapshot: FuturesLiveExecutionService.AccountSnapshot) {
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX) snapshot: wallet=${"%.2f".format(snapshot.totalWalletBalance)}, " +
                "available=${"%.2f".format(snapshot.availableBalance)}, positions=${snapshot.positions.size}",
        )
    }

    override fun applySignal(request: FuturesLiveExecutionService.Request): PaperTradeResult {
        // Every cycle, before any early return. A resting order can expire or fill during a cycle
        // that raises no signal at all, and resolving it is what records the fill price, the fee and
        // the expiry the experiment is measured on. Gating this behind an entry intent left orders
        // sitting at RESTING until the next entry attempt — a day or more — and left passive fills
        // with no cost row at all. No-op unless FPE_WAIT is set.
        val passiveEntryResting = passiveEntryCoordinator.blocksNewEntry(request.symbol)

        if (request.executionIntent == FuturesExecutionIntent.STOP_UPDATE ||
            request.executionIntent == FuturesExecutionIntent.TRAIL_UPDATE
        ) {
            return protectiveStopCoordinator.submitProtectiveStop(request)
        }
        val executionRequest = request
        if (isInvalidLifecycleCloseApproval(executionRequest)) {
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX) skipped: lifecycle-close request without lifecycle-close approval " +
                    "(signal=${executionRequest.signal.name}, approval=${executionRequest.executionApproval.name}).",
            )
            return PaperTradeResult(portfolio = request.portfolio)
        }
        if (executionRequest.executionIntent != FuturesExecutionIntent.LIFECYCLE_CLOSE) {
            protectiveStopCoordinator.reconcileMissingProtectiveStopIfNeeded(executionRequest)
        }
        if (shouldSkipSignal(executionRequest)) return PaperTradeResult(portfolio = request.portfolio)
        if (shouldSkipNormalEntryForSameDirectionPosition(executionRequest)) return PaperTradeResult(portfolio = request.portfolio)
        // A resting entry outlives the invocation that created it, so an entry raised while one is
        // still working would be a second position for the same signal. Entries only: a lifecycle
        // close must never be blocked by a pending entry, since exits are always allowed to run.
        if (executionRequest.executionIntent == FuturesExecutionIntent.NORMAL_ENTRY && passiveEntryResting) {
            return PaperTradeResult(portfolio = request.portfolio)
        }

        val preparedOrder = prepareOrder(executionRequest) ?: return PaperTradeResult(portfolio = request.portfolio)
        if (preparedOrder.partialTpSkippedSmallPosition) {
            return PaperTradeResult(
                portfolio = request.portfolio,
                futuresPartialTpSkippedSmallPosition = true,
            )
        }
        val preparedRequest = preparedOrder.request
        val intent = preparedOrder.intent ?: return PaperTradeResult(portfolio = request.portfolio)
        val lifecycleCloseSizing = preparedOrder.lifecycleCloseSizing
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX) dry-intent: side=${intent.sideLabel}, symbol=${preparedRequest.symbol}, " +
                "notional=${"%.2f".format(intent.targetNotional)}, approxQty=${"%.8f".format(intent.approximateQuantity)}, " +
                "price=${"%.2f".format(preparedRequest.latestPrice)}, leverage=${"%.2f".format(preparedRequest.maxLeverage)}, " +
                "requireStopLoss=${preparedRequest.requireExchangeStopLoss}, " +
                "stopLossPercent=${"%.2f".format(preparedRequest.stopLossPercent)}, " +
                "intent=${preparedRequest.executionIntent.name}, dryRun=${preparedRequest.dryRunEnabled}",
        )
        if (isOrderSubmissionInactive(preparedRequest)) {
            BotLogger.info("FUTURES_LIVE(COINBASE_PERP_INTX): order submit disabled; returning no-op result.")
            return PaperTradeResult(portfolio = request.portfolio)
        }
        if (orderExecutionClient == null) {
            BotLogger.error("FUTURES_LIVE(COINBASE_PERP_INTX): order submit enabled but no execution client configured.")
            return PaperTradeResult(portfolio = request.portfolio)
        }
        if (intxAllocateEnabled) {
            val portfolioUuid = intxPortfolioUuid?.takeIf { it.isNotBlank() }
            if (portfolioUuid == null) {
                BotLogger.error("FUTURES_LIVE(COINBASE_PERP_INTX): allocation enabled but INTX portfolio UUID is missing.")
                return PaperTradeResult(portfolio = request.portfolio)
            }
            val allocationRequest =
                CoinbaseIntxAllocateRequest(
                    portfolioUuid = portfolioUuid,
                    symbol = intxProductId,
                    amount = "%.2f".format(intent.targetNotional),
                    currency = intxAllocateCurrency,
                )
            val allocateResult =
                allocationPort?.allocateIntxPortfolio(allocationRequest)
                    ?: orderExecutionClient.allocateIntxPortfolio(allocationRequest)
            if (!allocateResult.success) {
                BotLogger.error(
                    "FUTURES_LIVE(COINBASE_PERP_INTX): allocation failed: ${allocateResult.errorMessage ?: "unknown"}",
                )
                return PaperTradeResult(portfolio = request.portfolio)
            }
        }

        val now = Instant.now().toString()
        val attachedStop =
            CoinbaseIntxAttachedStopEntryPlanner.plan(
                request = preparedRequest,
                orderSide = intent.orderSide,
                productRules = preparedOrder.productRules,
            )
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX) attached stop entry protection: " +
                "requested=${attachedStop != null}, stop=${attachedStop?.stopTriggerPrice ?: "none"}, " +
                "intent=${preparedRequest.executionIntent.name}",
        )
        val createdIntent =
            OrderIntent(
                intentId = "${preparedRequest.symbol}#$now#${intent.orderSide.name}",
                sourceDecisionTimestamp = now,
                symbol = preparedRequest.symbol,
                strategyVersion = "FUTURES_LIVE",
                experimentName = null,
                executionMode = ExecutionMode.FUTURES_LIVE,
                side = intent.orderSide,
                estimatedPrice = preparedRequest.latestPrice,
                requestedTradeAllocationPercent = preparedRequest.tradeAllocationPercent,
                estimatedNotionalEur = intent.targetNotional,
                estimatedQuantityBtc = intent.approximateQuantity,
                riskApproved = preparedRequest.executionApproval != FuturesExecutionApproval.ENTRY_REJECTED,
                strategyReason = futuresStrategyReason(preparedRequest),
                riskReason = executionRiskReason(preparedRequest),
                status = OrderIntentStatus.CREATED,
                statusReason = "Ready for INTX PERP futures live execution",
                createdAt = now,
                updatedAt = now,
                entryRegime = preparedRequest.entryRegime,
                entryRangeBias = preparedRequest.entryRangeBias,
                entryRangeNeutralContext = preparedRequest.entryRangeNeutralContext,
                initialStopLossPercent =
                    preparedRequest.initialStopLossPercent
                        .takeIf { preparedRequest.executionIntent == FuturesExecutionIntent.NORMAL_ENTRY },
                initialStopReason =
                    preparedRequest.initialStopReason
                        ?.takeIf { preparedRequest.executionIntent == FuturesExecutionIntent.NORMAL_ENTRY },
            )
        orderIntentRepository?.save(createdIntent)

        // Passive entry, when configured. A null result means the entry could not be rested and the
        // market path below runs unchanged — that fallback is production behaviour, so it is always
        // the safe branch. A non-null result means the coordinator owns this cycle's outcome: the
        // order is either working on the book or was refused, and in both cases no position exists
        // yet. Nothing downstream should run, because there is no fill to attribute, no stop to
        // reconcile and no exposure to record. The fill, if it comes, is picked up on a later cycle.
        val restingResult =
            if (preparedRequest.executionIntent == FuturesExecutionIntent.NORMAL_ENTRY) {
                passiveEntryCoordinator.submitRestingEntry(
                    intent = createdIntent,
                    clientOrderId = createdIntent.intentId.takeLast(MAX_CLIENT_ORDER_ID_LENGTH),
                    side = intent.orderSide,
                    baseSize = "%.8f".format(intent.approximateQuantity),
                    leverage = "%.2f".format(preparedRequest.maxLeverage),
                    attachedTriggerBracketGtc = attachedStop,
                )
            } else {
                null
            }
        if (restingResult != null) {
            if (!restingResult.success) {
                orderIntentRepository?.save(
                    createdIntent.copy(
                        status = OrderIntentStatus.FAILED,
                        statusReason = restingResult.errorMessage ?: "UNKNOWN: resting entry refused",
                        updatedAt = Instant.now().toString(),
                    ),
                )
            }
            return PaperTradeResult(portfolio = request.portfolio)
        }

        val createOrderResult =
            submitWithRetry(
                request =
                    CoinbaseCreateOrderRequest(
                        clientOrderId = createdIntent.intentId.takeLast(MAX_CLIENT_ORDER_ID_LENGTH),
                        productId = intxProductId,
                        side = intent.orderSide.name,
                        baseSize = "%.8f".format(intent.approximateQuantity),
                        leverage = "%.2f".format(preparedRequest.maxLeverage),
                        attachedTriggerBracketGtc = attachedStop,
                    ),
                orderExecutionClient = orderExecutionClient,
            )
        if (!createOrderResult.success) {
            orderIntentRepository?.save(
                createdIntent.copy(
                    status = OrderIntentStatus.FAILED,
                    statusReason = createOrderResult.errorMessage ?: "UNKNOWN: submission failed",
                    updatedAt = Instant.now().toString(),
                ),
            )
            BotLogger.error("FUTURES_LIVE(COINBASE_PERP_INTX): order rejected: ${createOrderResult.errorMessage ?: "unknown"}")
            return PaperTradeResult(portfolio = request.portfolio)
        }
        orderIntentRepository?.save(
            createdIntent.copy(
                status = OrderIntentStatus.SUBMITTED,
                statusReason = "Submitted to Coinbase INTX PERP. orderId=${createOrderResult.orderId ?: "unknown"}",
                updatedAt = Instant.now().toString(),
            ),
        )
        BotLogger.info("FUTURES_LIVE(COINBASE_PERP_INTX): order submitted orderId=${createOrderResult.orderId ?: "unknown"}")
        realCostCoordinator.captureSubmittedOrder(
            intent = createdIntent,
            executionIntent = preparedRequest.executionIntent,
            orderId = createOrderResult.orderId,
        )
        protectiveStopCoordinator.cleanupStaleProtectiveStopsAfterExecution(preparedRequest)
        if (attachedStop == null) {
            protectiveStopCoordinator.maybeSubmitInitialProtectiveStopAfterEntry(preparedRequest)
        } else {
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX) initial stop sync skipped: attached stop submitted with parent order.",
            )
        }
        return PaperTradeResult(
            portfolio = request.portfolio,
            futuresLifecycleCloseRequestedQty = lifecycleCloseSizing?.requestedQty,
            futuresLifecycleCloseExecutedQty = lifecycleCloseSizing?.requestedQty,
            futuresLifecycleCloseOnlyUsed = lifecycleCloseSizing != null,
            futuresLifecyclePreventedFlip = lifecycleCloseSizing?.preventedFlip ?: false,
            futuresLifecycleResultingPositionAfterClose = lifecycleCloseSizing?.resultingPositionAfterClose,
            futuresOrderSubmitted = preparedRequest.executionIntent == FuturesExecutionIntent.NORMAL_ENTRY,
            futuresOrderId = createOrderResult.orderId,
            futuresPositionSide =
                when (intent.orderSide) {
                    OrderSide.BUY -> "LONG"
                    OrderSide.SELL -> "SHORT"
                }.takeIf { preparedRequest.executionIntent == FuturesExecutionIntent.NORMAL_ENTRY },
            futuresEntryPrice =
                preparedRequest.latestPrice.takeIf {
                    preparedRequest.executionIntent == FuturesExecutionIntent.NORMAL_ENTRY
                },
            futuresExecutedQuantity =
                intent.approximateQuantity.takeIf { preparedRequest.executionIntent == FuturesExecutionIntent.NORMAL_ENTRY },
            futuresInitialStopPrice =
                attachedStop
                    ?.stopTriggerPrice
                    ?.toDoubleOrNull()
                    ?.takeIf { preparedRequest.executionIntent == FuturesExecutionIntent.NORMAL_ENTRY },
        )
    }

    override fun retryDeferredRealCostCapture(symbol: String) {
        realCostCoordinator.retryDeferredRealCostCapture(symbol)
    }

    override fun backfillFlatClose(
        state: PositionGuardianState,
        now: Instant,
    ): Boolean {
        return attachedStopCloseBackfillService?.backfillFlatClose(state = state, now = now) ?: false
    }

    override fun liveProtectiveStopPrice(side: OrderSide): Double? = protectiveStopCoordinator.liveProtectiveStopPrice(side)

    private fun shouldSkipSignal(request: FuturesLiveExecutionService.Request): Boolean {
        if (isNonExecutableSignal(request.signal)) {
            BotLogger.info("FUTURES_LIVE(COINBASE_PERP_INTX) skipped: non-executable signal=${request.signal.name}")
            return true
        }
        if (request.latestPrice <= 0.0) {
            BotLogger.info("FUTURES_LIVE(COINBASE_PERP_INTX) skipped: invalid price=${request.latestPrice}")
            return true
        }
        if (request.maxLeverage !in MIN_LEVERAGE..MAX_LEVERAGE) {
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX) skipped: invalid leverage=${request.maxLeverage} " +
                    "(allowed $MIN_LEVERAGE..$MAX_LEVERAGE)",
            )
            return true
        }
        if (isRiskRejected(request)) {
            BotLogger.info("FUTURES_LIVE(COINBASE_PERP_INTX) skipped: risk not approved for signal=${request.signal.name}")
            return true
        }
        if (isMarginLimitReached()) {
            BotLogger.info("FUTURES_LIVE(COINBASE_PERP_INTX) skipped: margin limit reached on INTX portfolio.")
            return true
        }
        return false
    }

    private fun shouldSkipNormalEntryForSameDirectionPosition(request: FuturesLiveExecutionService.Request): Boolean {
        if (!isNormalEntryWithIntxPortfolio(request)) {
            return false
        }
        val existingPosition = findTrackedPosition(fetchAccountSnapshot(), request.symbol)
        if (isDifferentDirectionOrFlat(existingPosition, request.signal)) return false
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX) skipped: same-direction position already open " +
                "(signal=${request.signal.name}, positionAmt=${existingPosition?.positionAmt ?: 0.0}).",
        )
        return true
    }

    private fun prepareOrder(request: FuturesLiveExecutionService.Request): PreparedOrder? {
        val reduceOnlySizing = resolveReduceOnlySizing(request)
        if (isReduceOnlyIntent(request.executionIntent) && reduceOnlySizing == null) {
            return null
        }
        val lifecycleCloseSizing = resolveLifecycleCloseSizing(request, reduceOnlySizing)
        if (request.executionIntent == FuturesExecutionIntent.LIFECYCLE_CLOSE && lifecycleCloseSizing == null) {
            return null
        }
        val productRules = fetchProductRules()
        val allocatedRequest = applyMultiAssetExposureAllocator(request) ?: return null
        val buildResult =
            CoinbaseIntxOrderIntentBuilder.build(
                CoinbaseIntxOrderIntentBuilder.Input(
                    request = allocatedRequest,
                    lifecycleCloseTargetNotional = lifecycleCloseSizing?.targetNotional,
                    reduceOnlySizing = reduceOnlySizing,
                    productRules = productRules,
                ),
            )
        if (buildResult.partialTpSkippedSmallPosition) {
            return PreparedOrder(
                request = allocatedRequest,
                intent = null,
                lifecycleCloseSizing = lifecycleCloseSizing,
                partialTpSkippedSmallPosition = true,
            )
        }
        val intent = buildResult.intent ?: return null
        val targetNotional = intent.targetNotional
        if (targetNotional <= 0.0) {
            BotLogger.info("FUTURES_LIVE(COINBASE_PERP_INTX) skipped: non-positive target notional=$targetNotional")
            return null
        }
        val estimatedRequiredMargin = targetNotional / allocatedRequest.maxLeverage
        if (!isReduceOnlyIntent(allocatedRequest.executionIntent) && estimatedRequiredMargin > allocatedRequest.portfolio.eurBalance) {
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX) skipped: insufficient estimated margin. " +
                    "required=${"%.2f".format(estimatedRequiredMargin)}, " +
                    "available=${"%.2f".format(allocatedRequest.portfolio.eurBalance)}",
            )
            return null
        }
        return PreparedOrder(
            request = allocatedRequest,
            intent = intent,
            lifecycleCloseSizing = lifecycleCloseSizing,
            productRules = productRules,
        )
    }

    private fun applyMultiAssetExposureAllocator(request: FuturesLiveExecutionService.Request): FuturesLiveExecutionService.Request? {
        if (request.executionIntent != FuturesExecutionIntent.NORMAL_ENTRY) return request
        if (!multiAssetExposureAllocatorConfig.enabled) return request
        val decision =
            multiAssetExposureAllocator.evaluate(
                MultiAssetExposureAllocator.Input(
                    symbol = request.symbol,
                    signal = request.signal,
                    entryRegime = request.entryRegime,
                    entryRangeBias = request.entryRangeBias,
                    entryArchetypePolicyId = request.entryArchetypePolicyId,
                    entryConfidenceV3Verdict = request.entryConfidenceV3Verdict,
                    entryTrendStabilityScore = request.entryTrendStabilityScore,
                    requestedAllocationPercent = request.tradeAllocationPercent,
                    requestedMaxLeverage = request.maxLeverage,
                    portfolioValue = request.portfolio.portfolioValue,
                    maxNotionalEuro = request.maxNotionalEuro,
                    accountSnapshot = fetchAccountSnapshot(),
                ),
            )
        BotLogger.info("FUTURES_LIVE(COINBASE_PERP_INTX) multi-asset allocator: ${decision.summary}")
        if (!decision.approved) return null
        return request.copy(
            tradeAllocationPercent = decision.adjustedAllocationPercent,
            maxLeverage = decision.adjustedMaxLeverage,
            maxNotionalEuro = decision.adjustedMaxNotionalEuro,
        )
    }

    private fun resolveLifecycleCloseSizing(
        request: FuturesLiveExecutionService.Request,
        reduceOnlySizing: CoinbaseIntxReduceOnlyOrderSizing?,
    ): LifecycleCloseSizing? {
        if (isNotLifecycleCloseIntent(request)) return null
        if (reduceOnlySizing != null) {
            return LifecycleCloseSizing(
                targetNotional = reduceOnlySizing.maxReducibleNotional,
                requestedQty = reduceOnlySizing.maxReducibleQty,
                resultingPositionAfterClose = 0.0,
                preventedFlip = true,
            )
        }
        val snapshot = fetchAccountSnapshot()
        val position = findTrackedPosition(snapshot, request.symbol)
        val sizing =
            computeLifecycleCloseSizing(
                signal = request.signal,
                latestPrice = request.latestPrice,
                position = position,
            )
        if (sizing == null) {
            BotLogger.info("FUTURES_LIVE(COINBASE_PERP_INTX) lifecycle close skipped: no matching open position.")
        }
        return sizing
    }

    private fun resolveReduceOnlySizing(request: FuturesLiveExecutionService.Request): CoinbaseIntxReduceOnlyOrderSizing? {
        if (!isReduceOnlyIntent(request.executionIntent)) return null
        val snapshot = fetchAccountSnapshot()
        val position = findTrackedPosition(snapshot, request.symbol)
        val positionAmt = position?.positionAmt ?: 0.0
        if (positionAmt == 0.0 || request.latestPrice <= 0.0) {
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX) ${request.executionIntent.name} skipped: no open position to reduce.",
            )
            return null
        }
        val isLong = positionAmt > 0.0
        val isCloseSignal =
            (isLong && request.signal == TradeSignal.WOULD_SELL) ||
                (!isLong && request.signal == TradeSignal.WOULD_BUY)
        if (!isCloseSignal) {
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX) ${request.executionIntent.name} skipped: signal does not reduce current position " +
                    "(positionAmt=${"%.8f".format(positionAmt)}, signal=${request.signal.name}).",
            )
            return null
        }
        val maxReducibleQty = kotlin.math.abs(positionAmt)
        return CoinbaseIntxReduceOnlyOrderSizing(
            maxReducibleQty = maxReducibleQty,
            maxReducibleNotional = maxReducibleQty * request.latestPrice,
        )
    }

    private fun fetchProductRules(): CoinbaseProductRules? =
        runCatching {
            marketRulesPort?.fetchProductRules(intxProductId) ?: readOnlyClient.fetchProductRules(intxProductId)
        }.getOrNull()

    private fun computeLifecycleCloseSizing(
        signal: TradeSignal,
        latestPrice: Double,
        position: FuturesLiveExecutionService.PositionSnapshot?,
    ): LifecycleCloseSizing? {
        val positionAmt = position?.positionAmt ?: 0.0
        if (positionAmt == 0.0 || latestPrice <= 0.0) return null
        val isLong = positionAmt > 0.0
        val needsSellToClose = isLong && signal == TradeSignal.WOULD_SELL
        val needsBuyToClose = !isLong && signal == TradeSignal.WOULD_BUY
        if (isNotCloseDirectionMatch(needsSellToClose, needsBuyToClose)) return null
        val requestedQty = kotlin.math.abs(positionAmt)
        val targetNotional = requestedQty * latestPrice
        return LifecycleCloseSizing(
            targetNotional = targetNotional,
            requestedQty = requestedQty,
            resultingPositionAfterClose = 0.0,
            preventedFlip = true,
        )
    }

    private fun isExecutableSignal(signal: TradeSignal): Boolean = signal == TradeSignal.WOULD_BUY || signal == TradeSignal.WOULD_SELL

    private fun isSameDirectionPosition(
        position: FuturesLiveExecutionService.PositionSnapshot?,
        signal: TradeSignal,
    ): Boolean {
        val amount = position?.positionAmt ?: 0.0
        if (amount == 0.0) return false
        return (amount > 0.0 && signal == TradeSignal.WOULD_BUY) ||
            (amount < 0.0 && signal == TradeSignal.WOULD_SELL)
    }

    private fun executionRiskReason(request: FuturesLiveExecutionService.Request): String =
        when (request.executionApproval) {
            FuturesExecutionApproval.LIFECYCLE_CLOSE_APPROVED -> "Lifecycle close approved (risk-reducing action)"
            FuturesExecutionApproval.LIFECYCLE_CLOSE_REJECTED -> "Lifecycle close rejected by close-safety guard"
            else -> request.riskDecision.reason
        }

    private fun futuresStrategyReason(request: FuturesLiveExecutionService.Request): String =
        when (request.executionIntent) {
            FuturesExecutionIntent.LIFECYCLE_CLOSE -> "INTX PERP lifecycle close signal ${request.signal.name}"
            else -> "INTX PERP futures live execution signal ${request.signal.name}"
        }

    private fun findTrackedPosition(
        snapshot: FuturesLiveExecutionService.AccountSnapshot,
        requestSymbol: String,
    ): FuturesLiveExecutionService.PositionSnapshot? =
        snapshot.positions.firstOrNull { it.symbol.equals(intxProductId, ignoreCase = true) }
            ?: snapshot.positions.firstOrNull { it.symbol.equals(requestSymbol, ignoreCase = true) }

    private fun isMarginLimitReached(): Boolean {
        marginLimitReachedProvider?.let { return it.invoke() }
        val portfolioUuid = intxPortfolioUuid?.takeIf { it.isNotBlank() } ?: return false
        val raw = runCatching { readOnlyClient.fetchIntxBalancesRaw(portfolioUuid) }.getOrNull() ?: return false
        val normalized = raw.lowercase()
        return "\"is_margin_limit_reached\":true" in normalized || "\"is_margin_limit_reached\": true" in normalized
    }

    private fun submitWithRetry(
        request: CoinbaseCreateOrderRequest,
        orderExecutionClient: CoinbaseOrderExecutionClient,
    ): CoinbaseCreateOrderResult {
        var attempt = 1
        var lastResult: CoinbaseCreateOrderResult? = null
        while (attempt <= SUBMISSION_MAX_ATTEMPTS) {
            val result = orderSubmissionPort?.createMarketOrder(request) ?: orderExecutionClient.createMarketOrder(request)
            if (result.success) return result
            lastResult = result
            val classifiedReason = CoinbaseExecutionFailureClassifier.classify(result.errorMessage)
            val retryable = CoinbaseExecutionFailureClassifier.isRetryable(classifiedReason)
            if (shouldStopRetrying(retryable = retryable, attempt = attempt)) {
                return result.copy(errorMessage = classifiedReason)
            }
            val sleepMs = min(SUBMISSION_BASE_BACKOFF_MS * (1L shl (attempt - 1)), SUBMISSION_MAX_BACKOFF_MS)
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX) submit retry scheduled: attempt=$attempt, " +
                    "reason=$classifiedReason, backoffMs=$sleepMs",
            )
            Thread.sleep(sleepMs)
            attempt++
        }
        return lastResult
            ?: CoinbaseCreateOrderResult(
                success = false,
                orderId = null,
                errorMessage = "UNKNOWN: Unknown submission failure",
            )
    }

    private fun isOrderSubmissionInactive(request: FuturesLiveExecutionService.Request): Boolean =
        !orderSubmitEnabled || request.dryRunEnabled

    private fun isRiskRejected(request: FuturesLiveExecutionService.Request): Boolean =
        when (request.executionApproval) {
            FuturesExecutionApproval.ENTRY_REJECTED,
            FuturesExecutionApproval.LIFECYCLE_CLOSE_REJECTED,
            -> true
            FuturesExecutionApproval.ENTRY_APPROVED,
            FuturesExecutionApproval.LIFECYCLE_CLOSE_APPROVED,
            -> false
        }

    private fun isNonExecutableSignal(signal: TradeSignal): Boolean = !isExecutableSignal(signal)

    private fun isNormalEntryWithIntxPortfolio(request: FuturesLiveExecutionService.Request): Boolean =
        request.executionIntent == FuturesExecutionIntent.NORMAL_ENTRY && !intxPortfolioUuid.isNullOrBlank()

    private fun isDifferentDirectionOrFlat(
        position: FuturesLiveExecutionService.PositionSnapshot?,
        signal: TradeSignal,
    ): Boolean = !isSameDirectionPosition(position, signal)

    private fun isNotLifecycleCloseIntent(request: FuturesLiveExecutionService.Request): Boolean =
        request.executionIntent != FuturesExecutionIntent.LIFECYCLE_CLOSE

    private fun isReduceOnlyIntent(executionIntent: FuturesExecutionIntent): Boolean =
        executionIntent == FuturesExecutionIntent.LIFECYCLE_CLOSE ||
            executionIntent == FuturesExecutionIntent.PARTIAL_TP ||
            executionIntent == FuturesExecutionIntent.NORMAL_REDUCE

    private fun isNotCloseDirectionMatch(
        needsSellToClose: Boolean,
        needsBuyToClose: Boolean,
    ): Boolean = !needsSellToClose && !needsBuyToClose

    private fun shouldStopRetrying(
        retryable: Boolean,
        attempt: Int,
    ): Boolean = !retryable || attempt == SUBMISSION_MAX_ATTEMPTS

    private fun isInvalidLifecycleCloseApproval(request: FuturesLiveExecutionService.Request): Boolean =
        request.executionIntent == FuturesExecutionIntent.LIFECYCLE_CLOSE &&
            request.executionApproval != FuturesExecutionApproval.LIFECYCLE_CLOSE_APPROVED

    private companion object {
        const val PERCENT_BASE = 100.0
        const val MIN_LEVERAGE = 1.0
        const val MAX_LEVERAGE = 50.0
        const val SUBMISSION_MAX_ATTEMPTS = 3
        const val SUBMISSION_BASE_BACKOFF_MS = 500L
        const val SUBMISSION_MAX_BACKOFF_MS = 4_000L
        const val MAX_CLIENT_ORDER_ID_LENGTH = 36
    }
}
