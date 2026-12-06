package com.banjii.bot.research

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.exchange.coinbase.TEST_PEM
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant

/**
 * The collector's whole job is to lose nothing. These pin the two ways it could quietly lose data: by
 * dropping the rest of the universe when one product errors, and by filtering at collection time.
 */
class PerpFundingUniverseCollectorTest {
    @Test
    fun `records every perpetual the venue lists`() {
        val repository = RecordingRepository()

        val result = collector(repository).collect()

        assertThat(result.listed).isEqualTo(2)
        assertThat(result.recorded).isEqualTo(2)
        assertThat(result.failed).isZero()
        assertThat(repository.saved.map { it.productId })
            .containsExactlyInAnyOrder("BTC-PERP-INTX", "TINY-PERP-INTX")
    }

    /**
     * A collection-time liquidity filter cannot be undone later, and the liquidity screen is itself
     * the thing under test — so an illiquid product must be recorded like any other.
     */
    @Test
    fun `does not filter out illiquid products`() {
        val repository = RecordingRepository()

        collector(repository).collect()

        assertThat(repository.saved.map { it.productId }).contains("TINY-PERP-INTX")
    }

    @Test
    fun `one failing product does not cost the others their observation`() {
        val repository = RecordingRepository(failOn = "TINY-PERP-INTX")

        val result = collector(repository).collect()

        assertThat(result.recorded).isEqualTo(1)
        assertThat(result.failed).isEqualTo(1)
        assertThat(repository.saved.map { it.productId }).containsExactly("BTC-PERP-INTX")
    }

    @Test
    fun `stamps every observation in one batch with the same capture time`() {
        val repository = RecordingRepository()

        collector(repository).collect()

        assertThat(repository.saved.map { it.capturedAt }.distinct()).hasSize(1)
        assertThat(repository.saved.map { it.hourBucket }.distinct()).containsExactly("2026-08-15T12")
        assertThat(repository.saved.map { it.productId }.distinct()).hasSize(repository.saved.size)
    }

    private fun collector(repository: PerpFundingUniverseRepository) =
        PerpFundingUniverseCollector(
            client = CoinbaseReadOnlyClient(apiKey = "key", rawSecret = TEST_PEM, httpClient = StubHttpClient()),
            repository = repository,
            clock = { Instant.parse("2026-08-15T12:00:00Z") },
        )

    private class RecordingRepository(
        private val failOn: String? = null,
    ) : PerpFundingUniverseRepository {
        val saved = mutableListOf<PerpFundingObservation>()

        override fun save(observation: PerpFundingObservation) {
            if (observation.productId == failOn) throw IllegalStateException("write failed")
            saved += observation
        }
    }

    /** Answers the product list once, then a funding payload for whatever product is asked for. */
    private class StubHttpClient : HttpClient() {
        override fun <T : Any?> send(
            request: HttpRequest?,
            responseBodyHandler: HttpResponse.BodyHandler<T>?,
        ): HttpResponse<T> {
            val uri = request?.uri()?.toString().orEmpty()
            val body =
                if (uri.contains("product_type=FUTURE")) {
                    """{"products":[
                        {"product_id":"BTC-PERP-INTX","product_type":"FUTURE"},
                        {"product_id":"TINY-PERP-INTX","product_type":"FUTURE"},
                        {"product_id":"BTC-USD","product_type":"SPOT"}
                    ]}"""
                } else {
                    """{"product_id":"X","price":"100.0","future_product_details":
                        {"index_price":"99.9","perpetual_details":
                        {"funding_rate":"0.0001","funding_time":"2026-08-15T12:00:00Z","open_interest":"123"}}}"""
                }
            @Suppress("UNCHECKED_CAST")
            return StubResponse(body) as HttpResponse<T>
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

        override fun cookieHandler() = java.util.Optional.empty<java.net.CookieHandler>()

        override fun connectTimeout() = java.util.Optional.empty<java.time.Duration>()

        override fun followRedirects(): Redirect = Redirect.NEVER

        override fun proxy() = java.util.Optional.empty<java.net.ProxySelector>()

        override fun sslContext(): javax.net.ssl.SSLContext =
            javax.net.ssl.SSLContext.getInstance("TLS").also { it.init(null, null, java.security.SecureRandom()) }

        override fun sslParameters() = javax.net.ssl.SSLParameters()

        override fun authenticator() = java.util.Optional.empty<java.net.Authenticator>()

        override fun version(): Version = Version.HTTP_1_1

        override fun executor() = java.util.Optional.empty<java.util.concurrent.Executor>()
    }

    private class StubResponse(
        private val payload: String,
    ) : HttpResponse<String> {
        override fun statusCode(): Int = 200

        override fun body(): String = payload

        override fun request(): HttpRequest = HttpRequest.newBuilder().uri(EXAMPLE).build()

        override fun previousResponse() = java.util.Optional.empty<HttpResponse<String>>()

        override fun headers() = java.net.http.HttpHeaders.of(emptyMap()) { _, _ -> true }

        override fun uri(): URI = EXAMPLE

        override fun version(): HttpClient.Version = HttpClient.Version.HTTP_1_1

        override fun sslSession() = java.util.Optional.empty<javax.net.ssl.SSLSession>()

        private companion object {
            val EXAMPLE: URI = URI.create("https://example.com")
        }
    }
}
