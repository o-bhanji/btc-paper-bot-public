package com.banjii.bot.exchange.coinbase

import java.net.CookieHandler
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.time.Duration
import java.util.Optional
import java.util.concurrent.Executor
import java.util.concurrent.Flow
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession

/**
 * An [HttpClient] that answers every request with a canned response and records what it was asked.
 *
 * `HttpClient` is an abstract class rather than an interface, so a fake costs a dozen overrides that
 * carry no meaning; keeping them in one place stops that boilerplate spreading across the Coinbase
 * adapter tests. Recording the request URI and body is what makes it useful — most of what matters
 * about an exchange call is the exact bytes sent, not the reply parsed.
 */
class FakeHttpClient(
    private val status: Int,
    private val body: String,
    /**
     * Response body per URI substring, consulted before [body].
     *
     * A single canned reply cannot serve a flow that touches several endpoints — a carry leg lists
     * portfolios, then submits an order, then moves funds, and each expects a different shape. Routing
     * by substring keeps one fake for the whole flow instead of one fake per call.
     */
    private val routes: Map<String, String> = emptyMap(),
    /**
     * Status per URI substring, consulted before [status].
     *
     * One endpoint failing while its neighbours answer is the interesting case, not a whole venue going
     * dark: a reader that spreads its answer across several calls can be handed a half-truth, and a
     * uniform status can never express that.
     */
    private val statusRoutes: Map<String, Int> = emptyMap(),
) : HttpClient() {
    private var capturedUri: URI? = null
    private var capturedBody: String = ""
    private var capturedHeaders: HttpHeaders? = null
    private var requests = 0
    private val log = mutableListOf<Pair<String, String>>()

    override fun <T : Any?> send(
        request: HttpRequest?,
        responseBodyHandler: HttpResponse.BodyHandler<T>?,
    ): HttpResponse<T> {
        capturedUri = request?.uri()
        capturedBody = request?.bodyPublisher()?.orElse(null)?.let(::readBody).orEmpty()
        capturedHeaders = request?.headers()
        requests++
        val uri = capturedUri?.toString().orEmpty()
        log += uri to capturedBody
        val payload = routes.entries.firstOrNull { uri.contains(it.key) }?.value ?: body
        val code = statusRoutes.entries.firstOrNull { uri.contains(it.key) }?.value ?: status
        @Suppress("UNCHECKED_CAST")
        return FakeHttpResponse(code, payload) as HttpResponse<T>
    }

    /** Every request in order, as (uri, body). Multi-call flows are asserted against this, not the last. */
    fun requestLog(): List<Pair<String, String>> = log.toList()

    /** The body of the first request whose URI contains [pathFragment], or null if it was never sent. */
    fun bodySentTo(pathFragment: String): String? = log.firstOrNull { it.first.contains(pathFragment) }?.second

    /**
     * How many requests were sent.
     *
     * The only way to tell a cached credential from a re-fetched one: both return the same value, and
     * only the call count distinguishes them.
     */
    fun requestCount(): Int = requests

    /** Null when absent, which is what distinguishes an unauthenticated call from an authenticated one. */
    fun lastHeader(name: String): String? = capturedHeaders?.firstValue(name)?.orElse(null)

    /** The full request URI, query string included. */
    fun lastUri(): String = capturedUri?.toString().orEmpty()

    fun lastBody(): String = capturedBody

    private fun readBody(publisher: HttpRequest.BodyPublisher): String {
        val subscriber = CapturingBodySubscriber()
        publisher.subscribe(subscriber)
        return subscriber.body()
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

    private class CapturingBodySubscriber : Flow.Subscriber<ByteBuffer> {
        private val bytes = mutableListOf<Byte>()

        override fun onSubscribe(subscription: Flow.Subscription) {
            subscription.request(Long.MAX_VALUE)
        }

        override fun onNext(item: ByteBuffer) {
            while (item.hasRemaining()) {
                bytes += item.get()
            }
        }

        override fun onError(throwable: Throwable) = throw throwable

        override fun onComplete() = Unit

        fun body(): String = bytes.toByteArray().toString(Charsets.UTF_8)
    }

    private data class FakeHttpResponse(
        private val status: Int,
        private val payload: String,
    ) : HttpResponse<String> {
        override fun statusCode(): Int = status

        override fun body(): String = payload

        override fun request(): HttpRequest = HttpRequest.newBuilder().uri(EXAMPLE).build()

        override fun previousResponse(): Optional<HttpResponse<String>> = Optional.empty()

        override fun headers(): HttpHeaders = HttpHeaders.of(emptyMap()) { _, _ -> true }

        override fun uri(): URI = EXAMPLE

        override fun version(): HttpClient.Version = HttpClient.Version.HTTP_1_1

        override fun sslSession(): Optional<SSLSession> = Optional.empty()

        private companion object {
            val EXAMPLE: URI = URI.create("https://example.com")
        }
    }
}

/**
 * A syntactically valid EC key, present only so the JWT signer can produce a token. It signs nothing
 * a venue would ever accept.
 */
val TEST_PEM: String =
    """
    -----BEGIN EC PRIVATE KEY-----
    MHcCAQEEIPVTjC9x9MMrQKjMnX7sA6k6n2lT5wMZ0hQzU9fD0sDyoAoGCCqGSM49
    AwEHoUQDQgAEOYx0R2kQ6n4kqJH4udv0C8JqJ9qzW2cX5vQ5o2gkxWJp1lBIVK3W
    2sNQ0wK7b8p9qJv3jM7oW3o8JfDg9b9h9Q==
    -----END EC PRIVATE KEY-----
    """.trimIndent()
