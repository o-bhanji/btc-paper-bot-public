package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseOrderExecutionClient
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import com.banjii.bot.model.RealExecutionCostRecord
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
import java.util.Optional
import java.util.concurrent.Executor
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession

class CoinbaseIntxRealExecutionCostCaptureServiceTest {
    @Test
    fun `capture skips save when orderId already exists`() {
        val repository = InMemoryRealExecutionCostRepository()
        val service =
            CoinbaseIntxRealExecutionCostCaptureService(
                enabled = true,
                orderExecutionClient =
                    CoinbaseOrderExecutionClient(
                        apiKey = "key",
                        rawSecret = TEST_PEM,
                        httpClient =
                            fakeHttpClient(
                                status = 200,
                                body =
                                    """
                                    {
                                      "order": {
                                        "order_id": "o-dup",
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
                orderIntentRepository = InMemoryOrderIntentRepository(),
                realExecutionCostRepository = repository,
            )
        val existing =
            RealExecutionCostRecord(
                recordId = "existing-record",
                intentId = "existing-intent",
                orderId = "o-dup",
                symbol = "BTCEUR",
                executionMode = ExecutionMode.FUTURES_LIVE,
                lifecycleStage = FuturesExecutionIntent.NORMAL_ENTRY.name,
                side = OrderSide.BUY,
                referencePrice = 65000.0,
                averageFillPrice = 65100.0,
                filledQuantity = 0.0002,
                feeAmount = 0.01302,
                feeCurrency = "USDC",
                slippageBps = 15.0,
                effectiveFeePercent = 0.03,
                allInCostPercent = 0.0315,
                capturedAt = "2026-05-29T00:00:00Z",
                sourceDecisionTimestamp = "2026-05-29T00:00:00Z",
            )
        repository.save(existing)

        val outcome =
            service.capture(
                intent = sampleIntent(),
                executionIntent = FuturesExecutionIntent.NORMAL_ENTRY,
                orderId = "o-dup",
            )

        assertThat(outcome).isEqualTo(CoinbaseIntxRealExecutionCostCaptureService.CaptureOutcome.SKIPPED)
        assertThat(repository.records()).hasSize(1)
        assertThat(repository.last()?.recordId).isEqualTo("existing-record")
    }

    @Test
    fun `capture saves record when historical order is filled`() {
        val repository = InMemoryRealExecutionCostRepository()
        val service =
            CoinbaseIntxRealExecutionCostCaptureService(
                enabled = true,
                orderExecutionClient =
                    CoinbaseOrderExecutionClient(
                        apiKey = "key",
                        rawSecret = TEST_PEM,
                        httpClient =
                            fakeHttpClient(
                                status = 200,
                                body =
                                    """
                                    {
                                      "order": {
                                        "order_id": "o-1",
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
                orderIntentRepository = InMemoryOrderIntentRepository(),
                realExecutionCostRepository = repository,
            )

        service.capture(
            intent = sampleIntent(),
            executionIntent = FuturesExecutionIntent.NORMAL_ENTRY,
            orderId = "o-1",
        )

        val record = repository.last()
        assertThat(record).isNotNull
        assertThat(record?.orderId).isEqualTo("o-1")
        assertThat(record?.feeAmount).isEqualTo(0.01302)
        assertThat(record?.filledQuantity).isEqualTo(0.0002)
        assertThat(record?.averageFillPrice).isEqualTo(65100.0)
        assertThat(record?.lifecycleStage).isEqualTo(FuturesExecutionIntent.NORMAL_ENTRY.name)
        assertThat(record?.recordId).startsWith("rec-")
        assertThat(record?.recordId).hasSize(68)
    }

    @Test
    fun `capture does nothing when feature is disabled`() {
        val repository = InMemoryRealExecutionCostRepository()
        val service =
            CoinbaseIntxRealExecutionCostCaptureService(
                enabled = false,
                orderExecutionClient = null,
                orderIntentRepository = null,
                realExecutionCostRepository = repository,
            )

        service.capture(
            intent = sampleIntent(),
            executionIntent = FuturesExecutionIntent.NORMAL_ENTRY,
            orderId = "o-1",
        )

        assertThat(repository.last()).isNull()
    }

    @Test
    fun `capture does nothing when order has no fills yet`() {
        val repository = InMemoryRealExecutionCostRepository()
        val service =
            CoinbaseIntxRealExecutionCostCaptureService(
                enabled = true,
                orderExecutionClient =
                    CoinbaseOrderExecutionClient(
                        apiKey = "key",
                        rawSecret = TEST_PEM,
                        httpClient =
                            fakeHttpClient(
                                status = 200,
                                body =
                                    """
                                    {
                                      "order": {
                                        "order_id": "o-2",
                                        "status": "OPEN",
                                        "filled_size": "0",
                                        "average_filled_price": null
                                      }
                                    }
                                    """.trimIndent(),
                            ),
                    ),
                orderIntentRepository = InMemoryOrderIntentRepository(),
                realExecutionCostRepository = repository,
            )

        service.capture(
            intent = sampleIntent(),
            executionIntent = FuturesExecutionIntent.NORMAL_ENTRY,
            orderId = "o-2",
        )

        assertThat(repository.last()).isNull()
    }

    private fun sampleIntent(): OrderIntent =
        OrderIntent(
            intentId = "BTCEUR#2026-05-29T00:00:00Z#BUY",
            sourceDecisionTimestamp = "2026-05-29T00:00:00Z",
            symbol = "BTCEUR",
            strategyVersion = "FUTURES_LIVE",
            experimentName = null,
            executionMode = ExecutionMode.FUTURES_LIVE,
            side = OrderSide.BUY,
            estimatedPrice = 65000.0,
            requestedTradeAllocationPercent = 20.0,
            estimatedNotionalEur = 13.0,
            estimatedQuantityBtc = 0.0002,
            riskApproved = true,
            strategyReason = "signal WOULD_BUY",
            riskReason = "approved",
            status = OrderIntentStatus.SUBMITTED,
            statusReason = "submitted",
            createdAt = "2026-05-29T00:00:00Z",
            updatedAt = "2026-05-29T00:00:00Z",
        )

    @Test
    fun `capture updates intent status to filled`() {
        val repository = InMemoryRealExecutionCostRepository()
        val intentRepository = InMemoryOrderIntentRepository()
        val intent = sampleIntent()
        intentRepository.save(intent)
        val service =
            CoinbaseIntxRealExecutionCostCaptureService(
                enabled = true,
                orderExecutionClient =
                    CoinbaseOrderExecutionClient(
                        apiKey = "key",
                        rawSecret = TEST_PEM,
                        httpClient =
                            fakeHttpClient(
                                status = 200,
                                body =
                                    """
                                    {
                                      "order": {
                                        "order_id": "o-filled",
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
                orderIntentRepository = intentRepository,
                realExecutionCostRepository = repository,
            )

        service.capture(
            intent = intent,
            executionIntent = FuturesExecutionIntent.NORMAL_ENTRY,
            orderId = "o-filled",
        )

        val updated = intentRepository.findByIntentId(intent.intentId)
        assertThat(updated?.status).isEqualTo(OrderIntentStatus.FILLED)
    }

    @Test
    fun `capture updates intent status to partially filled when fill qty is below estimate`() {
        val repository = InMemoryRealExecutionCostRepository()
        val intentRepository = InMemoryOrderIntentRepository()
        val intent = sampleIntent()
        intentRepository.save(intent)
        val service =
            CoinbaseIntxRealExecutionCostCaptureService(
                enabled = true,
                orderExecutionClient =
                    CoinbaseOrderExecutionClient(
                        apiKey = "key",
                        rawSecret = TEST_PEM,
                        httpClient =
                            fakeHttpClient(
                                status = 200,
                                body =
                                    """
                                    {
                                      "order": {
                                        "order_id": "o-partial",
                                        "status": "FILLED",
                                        "filled_size": "0.0001",
                                        "average_filled_price": "65100.0",
                                        "total_fees": "0.00651",
                                        "fee_currency": "USDC"
                                      }
                                    }
                                    """.trimIndent(),
                            ),
                    ),
                orderIntentRepository = intentRepository,
                realExecutionCostRepository = repository,
            )

        service.capture(
            intent = intent,
            executionIntent = FuturesExecutionIntent.NORMAL_ENTRY,
            orderId = "o-partial",
        )

        val updated = intentRepository.findByIntentId(intent.intentId)
        assertThat(updated?.status).isEqualTo(OrderIntentStatus.PARTIALLY_FILLED)
    }

    private fun fakeHttpClient(
        status: Int,
        body: String,
    ): HttpClient =
        object : HttpClient() {
            override fun <T : Any?> send(
                request: HttpRequest?,
                responseBodyHandler: HttpResponse.BodyHandler<T>?,
            ): HttpResponse<T> {
                @Suppress("UNCHECKED_CAST")
                return FakeHttpResponse(status, body) as HttpResponse<T>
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

    private class InMemoryRealExecutionCostRepository : RealExecutionCostRepository {
        private val records = mutableListOf<RealExecutionCostRecord>()

        override fun save(record: RealExecutionCostRecord) {
            records += record
        }

        override fun findByOrderId(orderId: String): RealExecutionCostRecord? = records.lastOrNull { it.orderId == orderId }

        override fun findByIntentId(intentId: String): RealExecutionCostRecord? = records.lastOrNull { it.intentId == intentId }

        fun last(): RealExecutionCostRecord? = records.lastOrNull()

        fun records(): List<RealExecutionCostRecord> = records.toList()
    }

    private class InMemoryOrderIntentRepository : OrderIntentRepository {
        private val intents = linkedMapOf<String, OrderIntent>()

        override fun save(intent: OrderIntent) {
            intents[intent.intentId] = intent
        }

        override fun findByIntentId(intentId: String): OrderIntent? = intents[intentId]

        override fun findAll(symbol: String): List<OrderIntent> = intents.values.filter { it.symbol == symbol }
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
