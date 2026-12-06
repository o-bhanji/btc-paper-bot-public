package com.banjii.bot.exchange.coinbase

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant

/** Account-specific historical notes omitted from the public source. */
class CoinbaseHistoricalOrderPagingTest {
    @Test
    fun `follows the cursor until the venue says there is no next page`() {
        val http = SequencedHttpClient(listOf(page(hasNext = true, cursor = "C1"), page(hasNext = false, cursor = "")))

        val pages = client(http).fetchAllHistoricalOrdersRaw("ETH-PERP-INTX", SINCE)

        assertThat(pages).hasSize(2)
        assertThat(http.uris[0]).doesNotContain("cursor=")
        assertThat(http.uris[1]).contains("cursor=C1")
    }

    @Test
    fun `stops after one page when the venue reports no next page`() {
        val http = SequencedHttpClient(listOf(page(hasNext = false, cursor = "")))

        assertThat(client(http).fetchAllHistoricalOrdersRaw("SOL-PERP-INTX", SINCE)).hasSize(1)
        assertThat(http.uris).hasSize(1)
    }

    /**
     * A cursor the venue never clears would otherwise spin forever against a live endpoint. Stopping
     * is right even though the result is then knowingly incomplete — the page count is printed, so a
     * run that hits this is visibly suspect rather than silently short.
     */
    @Test
    fun `stops at the page cap when the venue never clears has_next`() {
        val http = SequencedHttpClient(generateSequence { page(hasNext = true, cursor = "SAME") }.take(80).toList())

        assertThat(client(http).fetchAllHistoricalOrdersRaw("BTC-PERP-INTX", SINCE)).hasSize(50)
    }

    /** An absent `has_next` is treated as the end, not as a reason to keep asking. */
    @Test
    fun `treats a missing has_next as the last page`() {
        val http = SequencedHttpClient(listOf("""{"orders":[]}"""))

        assertThat(client(http).fetchAllHistoricalOrdersRaw("XRP-PERP-INTX", SINCE)).hasSize(1)
    }

    @Test
    fun `the single-page call still asks for exactly one page`() {
        val http = SequencedHttpClient(listOf(page(hasNext = true, cursor = "C1")))

        client(http).fetchHistoricalOrdersRaw("ETH-PERP-INTX", SINCE)

        assertThat(http.uris).hasSize(1)
    }

    private fun client(http: HttpClient) = CoinbaseReadOnlyClient(apiKey = "key", rawSecret = TEST_PEM, httpClient = http)

    private fun page(
        hasNext: Boolean,
        cursor: String,
    ) = """{"orders":[],"has_next":$hasNext,"cursor":"$cursor"}"""

    /** Answers each call with the next body in the list, and records every URI it was asked for. */
    private class SequencedHttpClient(
        private val bodies: List<String>,
    ) : HttpClient() {
        val uris = mutableListOf<String>()
        private var calls = 0

        override fun <T : Any?> send(
            request: HttpRequest?,
            responseBodyHandler: HttpResponse.BodyHandler<T>?,
        ): HttpResponse<T> {
            uris += request?.uri()?.toString().orEmpty()
            val body = bodies[minOf(calls, bodies.size - 1)]
            calls++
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

    private companion object {
        val SINCE: Instant = Instant.parse("2026-05-27T00:00:00Z")
    }
}
