package com.banjii.bot.exchange.deribit

import com.banjii.bot.exchange.coinbase.FakeHttpClient
import com.banjii.bot.exchange.coinbase.TEST_PEM
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The token exchange, tested against the documented schema rather than a live gateway.
 *
 * Coinbase confirmed on 2026-08-16 that `drb.coinbase.com` accepts no traffic until the 2026-09-09
 * cutover, so **no response here has been seen from the real venue**. The request is verified — the
 * probe established the credential field, the path, and the gateway's path/method cross-check — but the
 * response parsing is built from Deribit's published shape and should be the first thing distrusted
 * when the gateway opens.
 */
class DeribitAuthenticatorTest {
    private val now = Instant.parse("2026-09-09T12:00:00Z")

    private fun authenticator(
        http: FakeHttpClient,
        clock: () -> Instant = { now },
    ) = DeribitAuthenticator(
        apiKey = "organizations/example-organization/apiKeys/example-key",
        rawSecret = TEST_PEM,
        httpClient = http,
        clock = clock,
    )

    @Test
    fun `the exchange sends exactly what the migration guide documents`() {
        val http = FakeHttpClient(status = 200, body = granted(expiresIn = 31_536_000))

        authenticator(http).accessToken()

        assertThat(http.lastUri()).isEqualTo("https://drb.coinbase.com/api/v2/public/auth")
        val body = http.lastBody()
        assertThat(body).contains("\"method\":\"public/auth\"")
        assertThat(body).contains("\"grant_type\":\"coinbase_cdp\"")
        // `token` is the field, established empirically: every other name draws a shape error instead.
        assertThat(body).contains("\"token\":\"ey")
    }

    @Test
    fun `the token carries the aud claim this system otherwise omits`() {
        val http = FakeHttpClient(status = 200, body = granted())

        authenticator(http).accessToken()

        val jwt = Regex("\"token\":\"([^\"]+)\"").find(http.lastBody())!!.groupValues[1]
        val payload = String(java.util.Base64.getUrlDecoder().decode(jwt.split(".")[1]))
        // CDP's specification requires both; api.coinbase.com enforces neither, which is why the
        // system-wide default still omits them and this path opts in.
        assertThat(payload).contains("\"aud\":[\"cdp_service\"]")
        assertThat(payload).contains("\"iss\":\"cdp\"")
    }

    @Test
    fun `a granted token is returned and reused rather than re-minted`() {
        val http = FakeHttpClient(status = 200, body = granted())
        val auth = authenticator(http)

        assertThat(auth.accessToken()).isEqualTo("access-abc")
        repeat(5) { assertThat(auth.accessToken()).isEqualTo("access-abc") }
        assertThat(http.requestCount()).isEqualTo(1)
    }

    @Test
    fun `a long venue lifetime is still refreshed on the guide's fifteen minutes`() {
        // Deribit reports lifetimes of a year. The guide says refresh every fifteen minutes, and
        // honouring only the venue would ignore that.
        val http = FakeHttpClient(status = 200, body = granted(expiresIn = 31_536_000))
        var clock = now
        val auth = authenticator(http) { clock }

        auth.accessToken()
        clock = now.plusSeconds(14 * 60)
        auth.accessToken()
        assertThat(http.requestCount()).isEqualTo(1)

        clock = now.plusSeconds(16 * 60)
        auth.accessToken()
        assertThat(http.requestCount()).isEqualTo(2)
    }

    @Test
    fun `a short venue lifetime is retired before it expires, not after`() {
        // Five minutes with a two-minute margin: usable to three, gone at four.
        val http = FakeHttpClient(status = 200, body = granted(expiresIn = 300))
        var clock = now
        val auth = authenticator(http) { clock }

        auth.accessToken()
        clock = now.plusSeconds(4 * 60)
        auth.accessToken()

        assertThat(http.requestCount()).isEqualTo(2)
    }

    @Test
    fun `invalidate forces the next call to mint`() {
        val http = FakeHttpClient(status = 200, body = granted())
        val auth = authenticator(http)

        auth.accessToken()
        auth.invalidate()
        auth.accessToken()

        assertThat(http.requestCount()).isEqualTo(2)
    }

    @Test
    fun `the closed-gateway error is named rather than passed through raw`() {
        // What the venue returns today, and will until the cutover. Anyone who sees this before
        // 2026-09-09 should not go looking for a bug — six rounds of that already happened.
        val http = FakeHttpClient(status = 200, body = REJECTED_13004)

        assertThatThrownBy { authenticator(http).accessToken() }
            .hasMessageContaining("13004")
            .hasMessageContaining("not yet accepting traffic")
    }

    @Test
    fun `an error response is never mistaken for a token`() {
        val http = FakeHttpClient(status = 200, body = """{"jsonrpc":"2.0","error":{"code":13009,"message":"unauthorized"}}""")

        assertThatThrownBy { authenticator(http).accessToken() }.hasMessageContaining("13009")
    }

    @Test
    fun `a result carrying no access_token fails loudly`() {
        val http = FakeHttpClient(status = 200, body = """{"jsonrpc":"2.0","result":{"expires_in":900}}""")

        assertThatThrownBy { authenticator(http).accessToken() }.hasMessageContaining("no access_token")
    }

    private fun granted(expiresIn: Long = 900) =
        """{"jsonrpc":"2.0","id":1,"result":{"access_token":"access-abc","expires_in":$expiresIn,"token_type":"bearer"}}"""

    private companion object {
        const val REJECTED_13004 =
            """{"jsonrpc":"2.0","id":1,"error":{"code":13004,"message":"invalid_credentials"}}"""
    }
}
