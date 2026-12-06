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
import java.time.Instant
import java.util.Optional
import java.util.concurrent.Executor
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession

class CoinbaseIntxRealCostCoordinatorTest {
    @Test
    fun `captureSubmittedOrder captures filled submitted order immediately`() {
        val intentRepository = InMemoryOrderIntentRepository()
        val costRepository = InMemoryRealExecutionCostRepository()
        val intent = submittedFuturesIntent(orderId = "o-immediate")
        intentRepository.save(intent)
        val coordinator =
            coordinator(
                intentRepository = intentRepository,
                costRepository = costRepository,
                executionClient =
                    fakeExecutionClient(
                        filledOrderResponse(orderId = "o-immediate", filledSize = "0.0002"),
                    ),
            )

        coordinator.captureSubmittedOrder(
            intent = intent,
            executionIntent = FuturesExecutionIntent.NORMAL_ENTRY,
            orderId = "o-immediate",
        )

        val captured = costRepository.last()
        assertThat(captured).isNotNull
        assertThat(captured?.orderId).isEqualTo("o-immediate")
        assertThat(captured?.lifecycleStage).isEqualTo(FuturesExecutionIntent.NORMAL_ENTRY.name)
        assertThat(intentRepository.findByIntentId(intent.intentId)?.status).isEqualTo(OrderIntentStatus.FILLED)
    }

    @Test
    fun `retryDeferredRealCostCapture captures submitted filled order`() {
        val intentRepository = InMemoryOrderIntentRepository()
        val costRepository = InMemoryRealExecutionCostRepository()
        intentRepository.save(submittedFuturesIntent(orderId = "o-retry"))
        val coordinator =
            coordinator(
                intentRepository = intentRepository,
                costRepository = costRepository,
                executionClient =
                    fakeExecutionClient(
                        filledOrderResponse(orderId = "o-retry", filledSize = "0.0002"),
                    ),
            )

        coordinator.retryDeferredRealCostCapture(SYMBOL)

        val captured = costRepository.last()
        assertThat(captured).isNotNull
        assertThat(captured?.orderId).isEqualTo("o-retry")
        assertThat(captured?.lifecycleStage).isEqualTo(FuturesExecutionIntent.NORMAL_ENTRY.name)
    }

    @Test
    fun `retryDeferredRealCostCapture preserves lifecycle close stage from persisted intent`() {
        val intentRepository = InMemoryOrderIntentRepository()
        val costRepository = InMemoryRealExecutionCostRepository()
        intentRepository.save(
            submittedFuturesIntent(
                orderId = "o-close",
                riskReason = "Lifecycle close approved (risk-reducing action)",
            ),
        )
        val coordinator =
            coordinator(
                intentRepository = intentRepository,
                costRepository = costRepository,
                executionClient =
                    fakeExecutionClient(
                        filledOrderResponse(orderId = "o-close", filledSize = "0.0011"),
                    ),
            )

        coordinator.retryDeferredRealCostCapture(SYMBOL)

        assertThat(costRepository.last()?.lifecycleStage).isEqualTo(FuturesExecutionIntent.LIFECYCLE_CLOSE.name)
    }

    @Test
    fun `retryDeferredRealCostCapture skips existing cost record without order lookup`() {
        val intentRepository = InMemoryOrderIntentRepository()
        val costRepository = InMemoryRealExecutionCostRepository()
        val intent = submittedFuturesIntent(orderId = "o-existing")
        intentRepository.save(intent)
        costRepository.save(realCostRecord(intent = intent, orderId = "o-existing"))
        val coordinator =
            coordinator(
                intentRepository = intentRepository,
                costRepository = costRepository,
                executionClient = fakeExecutionClient(),
            )

        coordinator.retryDeferredRealCostCapture(SYMBOL)

        assertThat(costRepository.records()).hasSize(1)
    }

    @Test
    fun `retryDeferredRealCostCapture does nothing when disabled`() {
        val intentRepository = InMemoryOrderIntentRepository()
        val costRepository = InMemoryRealExecutionCostRepository()
        intentRepository.save(submittedFuturesIntent(orderId = "o-disabled"))
        val coordinator =
            coordinator(
                enabled = false,
                intentRepository = intentRepository,
                costRepository = costRepository,
                executionClient =
                    fakeExecutionClient(
                        filledOrderResponse(orderId = "o-disabled", filledSize = "0.0002"),
                    ),
            )

        coordinator.retryDeferredRealCostCapture(SYMBOL)

        assertThat(costRepository.last()).isNull()
    }

    private fun coordinator(
        enabled: Boolean = true,
        intentRepository: InMemoryOrderIntentRepository,
        costRepository: InMemoryRealExecutionCostRepository,
        executionClient: CoinbaseOrderExecutionClient,
    ): CoinbaseIntxRealCostCoordinator {
        val captureService =
            CoinbaseIntxRealExecutionCostCaptureService(
                enabled = enabled,
                orderExecutionClient = executionClient,
                orderIntentRepository = intentRepository,
                realExecutionCostRepository = costRepository,
            )
        return CoinbaseIntxRealCostCoordinator(
            enabled = enabled,
            captureService = captureService,
            orderIntentRepository = intentRepository,
            realExecutionCostRepository = costRepository,
        )
    }

    private fun submittedFuturesIntent(
        orderId: String,
        riskReason: String = "Signal approved by risk engine",
        createdAt: String = Instant.now().minusSeconds(120).toString(),
    ): OrderIntent =
        OrderIntent(
            intentId = "$SYMBOL#$createdAt#BUY",
            sourceDecisionTimestamp = createdAt,
            symbol = SYMBOL,
            strategyVersion = "FUTURES_LIVE",
            experimentName = null,
            executionMode = ExecutionMode.FUTURES_LIVE,
            side = OrderSide.BUY,
            estimatedPrice = 65_000.0,
            requestedTradeAllocationPercent = 20.0,
            estimatedNotionalEur = 13.0,
            estimatedQuantityBtc = 0.0002,
            riskApproved = true,
            strategyReason = "INTX PERP futures live execution signal WOULD_BUY",
            riskReason = riskReason,
            status = OrderIntentStatus.SUBMITTED,
            statusReason = "Submitted to Coinbase INTX PERP. orderId=$orderId",
            createdAt = createdAt,
            updatedAt = Instant.parse(createdAt).plusSeconds(1).toString(),
        )

    private fun realCostRecord(
        intent: OrderIntent,
        orderId: String,
    ): RealExecutionCostRecord =
        RealExecutionCostRecord(
            recordId = "rec-$orderId",
            intentId = intent.intentId,
            orderId = orderId,
            symbol = intent.symbol,
            executionMode = intent.executionMode,
            lifecycleStage = FuturesExecutionIntent.NORMAL_ENTRY.name,
            side = intent.side,
            referencePrice = intent.estimatedPrice,
            averageFillPrice = intent.estimatedPrice,
            filledQuantity = intent.estimatedQuantityBtc,
            feeAmount = 0.01,
            feeCurrency = "USDC",
            slippageBps = 0.0,
            effectiveFeePercent = 0.0,
            allInCostPercent = 0.0,
            capturedAt = Instant.now().toString(),
            sourceDecisionTimestamp = intent.sourceDecisionTimestamp,
        )

    private fun filledOrderResponse(
        orderId: String,
        filledSize: String,
    ): FakeHttpResponse =
        FakeHttpResponse(
            200,
            """
            {
              "order": {
                "order_id": "$orderId",
                "status": "FILLED",
                "filled_size": "$filledSize",
                "average_filled_price": "65010.0",
                "total_fees": "0.01300",
                "fee_currency": "USDC"
              }
            }
            """.trimIndent(),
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
    }

    private class InMemoryRealExecutionCostRepository : RealExecutionCostRepository {
        private val records = mutableListOf<RealExecutionCostRecord>()

        override fun save(record: RealExecutionCostRecord) {
            records += record
        }

        override fun findByOrderId(orderId: String): RealExecutionCostRecord? {
            return records.lastOrNull { it.orderId == orderId }
        }

        override fun findByIntentId(intentId: String): RealExecutionCostRecord? {
            return records.lastOrNull { it.intentId == intentId }
        }

        fun last(): RealExecutionCostRecord? = records.lastOrNull()

        fun records(): List<RealExecutionCostRecord> = records.toList()
    }

    private class SequencedFakeHttpClient(private val responses: List<FakeHttpResponse>) : HttpClient() {
        private var index = 0

        override fun <T : Any?> send(
            request: HttpRequest?,
            responseBodyHandler: HttpResponse.BodyHandler<T>?,
        ): HttpResponse<T> {
            if (responses.isEmpty()) {
                throw UnsupportedOperationException("No fake HTTP response configured")
            }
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

        override fun sslContext(): SSLContext =
            SSLContext.getInstance("TLS").also {
                it.init(null, null, SecureRandom())
            }

        override fun sslParameters(): SSLParameters = SSLParameters()

        override fun authenticator(): Optional<java.net.Authenticator> = Optional.empty()

        override fun version(): Version = Version.HTTP_1_1

        override fun executor(): Optional<Executor> = Optional.empty()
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
        private const val SYMBOL = "BTCEUR"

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
