package com.banjii.bot.exchange.deribit

import com.banjii.bot.exchange.coinbase.CoinbaseJwtSigner
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant

/**
 * Exchanges a CDP key for a short-lived access token on the Deribit-powered gateway.
 *
 * **Unverified against a live gateway.** Coinbase confirmed on 2026-08-16 that `drb.coinbase.com` is
 * not accepting traffic until the 2026-09-09 cutover — `public/auth` returns
 * `13004 invalid_credentials` for every credential, by design. So the request here is built from the
 * migration guide and the response parsing from Deribit's published schema, and neither has been seen
 * to succeed. `runResearchDeribitAuthProbe` is the check for when that changes.
 *
 * The one thing that *is* verified is the request: the probe established that `token` is the credential
 * field, that the method must sit on the URL path, and that the gateway cross-checks the path against
 * the method in the body.
 *
 * **The `aud` claim is passed explicitly.** CDP's specification requires `aud: ["cdp_service"]` and
 * this system has never sent it, because `api.coinbase.com` does not enforce it. Rather than change
 * every signed request in the system to satisfy a host that does not care, the gateway path opts in.
 */
class DeribitAuthenticator(
    apiKey: String,
    rawSecret: String,
    private val baseUrl: String = DERIBIT_GATEWAY_URL,
    private val httpClient: HttpClient = HttpClient.newHttpClient(),
    private val clock: () -> Instant = Instant::now,
) {
    private val signer =
        CoinbaseJwtSigner(
            apiKey = apiKey,
            rawSecret = rawSecret,
            issuer = CDP_ISSUER,
            audience = listOf(CDP_AUDIENCE),
        )
    private val objectMapper = jacksonObjectMapper()
    private val host = URI(baseUrl).host

    private var cached: CachedToken? = null

    /**
     * A usable bearer token, minting a new one only when the held one is spent.
     *
     * Cached because the guide asks for one exchange followed by reuse, not a round trip per call. The
     * strategy's Lambda is cold on most invocations so the cache rarely survives, but a single run
     * makes several private calls and they should not each pay for a token.
     */
    fun accessToken(): String {
        cached?.takeIf { it.usableAt(clock()) }?.let { return it.token }
        val minted = mint()
        cached = minted
        return minted.token
    }

    /** Forces the next [accessToken] to mint. For a caller that has just been told its token is stale. */
    fun invalidate() {
        cached = null
    }

    private fun mint(): CachedToken {
        val body =
            objectMapper.writeValueAsString(
                mapOf(
                    "jsonrpc" to JSON_RPC_VERSION,
                    "id" to 1,
                    "method" to AUTH_METHOD,
                    "params" to
                        mapOf(
                            "grant_type" to GRANT_TYPE,
                            // A fresh JWT per exchange: they live ~120s and are single-use by design.
                            "token" to signer.buildRestJwt("POST", host, AUTH_PATH),
                        ),
                ),
            )
        val request =
            HttpRequest.newBuilder(URI("$baseUrl$AUTH_PATH"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build()
        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        val node = objectMapper.readTree(response.body())

        node["error"]?.takeIf { !it.isNull }?.let { error ->
            val code = error["code"]?.asInt()
            val message = error["message"]?.asString().orEmpty()
            // 13004 is the documented answer while the gateway is closed. Naming it here saves the
            // next reader the investigation it already cost once.
            val hint =
                if (code == NOT_LIVE_CODE) " (gateway not yet accepting traffic; expected before 2026-09-09)" else ""
            error("Deribit auth failed: $code $message$hint")
        }

        val result = node["result"] ?: error("Deribit auth returned neither result nor error")
        val token = result["access_token"]?.asString() ?: error("Deribit auth returned no access_token")
        val expiresIn = result["expires_in"]?.asLong() ?: DEFAULT_LIFETIME_SECONDS

        // Retired on whichever bites first: the venue's own expiry less a margin, or the guide's
        // fifteen-minute refresh instruction. Deribit reports lifetimes far longer than fifteen
        // minutes, so honouring only the venue would ignore the instruction; honouring only the
        // instruction would outlive a short-lived token. A token that expires between the cache check
        // and the call it authorises is worse than one minted slightly too often.
        val now = clock()
        val usableUntil = minOf(now.plusSeconds(expiresIn).minus(SAFETY_MARGIN), now.plus(REFRESH_INTERVAL))
        return CachedToken(token = token, usableUntil = usableUntil)
    }

    private class CachedToken(
        val token: String,
        private val usableUntil: Instant,
    ) {
        fun usableAt(now: Instant): Boolean = now.isBefore(usableUntil)
    }

    companion object {
        const val DERIBIT_GATEWAY_URL = "https://drb.coinbase.com"
        const val AUTH_PATH = "/api/v2/public/auth"
        const val JSON_RPC_VERSION = "2.0"

        private const val AUTH_METHOD = "public/auth"
        private const val GRANT_TYPE = "coinbase_cdp"
        private const val CDP_ISSUER = "cdp"
        private const val CDP_AUDIENCE = "cdp_service"
        private const val NOT_LIVE_CODE = 13004

        /** Used only when the venue reports no lifetime of its own. */
        private const val DEFAULT_LIFETIME_SECONDS = 900L

        /** "Refresh the Deribit access token every 15 minutes" — the migration guide. */
        private val REFRESH_INTERVAL: Duration = Duration.ofMinutes(15)
        private val SAFETY_MARGIN: Duration = Duration.ofMinutes(2)
    }
}
