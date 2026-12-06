package com.banjii.bot.exchange.coinbase

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * The venue wraps money in an object rather than returning a bare number, and the first deployment
 * of the equity snapshot missed that: it read `total_balance` as a scalar, got nothing, and logged
 * "account value unavailable" on every cycle. The series never started.
 *
 * These pin the real response shape, using synthetic values.
 */
class CoinbaseIntxAccountValueTest {
    @Test
    fun `reads the nested value object the venue actually returns`() {
        val value = client().parseIntxAccountValue(LIVE_SHAPE)

        assertThat(value).isNotNull
        assertThat(value?.totalBalance).isEqualTo(250.0000)
        assertThat(value?.unrealizedPnl).isEqualTo(1.0000)
        assertThat(value?.equity).isEqualTo(251.0000)
    }

    /** Tolerated so a venue change from object to scalar cannot silently stop the series. */
    @Test
    fun `also reads a bare numeric field`() {
        val body = """{"portfolio":{"total_balance":"250.5","unrealized_pnl":"-1.25"}}"""

        val value = client().parseIntxAccountValue(body)

        assertThat(value?.totalBalance).isEqualTo(250.5)
        assertThat(value?.unrealizedPnl).isEqualTo(-1.25)
    }

    @Test
    fun `missing unrealised P&L is zero, not a failure`() {
        val body = """{"portfolio":{"total_balance":{"value":"100.0","currency":"USDC"}}}"""

        assertThat(client().parseIntxAccountValue(body)?.unrealizedPnl).isEqualTo(0.0)
    }

    /** Null rather than zero: a zero would appear on the equity curve as a total loss. */
    @Test
    fun `a response with no balance returns null`() {
        assertThat(client().parseIntxAccountValue("""{"portfolio":{"currency":"USDC"}}""")).isNull()
    }

    @Test
    fun `an unparseable balance returns null`() {
        val body = """{"portfolio":{"total_balance":{"value":"n/a","currency":"USDC"}}}"""

        assertThat(client().parseIntxAccountValue(body)).isNull()
    }

    @Test
    fun `a malformed body fails loudly rather than reporting a zero account`() {
        assertThatThrownBy { client().parseIntxAccountValue("not json at all") }
            .isInstanceOf(Exception::class.java)
    }

    private fun client() = CoinbaseReadOnlyClient(apiKey = "key", rawSecret = TEST_PEM)

    private companion object {
        /** Synthetic `intx/portfolio` response. */
        val LIVE_SHAPE =
            """
            {"portfolio":[{"collateral":{"value":"249.0000", "currency":"USDC"},
             "total_balance":{"value":"250.0000", "currency":"USDC"}}],
             "summary":{"unrealized_pnl":{"value":"1.0000", "currency":"USDC"}}}
            """.trimIndent()
    }
}
