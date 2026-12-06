package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseCancelOrdersResult
import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderResult
import com.banjii.bot.exchange.coinbase.CoinbaseCreateStopOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseEditStopOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseOpenOrderSummary
import com.banjii.bot.exchange.coinbase.CoinbaseOrderExecutionClient
import com.banjii.bot.exchange.coinbase.CoinbaseProductRules
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.execution.futures.ports.CoinbaseIntxMarketRulesPort
import com.banjii.bot.execution.futures.ports.CoinbaseIntxOrderSubmissionPort
import com.banjii.bot.execution.futures.ports.CoinbaseIntxSnapshotPort
import com.banjii.bot.model.FuturesExecutionApproval
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RealExecutionCostRecord
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.RealExecutionCostRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.CookieHandler
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Optional
import java.util.concurrent.Executor
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession

class CoinbaseIntxPerpFuturesLiveExecutionServiceTest {
    @Test
    fun `applySignal attaches initial protective stop to normal entry when sync enabled`() {
        val repository = InMemoryOrderIntentRepository()
        val submissionPort = CapturingOrderSubmissionPort()
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderIntentRepository = repository,
                orderSubmissionPort = submissionPort,
                snapshotPort =
                    sequenceSnapshotPort(
                        listOf(
                            snapshotWithPosition(positionAmt = 0.0),
                            snapshotWithPosition(positionAmt = 0.0004),
                        ),
                    ),
                marketRulesPort = fixedMarketRulesPort(baseIncrement = "0.0001", baseMinSize = "0.0001"),
            )

        val result =
            service.applySignal(
                baseRequest(signal = TradeSignal.WOULD_BUY).copy(
                    dryRunEnabled = false,
                    tpSlExchangeSyncEnabled = true,
                    requireExchangeStopLoss = true,
                    stopLossPercent = 1.5,
                ),
            )

        assertThat(result.portfolio.eurBalance).isEqualTo(1000.0)
        assertThat(submissionPort.lastMarketRequest).isNotNull
        assertThat(submissionPort.lastMarketRequest?.attachedTriggerBracketGtc?.stopTriggerPrice).isEqualTo("64025")
        assertThat(submissionPort.lastStopRequest).isNull()
    }

    @Test
    fun `applySignal attaches short protective stop above market for normal sell entry`() {
        val submissionPort = CapturingOrderSubmissionPort()
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderSubmissionPort = submissionPort,
                snapshotPort =
                    sequenceSnapshotPort(
                        listOf(
                            snapshotWithPosition(positionAmt = 0.0),
                            snapshotWithPosition(positionAmt = -0.0004),
                        ),
                    ),
                marketRulesPort = fixedMarketRulesPort(baseIncrement = "0.0001", baseMinSize = "0.0001"),
            )

        service.applySignal(
            baseRequest(signal = TradeSignal.WOULD_SELL).copy(
                dryRunEnabled = false,
                tpSlExchangeSyncEnabled = true,
                requireExchangeStopLoss = true,
                stopLossPercent = 1.5,
            ),
        )

        assertThat(submissionPort.lastMarketRequest?.side).isEqualTo("SELL")
        assertThat(submissionPort.lastMarketRequest?.attachedTriggerBracketGtc?.stopTriggerPrice).isEqualTo("65975")
        assertThat(submissionPort.lastStopRequest).isNull()
    }

    @Test
    fun `applySignal does not attach stop when exchange sync is disabled`() {
        val submissionPort = CapturingOrderSubmissionPort()
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderSubmissionPort = submissionPort,
                snapshotPort = fixedSnapshotPort(),
                marketRulesPort = fixedMarketRulesPort(baseIncrement = "0.0001", baseMinSize = "0.0001"),
            )

        service.applySignal(
            baseRequest(signal = TradeSignal.WOULD_BUY).copy(
                dryRunEnabled = false,
                tpSlExchangeSyncEnabled = false,
                requireExchangeStopLoss = true,
                stopLossPercent = 1.5,
            ),
        )

        assertThat(submissionPort.lastMarketRequest?.attachedTriggerBracketGtc).isNull()
        assertThat(submissionPort.lastStopRequest).isNull()
    }

    @Test
    fun `applySignal submits protective stop for STOP_UPDATE intent when exchange sync enabled`() {
        val repository = InMemoryOrderIntentRepository()
        val submissionPort = CapturingOrderSubmissionPort()
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderIntentRepository = repository,
                orderSubmissionPort = submissionPort,
                snapshotPort = fixedSnapshotPort(),
            )

        val result =
            service.applySignal(
                baseRequest(signal = TradeSignal.WOULD_SELL).copy(
                    dryRunEnabled = false,
                    executionIntent = FuturesExecutionIntent.STOP_UPDATE,
                    stopTriggerPrice = 64000.0,
                    tpSlExchangeSyncEnabled = true,
                ),
            )

        assertThat(result.portfolio.eurBalance).isEqualTo(1000.0)
        assertThat(submissionPort.lastStopRequest).isNotNull
        assertThat(submissionPort.lastStopRequest?.stopPrice).isEqualTo("64000")
        assertThat(repository.last()?.status).isEqualTo(OrderIntentStatus.SUBMITTED)
    }

    @Test
    fun `applySignal cancels existing protective stop before submitting replacement`() {
        val submissionPort =
            CapturingOrderSubmissionPort().apply {
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "stp-old",
                            productId = "BTC-PERP-INTX",
                            side = "SELL",
                            orderType = "STOP_LIMIT",
                            status = "OPEN",
                        ),
                    )
            }
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderSubmissionPort = submissionPort,
                snapshotPort = fixedSnapshotPort(),
            )

        service.applySignal(
            baseRequest(signal = TradeSignal.WOULD_SELL).copy(
                dryRunEnabled = false,
                executionIntent = FuturesExecutionIntent.STOP_UPDATE,
                stopTriggerPrice = 64000.0,
                tpSlExchangeSyncEnabled = true,
            ),
        )

        assertThat(submissionPort.cancelCalls).containsExactly(listOf("stp-old"))
        assertThat(submissionPort.lastStopRequest).isNotNull
    }

    @Test
    fun `applySignal aborts protective stop update when existing stop cancel fails`() {
        val submissionPort =
            CapturingOrderSubmissionPort().apply {
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "stp-old",
                            productId = "BTC-PERP-INTX",
                            side = "SELL",
                            orderType = "STOP_LIMIT",
                            status = "OPEN",
                        ),
                    )
                cancelShouldFail = true
            }
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderSubmissionPort = submissionPort,
                snapshotPort = fixedSnapshotPort(),
            )

        service.applySignal(
            baseRequest(signal = TradeSignal.WOULD_SELL).copy(
                dryRunEnabled = false,
                executionIntent = FuturesExecutionIntent.STOP_UPDATE,
                stopTriggerPrice = 64000.0,
                tpSlExchangeSyncEnabled = true,
            ),
        )

        assertThat(submissionPort.cancelCalls).containsExactly(listOf("stp-old"))
        assertThat(submissionPort.lastStopRequest).isNull()
    }

    @Test
    fun `applySignal does not run initial stop sync for opposite-signal lifecycle close`() {
        val repository = InMemoryOrderIntentRepository()
        val submissionPort = CapturingOrderSubmissionPort()
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderIntentRepository = repository,
                orderSubmissionPort = submissionPort,
                snapshotPort = fixedSnapshotPort(),
            )

        service.applySignal(
            baseRequest(signal = TradeSignal.WOULD_SELL).copy(
                dryRunEnabled = false,
                tpSlExchangeSyncEnabled = true,
                requireExchangeStopLoss = true,
                stopLossPercent = 1.5,
                executionIntent = FuturesExecutionIntent.LIFECYCLE_CLOSE,
                executionApproval = FuturesExecutionApproval.LIFECYCLE_CLOSE_APPROVED,
            ),
        )

        assertThat(submissionPort.lastStopRequest).isNull()
    }

    @Test
    fun `applySignal reconciles missing protective stop during normal cycle`() {
        val submissionPort = CapturingOrderSubmissionPort()
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderSubmissionPort = submissionPort,
                snapshotPort = fixedSnapshotPort(),
            )

        service.applySignal(
            baseRequest(signal = TradeSignal.HOLD).copy(
                dryRunEnabled = false,
                tpSlExchangeSyncEnabled = true,
                requireExchangeStopLoss = true,
                stopLossPercent = 1.5,
            ),
        )

        assertThat(submissionPort.lastMarketRequest).isNull()
        assertThat(submissionPort.lastStopRequest).isNotNull
    }

    @Test
    fun `applySignal skips stop reconciliation when protective stop already exists`() {
        val submissionPort =
            CapturingOrderSubmissionPort().apply {
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "existing-stop",
                            productId = "BTC-PERP-INTX",
                            side = "SELL",
                            orderType = "STOP_LIMIT",
                            status = "OPEN",
                        ),
                    )
            }
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderSubmissionPort = submissionPort,
                snapshotPort = fixedSnapshotPort(),
            )

        service.applySignal(
            baseRequest(signal = TradeSignal.HOLD).copy(
                dryRunEnabled = false,
                tpSlExchangeSyncEnabled = true,
                requireExchangeStopLoss = true,
                stopLossPercent = 1.5,
            ),
        )

        assertThat(submissionPort.lastMarketRequest).isNull()
        assertThat(submissionPort.lastStopRequest).isNull()
        assertThat(submissionPort.cancelCalls).isEmpty()
    }

    @Test
    fun `applySignal does not auto-route opposite signal to lifecycle close intent`() {
        val submissionPort = CapturingOrderSubmissionPort()
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderSubmissionPort = submissionPort,
                snapshotPort =
                    sequenceSnapshotPort(
                        listOf(
                            snapshotWithPosition(positionAmt = -0.0002),
                            snapshotWithPosition(positionAmt = -0.0002),
                            snapshotWithPosition(positionAmt = -0.0002),
                        ),
                    ),
            )

        service.applySignal(
            baseRequest(signal = TradeSignal.WOULD_BUY).copy(
                dryRunEnabled = false,
                tpSlExchangeSyncEnabled = true,
            ),
        )

        assertThat(submissionPort.lastMarketRequest).isNotNull
        assertThat(submissionPort.lastMarketRequest?.side).isEqualTo("BUY")
        assertThat(submissionPort.lastMarketRequest?.baseSize?.toDouble()).isGreaterThan(0.0002)
    }

    @Test
    fun `applySignal lifecycle close bypasses blocked entry risk when explicitly approved`() {
        val submissionPort = CapturingOrderSubmissionPort()
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderSubmissionPort = submissionPort,
                snapshotPort =
                    sequenceSnapshotPort(
                        listOf(
                            snapshotWithPosition(positionAmt = -0.0002),
                            snapshotWithPosition(positionAmt = -0.0002),
                            snapshotWithPosition(positionAmt = -0.0002),
                        ),
                    ),
            )

        service.applySignal(
            baseRequest(
                signal = TradeSignal.WOULD_BUY,
                riskDecision = RiskDecision(approved = false, reason = "Trend stability guard blocked buy"),
            ).copy(
                dryRunEnabled = false,
                executionIntent = FuturesExecutionIntent.LIFECYCLE_CLOSE,
                executionApproval = FuturesExecutionApproval.LIFECYCLE_CLOSE_APPROVED,
            ),
        )

        assertThat(submissionPort.lastMarketRequest).isNotNull
        assertThat(submissionPort.lastMarketRequest?.side).isEqualTo("BUY")
    }

    @Test
    fun `applySignal partial tp on short caps buy size to open position`() {
        val submissionPort = CapturingOrderSubmissionPort()
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderSubmissionPort = submissionPort,
                snapshotPort = sequenceSnapshotPort(listOf(snapshotWithPosition(positionAmt = -0.0002))),
            )

        service.applySignal(
            baseRequest(signal = TradeSignal.WOULD_BUY).copy(
                dryRunEnabled = false,
                executionIntent = FuturesExecutionIntent.PARTIAL_TP,
                tradeAllocationPercent = 50.0,
                maxNotionalEuro = 10_000.0,
            ),
        )

        assertThat(submissionPort.lastMarketRequest).isNotNull
        assertThat(submissionPort.lastMarketRequest?.side).isEqualTo("BUY")
        assertThat(submissionPort.lastMarketRequest?.baseSize?.toDouble()).isEqualTo(0.0001)
    }

    @Test
    fun `applySignal partial tp on long caps sell size to open position`() {
        val submissionPort = CapturingOrderSubmissionPort()
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderSubmissionPort = submissionPort,
                snapshotPort = sequenceSnapshotPort(listOf(snapshotWithPosition(positionAmt = 0.0002))),
            )

        service.applySignal(
            baseRequest(signal = TradeSignal.WOULD_SELL).copy(
                dryRunEnabled = false,
                executionIntent = FuturesExecutionIntent.PARTIAL_TP,
                tradeAllocationPercent = 50.0,
                maxNotionalEuro = 10_000.0,
            ),
        )

        assertThat(submissionPort.lastMarketRequest).isNotNull
        assertThat(submissionPort.lastMarketRequest?.side).isEqualTo("SELL")
        assertThat(submissionPort.lastMarketRequest?.baseSize?.toDouble()).isEqualTo(0.0001)
    }

    @Test
    fun `applySignal skips partial tp when rounded close would leave dust remainder`() {
        val submissionPort = CapturingOrderSubmissionPort()
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderSubmissionPort = submissionPort,
                snapshotPort = sequenceSnapshotPort(listOf(snapshotWithPosition(positionAmt = -0.00015))),
                marketRulesPort =
                    fixedMarketRulesPort(
                        baseIncrement = "0.0001",
                        baseMinSize = "0.0001",
                    ),
            )

        val result =
            service.applySignal(
                baseRequest(signal = TradeSignal.WOULD_BUY).copy(
                    dryRunEnabled = false,
                    executionIntent = FuturesExecutionIntent.PARTIAL_TP,
                    tradeAllocationPercent = 50.0,
                    maxNotionalEuro = 10_000.0,
                ),
            )

        assertThat(submissionPort.lastMarketRequest).isNull()
        assertThat(result.futuresPartialTpSkippedSmallPosition).isTrue()
    }

    @Test
    fun `applySignal skips lifecycle close when lifecycle approval is missing`() {
        val submissionPort = CapturingOrderSubmissionPort()
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderSubmissionPort = submissionPort,
                snapshotPort = fixedSnapshotPort(),
            )

        service.applySignal(
            baseRequest(
                signal = TradeSignal.WOULD_SELL,
                riskDecision = RiskDecision(approved = false, reason = "blocked"),
            ).copy(
                dryRunEnabled = false,
                executionIntent = FuturesExecutionIntent.LIFECYCLE_CLOSE,
                executionApproval = FuturesExecutionApproval.ENTRY_REJECTED,
            ),
        )

        assertThat(submissionPort.lastMarketRequest).isNull()
    }

    @Test
    fun `applySignal cancels stale protective stops after close to flat`() {
        val submissionPort =
            CapturingOrderSubmissionPort().apply {
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "stale-buy",
                            productId = "BTC-PERP-INTX",
                            side = "BUY",
                            orderType = "STOP_LIMIT",
                            status = "OPEN",
                        ),
                        CoinbaseOpenOrderSummary(
                            orderId = "stale-sell",
                            productId = "BTC-PERP-INTX",
                            side = "SELL",
                            orderType = "STOP_LIMIT",
                            status = "OPEN",
                        ),
                    )
            }
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient = fakeExecutionClient(FakeHttpResponse(200, """{"success":true}""")),
                orderSubmissionPort = submissionPort,
                snapshotPort =
                    sequenceSnapshotPort(
                        listOf(
                            snapshotWithPosition(positionAmt = -0.0002),
                            snapshotWithPosition(positionAmt = 0.0),
                        ),
                    ),
            )

        service.applySignal(
            baseRequest(signal = TradeSignal.WOULD_BUY).copy(
                dryRunEnabled = false,
                tpSlExchangeSyncEnabled = true,
                executionIntent = FuturesExecutionIntent.LIFECYCLE_CLOSE,
                executionApproval = FuturesExecutionApproval.LIFECYCLE_CLOSE_APPROVED,
            ),
        )

        assertThat(submissionPort.cancelCalls).isNotEmpty()
        assertThat(submissionPort.cancelCalls.any { ids -> ids.contains("stale-buy") && ids.contains("stale-sell") }).isTrue()
    }

    @Test
    fun `applySignal returns no-op when risk is not approved`() {
        val service = service(orderSubmitEnabled = false)
        val result = service.applySignal(baseRequest(riskDecision = RiskDecision(approved = false, reason = "blocked")))
        assertThat(result.portfolio.eurBalance).isEqualTo(1000.0)
    }

    @Test
    fun `applySignal returns no-op for hold signal`() {
        val service = service(orderSubmitEnabled = false)
        val result = service.applySignal(baseRequest(signal = TradeSignal.HOLD))
        assertThat(result.portfolio.eurBalance).isEqualTo(1000.0)
    }

    @Test
    fun `applySignal submits BUY when enabled and non-dry`() {
        val repository = InMemoryOrderIntentRepository()
        val service =
            service(
                orderSubmitEnabled = true,
                orderExecutionClient =
                    fakeExecutionClient(
                        FakeHttpResponse(200, """{"success":true,"success_response":{"order_id":"o-1"}}"""),
                    ),
                orderIntentRepository = repository,
            )
        service.applySignal(
            baseRequest(signal = TradeSignal.WOULD_BUY)
                .copy(
                    dryRunEnabled = false,
                    initialStopLossPercent = 0.9,
                    initialStopReason = "RANGE_DRIFT_CONTINUATION",
                ),
        )
        val intent = repository.last()!!
        assertThat(intent.side.name).isEqualTo("BUY")
        assertThat(intent.status).isEqualTo(OrderIntentStatus.SUBMITTED)
        assertThat(intent.initialStopLossPercent).isEqualTo(0.9)
        assertThat(intent.initialStopReason).isEqualTo("RANGE_DRIFT_CONTINUATION")
    }

    @Test
    fun `applySignal submits SELL when enabled and non-dry`() {
        val repository = InMemoryOrderIntentRepository()
        val service =
            service(
                orderSubmitEnabled = true,
                orderExecutionClient =
                    fakeExecutionClient(
                        FakeHttpResponse(200, """{"success":true,"success_response":{"order_id":"o-2"}}"""),
                    ),
                orderIntentRepository = repository,
            )
        service.applySignal(baseRequest(signal = TradeSignal.WOULD_SELL).copy(dryRunEnabled = false))
        val intent = repository.last()!!
        assertThat(intent.side.name).isEqualTo("SELL")
        assertThat(intent.status).isEqualTo(OrderIntentStatus.SUBMITTED)
    }

    @Test
    fun `applySignal captures real execution cost when enabled and order is filled`() {
        val repository = InMemoryOrderIntentRepository()
        val costRepository = InMemoryRealExecutionCostRepository()
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient =
                    fakeExecutionClient(
                        FakeHttpResponse(200, """{"success":true,"success_response":{"order_id":"o-3"}}"""),
                        FakeHttpResponse(
                            200,
                            """
                            {
                              "order": {
                                "order_id": "o-3",
                                "status": "FILLED",
                                "filled_size": "0.0002",
                                "average_filled_price": "65100.0",
                                "total_fees": "0.01302",
                                "fee_currency": "USDC"
                              }
                            }
                            """.trimIndent(),
                        ),
                    ),
                orderIntentRepository = repository,
                realExecutionCostRepository = costRepository,
                realCostCaptureEnabled = true,
            )

        service.applySignal(baseRequest(signal = TradeSignal.WOULD_BUY).copy(dryRunEnabled = false))

        val captured = costRepository.last()
        assertThat(captured).isNotNull
        assertThat(captured?.orderId).isEqualTo("o-3")
        assertThat(captured?.filledQuantity).isEqualTo(0.0002)
        assertThat(captured?.averageFillPrice).isEqualTo(65100.0)
        assertThat(captured?.feeAmount).isEqualTo(0.01302)
        assertThat(captured?.lifecycleStage).isEqualTo(FuturesExecutionIntent.NORMAL_ENTRY.name)
    }

    @Test
    fun `retryDeferredRealCostCapture captures submitted filled order on later cycle`() {
        val intentRepository = InMemoryOrderIntentRepository()
        val costRepository = InMemoryRealExecutionCostRepository()
        val now = Instant.now()
        val createdAt = now.minusSeconds(120).toString()
        val submittedIntent =
            submittedFuturesIntent(
                createdAt = createdAt,
                orderId = "o-retry-1",
                price = 65000.0,
                quantity = 0.0002,
            )
        intentRepository.save(submittedIntent)
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient =
                    fakeExecutionClient(
                        FakeHttpResponse(
                            200,
                            """
                            {
                              "order": {
                                "order_id": "o-retry-1",
                                "status": "FILLED",
                                "filled_size": "0.0002",
                                "average_filled_price": "65010.0",
                                "total_fees": "0.01300",
                                "fee_currency": "USDC"
                              }
                            }
                            """.trimIndent(),
                        ),
                    ),
                orderIntentRepository = intentRepository,
                realExecutionCostRepository = costRepository,
                realCostCaptureEnabled = true,
            )

        service.retryDeferredRealCostCapture("BTCEUR")

        val captured = costRepository.last()
        assertThat(captured).isNotNull
        assertThat(captured?.orderId).isEqualTo("o-retry-1")
    }

    @Test
    fun `retryDeferredRealCostCapture preserves lifecycle close stage from persisted intent`() {
        val intentRepository = InMemoryOrderIntentRepository()
        val costRepository = InMemoryRealExecutionCostRepository()
        val now = Instant.now()
        val createdAt = now.minusSeconds(120).toString()
        val submittedIntent =
            submittedFuturesIntent(
                createdAt = createdAt,
                orderId = "o-lifecycle-close",
                price = 66265.5,
                quantity = 0.0011,
                riskReason = "Lifecycle close approved (risk-reducing action)",
            )
        intentRepository.save(submittedIntent)
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient =
                    fakeExecutionClient(
                        FakeHttpResponse(
                            200,
                            """
                            {
                              "order": {
                                "order_id": "o-lifecycle-close",
                                "status": "FILLED",
                                "filled_size": "0.0011",
                                "average_filled_price": "66320.9",
                                "total_fees": "0.02180",
                                "fee_currency": "USDC"
                              }
                            }
                            """.trimIndent(),
                        ),
                    ),
                orderIntentRepository = intentRepository,
                realExecutionCostRepository = costRepository,
                realCostCaptureEnabled = true,
            )

        service.retryDeferredRealCostCapture("BTCEUR")

        val captured = costRepository.last()
        assertThat(captured).isNotNull
        assertThat(captured?.orderId).isEqualTo("o-lifecycle-close")
        assertThat(captured?.lifecycleStage).isEqualTo(FuturesExecutionIntent.LIFECYCLE_CLOSE.name)
    }

    @Test
    fun `applySignal skips when intx margin limit is reached`() {
        val service =
            CoinbaseIntxPerpFuturesLiveExecutionService(
                readOnlyClient = fakeReadOnlyClient(),
                orderSubmitEnabled = true,
                orderExecutionClient =
                    fakeExecutionClient(
                        FakeHttpResponse(200, """{"success":true,"success_response":{"order_id":"o-3"}}"""),
                    ),
                orderIntentRepository = InMemoryOrderIntentRepository(),
                marginLimitReachedProvider = { true },
            )
        val result = service.applySignal(baseRequest(signal = TradeSignal.WOULD_BUY).copy(dryRunEnabled = false))
        assertThat(result.portfolio.eurBalance).isEqualTo(1000.0)
    }

    private fun service(
        orderSubmitEnabled: Boolean,
        orderExecutionClient: CoinbaseOrderExecutionClient? = null,
        orderIntentRepository: OrderIntentRepository? = null,
    ): CoinbaseIntxPerpFuturesLiveExecutionService =
        CoinbaseIntxPerpFuturesLiveExecutionService(
            readOnlyClient = fakeReadOnlyClient(),
            orderSubmitEnabled = orderSubmitEnabled,
            orderExecutionClient = orderExecutionClient,
            orderIntentRepository = orderIntentRepository,
        )

    private fun fixedSnapshotPort(): CoinbaseIntxSnapshotPort =
        object : CoinbaseIntxSnapshotPort {
            override fun fetchAccountSnapshot(): FuturesLiveExecutionService.AccountSnapshot = snapshotWithPosition(positionAmt = 0.0004)
        }

    private fun sequenceSnapshotPort(snapshots: List<FuturesLiveExecutionService.AccountSnapshot>): CoinbaseIntxSnapshotPort =
        object : CoinbaseIntxSnapshotPort {
            private var index = 0

            override fun fetchAccountSnapshot(): FuturesLiveExecutionService.AccountSnapshot =
                snapshots.getOrElse(index++) { snapshots.last() }
        }

    private fun fixedMarketRulesPort(
        baseIncrement: String,
        baseMinSize: String,
    ): CoinbaseIntxMarketRulesPort =
        object : CoinbaseIntxMarketRulesPort {
            override fun fetchProductRules(productId: String): CoinbaseProductRules =
                CoinbaseProductRules(
                    productId = productId,
                    baseCurrencyId = "BTC",
                    quoteCurrencyId = "USDC",
                    baseIncrement = baseIncrement,
                    quoteIncrement = "0.1",
                    quoteMinSize = null,
                    quoteMaxSize = null,
                    baseMinSize = baseMinSize,
                    baseMaxSize = null,
                    status = "online",
                )
        }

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
                            symbol = "BTC-PERP-INTX",
                            positionAmt = positionAmt,
                            entryPrice = 65000.0,
                            unrealizedPnl = 0.0,
                            leverage = 2,
                        ),
                    )
                },
        )

    private fun baseRequest(
        signal: TradeSignal = TradeSignal.WOULD_BUY,
        riskDecision: RiskDecision = RiskDecision(approved = true, reason = "ok"),
    ): FuturesLiveExecutionService.Request =
        FuturesLiveExecutionService.Request(
            symbol = "BTC-PERP-INTX",
            dryRunEnabled = true,
            portfolio =
                PaperPortfolio(
                    eurBalance = 1000.0,
                    btcBalance = 0.0,
                    initialEurBalance = 1000.0,
                    lastPrice = 65000.0,
                    portfolioValue = 1000.0,
                    pnl = 0.0,
                ),
            signal = signal,
            riskDecision = riskDecision,
            latestPrice = 65000.0,
            tradeAllocationPercent = 20.0,
            tradingFeePercent = 0.1,
            slippagePercent = 0.05,
            maxLeverage = 2.0,
            requireExchangeStopLoss = true,
            stopLossPercent = 1.5,
            maxNotionalEuro = 200.0,
            maxDailyLossEuro = 25.0,
        )

    private fun submittedFuturesIntent(
        createdAt: String,
        orderId: String,
        price: Double,
        quantity: Double,
        riskReason: String = "Signal approved by risk engine",
    ): OrderIntent =
        OrderIntent(
            intentId = "BTCEUR#$createdAt#BUY",
            sourceDecisionTimestamp = createdAt,
            symbol = "BTCEUR",
            strategyVersion = "FUTURES_LIVE",
            experimentName = null,
            executionMode = com.banjii.bot.model.ExecutionMode.FUTURES_LIVE,
            side = com.banjii.bot.model.OrderSide.BUY,
            estimatedPrice = price,
            requestedTradeAllocationPercent = 20.0,
            estimatedNotionalEur = price * quantity,
            estimatedQuantityBtc = quantity,
            riskApproved = true,
            strategyReason = "INTX PERP futures live execution signal WOULD_BUY",
            riskReason = riskReason,
            status = OrderIntentStatus.SUBMITTED,
            statusReason = "Submitted to Coinbase INTX PERP. orderId=$orderId",
            createdAt = createdAt,
            updatedAt = Instant.parse(createdAt).plusSeconds(1).toString(),
        )

    private fun fakeReadOnlyClient(): CoinbaseReadOnlyClient =
        CoinbaseReadOnlyClient(
            apiKey = "key",
            rawSecret = TEST_PEM,
        )

    private fun fakeExecutionClient(vararg responses: FakeHttpResponse): CoinbaseOrderExecutionClient =
        CoinbaseOrderExecutionClient(
            apiKey = "key",
            rawSecret = TEST_PEM,
            httpClient = SequencedFakeHttpClient(responses.toList()),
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

    private class InMemoryRealExecutionCostRepository : RealExecutionCostRepository {
        private val records = mutableListOf<RealExecutionCostRecord>()

        override fun save(record: RealExecutionCostRecord) {
            records += record
        }

        override fun findByOrderId(orderId: String): RealExecutionCostRecord? = records.lastOrNull { it.orderId == orderId }

        override fun findByIntentId(intentId: String): RealExecutionCostRecord? = records.lastOrNull { it.intentId == intentId }

        fun last(): RealExecutionCostRecord? = records.lastOrNull()
    }

    private class SequencedFakeHttpClient(private val responses: List<FakeHttpResponse>) : HttpClient() {
        private var index = 0

        override fun <T : Any?> send(
            request: HttpRequest?,
            responseBodyHandler: HttpResponse.BodyHandler<T>?,
        ): HttpResponse<T> {
            @Suppress("UNCHECKED_CAST")
            return responses.getOrElse(index++) { responses.last() } as HttpResponse<T>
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

        override fun sslContext(): SSLContext = SSLContext.getInstance("TLS").also { it.init(null, null, SecureRandom()) }

        override fun sslParameters(): SSLParameters = SSLParameters()

        override fun authenticator(): Optional<java.net.Authenticator> = Optional.empty()

        override fun version(): Version = Version.HTTP_1_1

        override fun executor(): Optional<Executor> = Optional.empty()
    }

    private class CapturingOrderSubmissionPort : CoinbaseIntxOrderSubmissionPort {
        var lastMarketRequest: CoinbaseCreateOrderRequest? = null
        var lastStopRequest: CoinbaseCreateStopOrderRequest? = null
        var lastEditRequest: CoinbaseEditStopOrderRequest? = null
        var openOrders: List<CoinbaseOpenOrderSummary> = emptyList()
        var cancelCalls: MutableList<List<String>> = mutableListOf()
        var cancelShouldFail: Boolean = false

        override fun createMarketOrder(request: CoinbaseCreateOrderRequest) =
            CoinbaseCreateOrderResult(
                success = true,
                orderId = "mkt-1",
                errorMessage = null,
            ).also { lastMarketRequest = request }

        override fun createStopOrder(request: CoinbaseCreateStopOrderRequest) =
            CoinbaseCreateOrderResult(
                success = true,
                orderId = "stp-1",
                errorMessage = null,
            ).also { lastStopRequest = request }

        override fun editStopOrder(request: CoinbaseEditStopOrderRequest) =
            CoinbaseCreateOrderResult(
                success = true,
                orderId = request.orderId,
                errorMessage = null,
            ).also { lastEditRequest = request }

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

    private data class FakeHttpResponse(private val status: Int, private val payload: String) : HttpResponse<String> {
        override fun statusCode(): Int = status

        override fun body(): String = payload

        override fun request(): HttpRequest = HttpRequest.newBuilder().uri(URI.create("https://example.com")).build()

        override fun previousResponse(): Optional<HttpResponse<String>> = Optional.empty()

        override fun headers(): HttpHeaders = HttpHeaders.of(emptyMap()) { _, _ -> true }

        override fun uri(): URI = URI.create("https://example.com")

        override fun version(): HttpClient.Version = HttpClient.Version.HTTP_1_1

        override fun sslSession(): Optional<SSLSession> = Optional.empty()
    }

    private companion object {
        val TEST_PEM =
            """
            -----BEGIN EC PRIVATE KEY-----
            MHcCAQEEIPVTjC9x9MMrQKjMnX7sA6k6n2lT5wMZ0hQzU9fD0sDyoAoGCCqGSM49
            AwEHoUQDQgAEOYx0R2kQ6n4kqJH4udv0C8JqJ9qzW2cX5vQ5o2gkxWJp1lBIVK3W
            2sNQ0wK7b8p9qJv3jM7oW3o8JfDg9b9h9Q==
            -----END EC PRIVATE KEY-----
            """.trimIndent()
    }
}
