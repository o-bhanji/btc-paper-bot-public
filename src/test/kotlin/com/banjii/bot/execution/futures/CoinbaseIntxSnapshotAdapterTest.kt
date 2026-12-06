package com.banjii.bot.execution.futures

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CoinbaseIntxSnapshotAdapterTest {
    private val adapter = CoinbaseIntxSnapshotAdapter()

    @Test
    fun `fetchAccountSnapshot maps intx summary and positions`() {
        val snapshot =
            adapter.fetchAccountSnapshot(
                source =
                    object : CoinbaseIntxSnapshotAdapter.Source {
                        override fun fetchPortfolioRaw(): String =
                            """
                            {
                              "summary": {
                                "buying_power": {"value": "50.9", "currency": "USD"},
                                "total_balance": {"value": "51.2", "currency": "USD"}
                              }
                            }
                            """.trimIndent()

                        override fun fetchPositionsRaw(): String =
                            """
                            {
                              "positions": [
                                {"symbol":"BTC-PERP-INTX","net_size":"0.010","entry_vwap":{"value":"65000"},"unrealized_pnl":{"value":"2.5"},"mark_price":{"value":"65125.5"},"leverage":"2"},
                                {"symbol":"ETH-PERP-INTX","net_size":"-0.500","entry_vwap":{"value":"3000"},"unrealized_pnl":{"value":"-1.0"},"leverage":"3"}
                              ]
                            }
                            """.trimIndent()
                    },
            )

        assertThat(snapshot.totalWalletBalance).isEqualTo(51.2)
        assertThat(snapshot.availableBalance).isEqualTo(50.9)
        assertThat(snapshot.positions).hasSize(2)
        assertThat(snapshot.positions[0].positionAmt).isEqualTo(0.010)
        assertThat(snapshot.positions[0].markPrice).isEqualTo(65125.5)
        assertThat(snapshot.positions[1].positionAmt).isEqualTo(-0.500)
    }

    @Test
    fun `fetchAccountSnapshot returns zeros and empty positions on missing fields`() {
        val snapshot =
            adapter.fetchAccountSnapshot(
                source =
                    object : CoinbaseIntxSnapshotAdapter.Source {
                        override fun fetchPortfolioRaw(): String = """{}"""

                        override fun fetchPositionsRaw(): String {
                            return "{" +
                                "\"positions\":[" +
                                "{\"symbol\":\"BTC-PERP-INTX\",\"net_size\":\"0\"}" +
                                "]" +
                                "}"
                        }
                    },
            )

        assertThat(snapshot.totalWalletBalance).isEqualTo(0.0)
        assertThat(snapshot.availableBalance).isEqualTo(0.0)
        assertThat(snapshot.positions).isEmpty()
    }

    @Test
    fun `fetchAccountSnapshot prefers SHORT side metadata even when net_size is positive`() {
        val snapshot =
            adapter.fetchAccountSnapshot(
                source =
                    object : CoinbaseIntxSnapshotAdapter.Source {
                        override fun fetchPortfolioRaw(): String = """{"summary":{"buying_power":{"value":"10"}}}"""

                        override fun fetchPositionsRaw(): String =
                            """
                            {
                              "positions": [
                                {"symbol":"BTC-PERP-INTX","net_size":"0.0002","side":"SHORT","entry_vwap":{"value":"73000"},"unrealized_pnl":{"value":"0"},"leverage":"1"}
                              ]
                            }
                            """.trimIndent()
                    },
            )

        assertThat(snapshot.positions).hasSize(1)
        assertThat(snapshot.positions[0].positionAmt).isEqualTo(-0.0002)
    }

    @Test
    fun `fetchAccountSnapshot preserves sign fallback when side metadata is missing`() {
        val snapshot =
            adapter.fetchAccountSnapshot(
                source =
                    object : CoinbaseIntxSnapshotAdapter.Source {
                        override fun fetchPortfolioRaw(): String = """{"summary":{"buying_power":{"value":"10"}}}"""

                        override fun fetchPositionsRaw(): String =
                            """
                            {
                              "positions": [
                                {"symbol":"BTC-PERP-INTX","net_size":"-0.0002","entry_vwap":{"value":"73000"},"unrealized_pnl":{"value":"0"},"leverage":"1"}
                              ]
                            }
                            """.trimIndent()
                    },
            )

        assertThat(snapshot.positions).hasSize(1)
        assertThat(snapshot.positions[0].positionAmt).isEqualTo(-0.0002)
    }

    @Test
    fun `fetchAccountSnapshot uses nested side metadata when top-level side is absent`() {
        val snapshot =
            adapter.fetchAccountSnapshot(
                source =
                    object : CoinbaseIntxSnapshotAdapter.Source {
                        override fun fetchPortfolioRaw(): String = """{"summary":{"buying_power":{"value":"10"}}}"""

                        override fun fetchPositionsRaw(): String =
                            """
                            {
                              "positions": [
                                {"symbol":"BTC-PERP-INTX","net_size":"0.0002","position":{"side":"SHORT"},"entry_vwap":{"value":"73000"},"unrealized_pnl":{"value":"0"},"leverage":"1"}
                              ]
                            }
                            """.trimIndent()
                    },
            )

        assertThat(snapshot.positions).hasSize(1)
        assertThat(snapshot.positions[0].positionAmt).isEqualTo(-0.0002)
    }

    @Test
    fun `fetchAccountSnapshot recognizes NET_SHORT side token`() {
        val snapshot =
            adapter.fetchAccountSnapshot(
                source =
                    object : CoinbaseIntxSnapshotAdapter.Source {
                        override fun fetchPortfolioRaw(): String = """{"summary":{"buying_power":{"value":"10"}}}"""

                        override fun fetchPositionsRaw(): String =
                            """
                            {
                              "positions": [
                                {"symbol":"BTC-PERP-INTX","net_size":"0.0002","direction":"NET_SHORT","entry_vwap":{"value":"73000"},"unrealized_pnl":{"value":"0"},"leverage":"1"}
                              ]
                            }
                            """.trimIndent()
                    },
            )

        assertThat(snapshot.positions).hasSize(1)
        assertThat(snapshot.positions[0].positionAmt).isEqualTo(-0.0002)
    }

    @Test
    fun `fetchAccountSnapshot recognizes POSITION_SIDE_SHORT token`() {
        val snapshot =
            adapter.fetchAccountSnapshot(
                source =
                    object : CoinbaseIntxSnapshotAdapter.Source {
                        override fun fetchPortfolioRaw(): String = """{"summary":{"buying_power":{"value":"10"}}}"""

                        override fun fetchPositionsRaw(): String =
                            """
                            {
                              "positions": [
                                {"symbol":"BTC-PERP-INTX","net_size":"0.0002","position_side":"POSITION_SIDE_SHORT","entry_vwap":{"value":"73000"},"unrealized_pnl":{"value":"0"},"leverage":"1"}
                              ]
                            }
                            """.trimIndent()
                    },
            )

        assertThat(snapshot.positions).hasSize(1)
        assertThat(snapshot.positions[0].positionAmt).isEqualTo(-0.0002)
    }
}
