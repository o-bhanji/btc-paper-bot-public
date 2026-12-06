package com.banjii.bot.exchange.deribit

import com.banjii.bot.exchange.coinbase.FakeHttpClient
import com.banjii.bot.exchange.coinbase.TEST_PEM
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import tools.jackson.module.kotlin.jacksonObjectMapper

/**
 * The transport, and the encoding difference most likely to break something quietly.
 *
 * Unverified against a live gateway — Coinbase serves no traffic there until 2026-09-09 — so these
 * pin the documented contract rather than observed behaviour.
 */
class DeribitJsonRpcClientTest {
    private val mapper = jacksonObjectMapper()

    private fun client(http: FakeHttpClient) =
        DeribitJsonRpcClient(
            authenticator =
                DeribitAuthenticator(
                    apiKey = "organizations/example-organization/apiKeys/example-key",
                    rawSecret = TEST_PEM,
                    httpClient = FakeHttpClient(200, TOKEN_GRANTED),
                ),
            httpClient = http,
        )

    @Test
    fun `the method rides on the path as well as in the body`() {
        // Verified against the closed gateway: /api/v2/ returns
        // 11050 "method in request body does not match URL path".
        val http = FakeHttpClient(status = 200, body = """{"jsonrpc":"2.0","id":1,"result":{"ok":true}}""")

        client(http).public("public/get_instruments", mapOf("currency" to "USDC"))

        assertThat(http.lastUri()).isEqualTo("https://drb.coinbase.com/api/v2/public/get_instruments")
        assertThat(http.lastBody()).contains("\"method\":\"public/get_instruments\"")
        assertThat(http.lastBody()).contains("\"currency\":\"USDC\"")
    }

    @Test
    fun `a private call carries the bearer token and a public one does not`() {
        val private = FakeHttpClient(status = 200, body = RESULT_OK)
        client(private).private("private/get_positions")
        assertThat(private.lastHeader("Authorization")).isEqualTo("Bearer access-abc")

        val public = FakeHttpClient(status = 200, body = RESULT_OK)
        client(public).public("public/get_instruments")
        assertThat(public.lastHeader("Authorization")).isNull()
    }

    @Test
    fun `an rpc error is raised with the venue's own code, not a generic failure`() {
        val http =
            FakeHttpClient(
                status = 200,
                body = """{"jsonrpc":"2.0","error":{"code":11050,"message":"bad_request","data":"mismatch"}}""",
            )

        assertThatThrownBy { client(http).public("public/ticker") }
            .isInstanceOf(DeribitRpcException::class.java)
            .hasMessageContaining("11050")
            .hasMessageContaining("bad_request")
            .hasMessageContaining("mismatch")
    }

    @Test
    fun `an expired token is re-minted once rather than failing the invocation`() {
        // A token can lapse between the cache check and the call it authorises. Re-minting is cheap
        // next to failing a run that may be mid-unwind.
        val http = FakeHttpClient(status = 200, body = UNAUTHORIZED)

        assertThatThrownBy { client(http).private("private/get_positions") }
            .isInstanceOf(DeribitRpcException::class.java)
        // Two attempts: the original and one retry after invalidating.
        assertThat(http.requestCount()).isEqualTo(2)
    }

    @Test
    fun `a non-auth error is not retried`() {
        val http =
            FakeHttpClient(status = 200, body = """{"jsonrpc":"2.0","error":{"code":10009,"message":"not_enough_funds"}}""")

        assertThatThrownBy { client(http).private("private/buy") }.hasMessageContaining("10009")
        assertThat(http.requestCount()).isEqualTo(1)
    }

    @Test
    fun `numbers are read whether the venue sends them as numbers or as strings`() {
        // The migration's quiet breakage: this repo reads every value with asString()?.toDoubleOrNull(),
        // which returns null against a JSON number — and null reads as "no position".
        val asNumbers = mapper.readTree("""{"size":0.001,"price":65000.5,"count":7}""")
        val asStrings = mapper.readTree("""{"size":"0.001","price":"65000.5","count":"7"}""")

        listOf(asNumbers, asStrings).forEach { node ->
            assertThat(node.decimal("size")).isEqualTo(0.001)
            assertThat(node.decimal("price")).isEqualTo(65000.5)
            assertThat(node.number("count")).isEqualTo(7L)
        }
    }

    @Test
    fun `a missing or null numeric field is null, never zero`() {
        // Zero would be a position of no size; null is "the venue did not say".
        val node = mapper.readTree("""{"size":null}""")
        assertThat(node.decimal("size")).isNull()
        assertThat(node.decimal("absent")).isNull()
        assertThat(node.number("absent")).isNull()
    }

    @Test
    fun `a result carrying neither result nor error fails loudly`() {
        val http = FakeHttpClient(status = 200, body = """{"jsonrpc":"2.0","id":1}""")

        assertThatThrownBy { client(http).public("public/ticker") }
            .hasMessageContaining("neither result nor error")
    }

    @Test
    fun `an unparseable body names the method and status rather than throwing raw`() {
        val http = FakeHttpClient(status = 502, body = "<html>gateway timeout</html>")

        assertThatThrownBy { client(http).public("public/ticker") }
            .hasMessageContaining("public/ticker")
            .hasMessageContaining("502")
    }

    private companion object {
        const val TOKEN_GRANTED =
            """{"jsonrpc":"2.0","id":1,"result":{"access_token":"access-abc","expires_in":900}}"""
        const val RESULT_OK = """{"jsonrpc":"2.0","id":1,"result":{"ok":true}}"""
        const val UNAUTHORIZED = """{"jsonrpc":"2.0","error":{"code":13009,"message":"unauthorized"}}"""
    }
}
