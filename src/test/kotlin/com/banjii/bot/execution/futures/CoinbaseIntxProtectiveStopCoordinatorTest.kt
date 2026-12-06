package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseCancelOrdersResult
import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderResult
import com.banjii.bot.exchange.coinbase.CoinbaseCreateStopOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseEditStopOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseOpenOrderSummary
import com.banjii.bot.exchange.coinbase.CoinbaseOrderExecutionClient
import com.banjii.bot.execution.futures.ports.CoinbaseIntxOrderSubmissionPort
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.OrderIntentRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.CookieHandler
import java.net.ProxySelector
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.SecureRandom
import java.time.Duration
import java.util.Optional
import java.util.concurrent.Executor
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters

class CoinbaseIntxProtectiveStopCoordinatorTest {
    @Test
    fun `submitProtectiveStop submits stop and persists submitted intent`() {
        val repository = InMemoryOrderIntentRepository()
        val submissionPort = CapturingOrderSubmissionPort()
        val coordinator =
            coordinator(
                repository = repository,
                submissionPort = submissionPort,
                snapshot = snapshotWithPosition(positionAmt = 0.01),
            )

        coordinator.submitProtectiveStop(
            baseRequest().copy(
                dryRunEnabled = false,
                executionIntent = FuturesExecutionIntent.STOP_UPDATE,
                stopTriggerPrice = 64_000.0,
                tpSlExchangeSyncEnabled = true,
            ),
        )

        val stopRequest = submissionPort.lastStopRequest
        assertThat(stopRequest).isNotNull
        assertThat(stopRequest?.side).isEqualTo("SELL")
        assertThat(stopRequest?.stopPrice).isEqualTo("64000")
        assertThat(stopRequest?.limitPrice).isEqualTo("63936")
        assertThat(stopRequest?.stopDirection).isEqualTo("STOP_DIRECTION_STOP_DOWN")
        assertThat(repository.last()?.status).isEqualTo(OrderIntentStatus.SUBMITTED)
    }

    @Test
    fun `submitProtectiveStop edits existing attached bracket stop instead of replacing it`() {
        val repository = InMemoryOrderIntentRepository()
        val submissionPort =
            CapturingOrderSubmissionPort().apply {
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "bracket-1",
                            productId = PRODUCT_ID,
                            side = "BUY",
                            orderType = "BRACKET",
                            status = "OPEN",
                            price = "65100",
                            orderConfigurationType = "trigger_bracket_gtc",
                            stopTriggerPrice = "63500",
                            originatingOrderId = "parent-1",
                        ),
                    )
            }
        val coordinator =
            coordinator(
                repository = repository,
                submissionPort = submissionPort,
                snapshot = snapshotWithPosition(positionAmt = 0.01),
            )

        coordinator.submitProtectiveStop(
            baseRequest().copy(
                dryRunEnabled = false,
                executionIntent = FuturesExecutionIntent.TRAIL_UPDATE,
                stopTriggerPrice = 64_000.0,
                tpSlExchangeSyncEnabled = true,
            ),
        )

        assertThat(submissionPort.lastEditRequest?.orderId).isEqualTo("bracket-1")
        assertThat(submissionPort.lastEditRequest?.stopPrice).isEqualTo("64000")
        assertThat(submissionPort.lastEditRequest?.price).isNull()
        assertThat(submissionPort.lastEditRequest?.size).isEqualTo("0.01000000")
        assertThat(submissionPort.lastEditRequest?.averageEntryPrice).isEqualTo("65000.00")
        assertThat(submissionPort.cancelCalls).isEmpty()
        assertThat(submissionPort.lastStopRequest).isNull()
        assertThat(repository.last()?.status).isEqualTo(OrderIntentStatus.SUBMITTED)
        assertThat(repository.last()?.statusReason).contains("Protective stop edited")
    }

    @Test
    fun `submitProtectiveStop replaces attached bracket stop when replacement is requested`() {
        val repository = InMemoryOrderIntentRepository()
        val submissionPort =
            CapturingOrderSubmissionPort().apply {
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "bracket-1",
                            productId = PRODUCT_ID,
                            side = "BUY",
                            orderType = "BRACKET",
                            status = "OPEN",
                            orderConfigurationType = "trigger_bracket_gtc",
                            stopTriggerPrice = "63500",
                            originatingOrderId = "parent-1",
                        ),
                    )
            }
        val coordinator =
            coordinator(
                repository = repository,
                submissionPort = submissionPort,
                snapshot = snapshotWithPosition(positionAmt = 0.01),
            )

        coordinator.submitProtectiveStop(
            baseRequest().copy(
                dryRunEnabled = false,
                executionIntent = FuturesExecutionIntent.STOP_UPDATE,
                stopTriggerPrice = 64_000.0,
                tpSlExchangeSyncEnabled = true,
                replaceProtectiveStopBeforeSubmit = true,
            ),
        )

        assertThat(submissionPort.lastEditRequest).isNull()
        assertThat(submissionPort.cancelCalls).isEqualTo(listOf(listOf("bracket-1")))
        assertThat(submissionPort.lastStopRequest?.side).isEqualTo("SELL")
        assertThat(submissionPort.lastStopRequest?.stopPrice).isEqualTo("64000")
        assertThat(repository.last()?.status).isEqualTo(OrderIntentStatus.SUBMITTED)
        assertThat(repository.last()?.statusReason).contains("Protective stop submitted")
    }

    @Test
    fun `submitProtectiveStop aborts when attached bracket edit fails instead of replacing it`() {
        val repository = InMemoryOrderIntentRepository()
        val submissionPort =
            CapturingOrderSubmissionPort().apply {
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "bracket-1",
                            productId = PRODUCT_ID,
                            side = "BUY",
                            orderType = "BRACKET",
                            status = "OPEN",
                            orderConfigurationType = "trigger_bracket_gtc",
                            stopTriggerPrice = "63500",
                            originatingOrderId = "parent-1",
                        ),
                    )
                editShouldFail = true
            }
        val coordinator =
            coordinator(
                repository = repository,
                submissionPort = submissionPort,
                snapshot = snapshotWithPosition(positionAmt = 0.01),
            )

        val result =
            coordinator.submitProtectiveStop(
                baseRequest().copy(
                    dryRunEnabled = false,
                    executionIntent = FuturesExecutionIntent.TRAIL_UPDATE,
                    stopTriggerPrice = 64_000.0,
                    tpSlExchangeSyncEnabled = true,
                ),
            )

        assertThat(result.futuresProtectiveStopUpdated).isFalse()
        assertThat(submissionPort.lastEditRequest?.orderId).isEqualTo("bracket-1")
        assertThat(submissionPort.cancelCalls).isEmpty()
        assertThat(submissionPort.lastStopRequest).isNull()
        assertThat(repository.last()?.status).isEqualTo(OrderIntentStatus.FAILED)
        assertThat(repository.last()?.statusReason).contains("edit rejected")
    }

    @Test
    fun `submitProtectiveStop aborts when existing protective stop cancellation fails`() {
        val repository = InMemoryOrderIntentRepository()
        val submissionPort =
            CapturingOrderSubmissionPort().apply {
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "stp-old",
                            productId = PRODUCT_ID,
                            side = "SELL",
                            orderType = "STOP_LIMIT",
                            status = "OPEN",
                        ),
                    )
                cancelShouldFail = true
            }
        val coordinator =
            coordinator(
                repository = repository,
                submissionPort = submissionPort,
                snapshot = snapshotWithPosition(positionAmt = 0.01),
            )

        coordinator.submitProtectiveStop(
            baseRequest().copy(
                dryRunEnabled = false,
                executionIntent = FuturesExecutionIntent.STOP_UPDATE,
                stopTriggerPrice = 64_000.0,
                tpSlExchangeSyncEnabled = true,
            ),
        )

        assertThat(submissionPort.cancelCalls).isEqualTo(listOf(listOf("stp-old")))
        assertThat(submissionPort.lastStopRequest).isNull()
        assertThat(repository.last()).isNull()
    }

    @Test
    fun `reconcileMissingProtectiveStopIfNeeded submits stop when position has no open stop`() {
        val submissionPort = CapturingOrderSubmissionPort()
        val coordinator =
            coordinator(
                submissionPort = submissionPort,
                snapshot = snapshotWithPosition(positionAmt = 0.01),
            )

        coordinator.reconcileMissingProtectiveStopIfNeeded(
            baseRequest().copy(
                dryRunEnabled = false,
                executionIntent = FuturesExecutionIntent.NORMAL_ENTRY,
                tpSlExchangeSyncEnabled = true,
                requireExchangeStopLoss = true,
                stopLossPercent = 1.5,
                latestPrice = 65_000.0,
            ),
        )

        val stopRequest = submissionPort.lastStopRequest
        assertThat(stopRequest).isNotNull
        assertThat(stopRequest?.side).isEqualTo("SELL")
        assertThat(stopRequest?.stopPrice).isEqualTo("64025")
        assertThat(stopRequest?.limitPrice).isEqualTo("63960.9")
    }

    @Test
    fun `cleanupStaleProtectiveStopsAfterExecution cancels all protective stops when flat`() {
        val submissionPort =
            CapturingOrderSubmissionPort().apply {
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "stp-sell",
                            productId = PRODUCT_ID,
                            side = "SELL",
                            orderType = "STOP_LIMIT",
                            status = "OPEN",
                        ),
                        CoinbaseOpenOrderSummary(
                            orderId = "stp-buy",
                            productId = PRODUCT_ID,
                            side = "BUY",
                            orderType = "STOP_LIMIT",
                            status = "OPEN",
                        ),
                    )
            }
        val coordinator =
            coordinator(
                submissionPort = submissionPort,
                snapshot = snapshotWithPosition(positionAmt = 0.0),
            )

        coordinator.cleanupStaleProtectiveStopsAfterExecution(
            baseRequest().copy(
                dryRunEnabled = false,
                tpSlExchangeSyncEnabled = true,
            ),
        )

        assertThat(submissionPort.cancelCalls).isEqualTo(listOf(listOf("stp-sell", "stp-buy")))
    }

    private fun coordinator(
        repository: InMemoryOrderIntentRepository = InMemoryOrderIntentRepository(),
        submissionPort: CapturingOrderSubmissionPort = CapturingOrderSubmissionPort(),
        snapshot: FuturesLiveExecutionService.AccountSnapshot,
    ): CoinbaseIntxProtectiveStopCoordinator =
        CoinbaseIntxProtectiveStopCoordinator(
            CoinbaseIntxProtectiveStopCoordinatorDependencies(
                productId = PRODUCT_ID,
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(),
                orderIntentRepository = repository,
                realExecutionCostCaptureService =
                    CoinbaseIntxRealExecutionCostCaptureService(
                        enabled = false,
                        orderExecutionClient = null,
                        orderIntentRepository = null,
                        realExecutionCostRepository = null,
                    ),
                snapshotProvider = { snapshot },
                snapshotAvailable = { true },
                productRulesProvider = { null },
                orderSubmissionPort = submissionPort,
            ),
        )

    private fun snapshotWithPosition(positionAmt: Double): FuturesLiveExecutionService.AccountSnapshot =
        FuturesLiveExecutionService.AccountSnapshot(
            totalWalletBalance = 100.0,
            availableBalance = 80.0,
            positions =
                if (positionAmt == 0.0) {
                    emptyList()
                } else {
                    listOf(
                        FuturesLiveExecutionService.PositionSnapshot(
                            symbol = PRODUCT_ID,
                            positionAmt = positionAmt,
                            entryPrice = 65_000.0,
                            unrealizedPnl = 0.0,
                            leverage = 2,
                        ),
                    )
                },
        )

    private fun baseRequest(): FuturesLiveExecutionService.Request =
        FuturesLiveExecutionService.Request(
            symbol = PRODUCT_ID,
            dryRunEnabled = true,
            portfolio =
                PaperPortfolio(
                    eurBalance = 1000.0,
                    btcBalance = 0.0,
                    initialEurBalance = 1000.0,
                    lastPrice = 65_000.0,
                    portfolioValue = 1000.0,
                    pnl = 0.0,
                ),
            signal = TradeSignal.WOULD_BUY,
            riskDecision = RiskDecision(approved = true, reason = "ok"),
            latestPrice = 65_000.0,
            tradeAllocationPercent = 20.0,
            tradingFeePercent = 0.1,
            slippagePercent = 0.05,
            maxLeverage = 2.0,
            requireExchangeStopLoss = true,
            stopLossPercent = 1.5,
            maxNotionalEuro = 200.0,
            maxDailyLossEuro = 25.0,
        )

    private fun fakeExecutionClient(): CoinbaseOrderExecutionClient =
        CoinbaseOrderExecutionClient(
            apiKey = "key",
            rawSecret = TEST_PEM,
            httpClient = EmptyFakeHttpClient(),
        )

    private class InMemoryOrderIntentRepository : OrderIntentRepository {
        private val map = linkedMapOf<String, OrderIntent>()

        override fun save(intent: OrderIntent) {
            map[intent.intentId] = intent
        }

        override fun findByIntentId(intentId: String): OrderIntent? = map[intentId]

        override fun findAll(symbol: String): List<OrderIntent> = map.values.filter { it.symbol == symbol }

        fun last(): OrderIntent? = map.values.lastOrNull()
    }

    private class CapturingOrderSubmissionPort : CoinbaseIntxOrderSubmissionPort {
        var lastStopRequest: CoinbaseCreateStopOrderRequest? = null
        var lastEditRequest: CoinbaseEditStopOrderRequest? = null
        var openOrders: List<CoinbaseOpenOrderSummary> = emptyList()
        var cancelCalls: MutableList<List<String>> = mutableListOf()
        var cancelShouldFail: Boolean = false
        var editShouldFail: Boolean = false

        override fun createMarketOrder(request: CoinbaseCreateOrderRequest): CoinbaseCreateOrderResult =
            CoinbaseCreateOrderResult(
                success = true,
                orderId = "mkt-1",
                errorMessage = null,
            )

        override fun createStopOrder(request: CoinbaseCreateStopOrderRequest): CoinbaseCreateOrderResult =
            CoinbaseCreateOrderResult(
                success = true,
                orderId = "stp-1",
                errorMessage = null,
            ).also { lastStopRequest = request }

        override fun editStopOrder(request: CoinbaseEditStopOrderRequest): CoinbaseCreateOrderResult =
            if (editShouldFail) {
                CoinbaseCreateOrderResult(
                    success = false,
                    orderId = request.orderId,
                    errorMessage = "edit rejected",
                )
            } else {
                CoinbaseCreateOrderResult(
                    success = true,
                    orderId = request.orderId,
                    errorMessage = null,
                )
            }.also { lastEditRequest = request }

        override fun listOpenOrders(productId: String): List<CoinbaseOpenOrderSummary> = openOrders

        override fun cancelOrders(orderIds: List<String>): CoinbaseCancelOrdersResult {
            cancelCalls.add(orderIds)
            return if (cancelShouldFail) {
                CoinbaseCancelOrdersResult(
                    success = false,
                    canceledOrderIds = emptyList(),
                    errorMessage = "cancel failed",
                )
            } else {
                CoinbaseCancelOrdersResult(
                    success = true,
                    canceledOrderIds = orderIds,
                    errorMessage = null,
                )
            }
        }
    }

    private class EmptyFakeHttpClient : HttpClient() {
        override fun <T : Any?> send(
            request: HttpRequest?,
            responseBodyHandler: HttpResponse.BodyHandler<T>?,
        ): HttpResponse<T> {
            throw UnsupportedOperationException()
        }

        override fun <T : Any?> sendAsync(
            request: HttpRequest?,
            responseBodyHandler: HttpResponse.BodyHandler<T>?,
        ) = throw UnsupportedOperationException()

        override fun <T : Any?> sendAsync(
            request: HttpRequest?,
            responseBodyHandler: HttpResponse.BodyHandler<T>?,
            pushPromiseHandler: HttpResponse.PushPromiseHandler<T>?,
        ) = throw UnsupportedOperationException()

        override fun cookieHandler(): Optional<CookieHandler> = Optional.empty()

        override fun connectTimeout(): Optional<Duration> = Optional.empty()

        override fun followRedirects(): Redirect = Redirect.NEVER

        override fun proxy(): Optional<ProxySelector> = Optional.empty()

        override fun sslContext(): SSLContext =
            SSLContext.getInstance("TLS").also {
                it.init(null, null, SecureRandom())
            }

        override fun sslParameters(): SSLParameters = SSLParameters()

        override fun authenticator(): Optional<java.net.Authenticator> = Optional.empty()

        override fun version(): Version = Version.HTTP_1_1

        override fun executor(): Optional<Executor> = Optional.empty()
    }

    private companion object {
        private const val PRODUCT_ID = "BTC-PERP-INTX"

        private val TEST_PEM =
            """
            -----BEGIN EC PRIVATE KEY-----
            MHcCAQEEIPVTjC9x9MMrQKjMnX7sA6k6n2lT5wMZ0hQzU9fD0sDyoAoGCCqGSM49
            AwEHoUQDQgAEOYx0R2kQ6n4kqJH4udv0C8JqJ9qzW2cX5vQ5o2gkxWJp1lBIVK3W
            2sNQ0wK7b8p9qJv3jM7oW3o8JfDg9b9h9Q==
            -----END EC PRIVATE KEY-----
            """.trimIndent()
    }
}
