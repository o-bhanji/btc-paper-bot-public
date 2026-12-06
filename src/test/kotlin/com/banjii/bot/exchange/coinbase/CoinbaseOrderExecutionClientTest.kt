package com.banjii.bot.exchange.coinbase

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CoinbaseOrderExecutionClientTest {
    @Test
    fun `createMarketOrder parses success response`() {
        val client =
            CoinbaseOrderExecutionClient(
                apiKey = "key",
                rawSecret = TEST_PEM,
                httpClient =
                    FakeHttpClient(
                        status = 200,
                        body = """{"success":true,"success_response":{"order_id":"abc-123"}}""",
                    ),
            )

        val result =
            client.createMarketOrder(
                CoinbaseCreateOrderRequest(
                    clientOrderId = "c1",
                    productId = "BTC-USD",
                    side = "BUY",
                    quoteSize = "100.00",
                    leverage = "2.00",
                ),
            )

        assertThat(result.success).isTrue()
        assertThat(result.orderId).isEqualTo("abc-123")
    }

    @Test
    fun `createMarketOrder can include stop-only attached trigger bracket configuration`() {
        val httpClient =
            FakeHttpClient(
                status = 200,
                body = """{"success":true,"success_response":{"order_id":"abc-123"}}""",
            )
        val client =
            CoinbaseOrderExecutionClient(
                apiKey = "key",
                rawSecret = TEST_PEM,
                httpClient = httpClient,
            )

        client.createMarketOrder(
            CoinbaseCreateOrderRequest(
                clientOrderId = "c1",
                productId = "BTC-PERP-INTX",
                side = "BUY",
                baseSize = "0.001",
                leverage = "1.50",
                attachedTriggerBracketGtc =
                    CoinbaseAttachedTriggerBracketGtc(
                        stopTriggerPrice = "64000.00",
                    ),
            ),
        )

        val body = httpClient.lastBody()
        assertThat(body).contains(""""attached_order_configuration"""")
        assertThat(body).contains(""""trigger_bracket_gtc":{"stop_trigger_price":"64000.00"}""")
        assertThat(body).contains(""""market_market_ioc":{"base_size":"0.001"}""")
        assertThat(body).doesNotContain(""""limit_price"""")
        assertThat(body).doesNotContain(""""trigger_bracket_gtc":{"base_size"""")
    }

    @Test
    fun `editStopOrder omits price for stop only TP SL edit payload`() {
        val httpClient =
            FakeHttpClient(
                status = 200,
                body = """{"success":true}""",
            )
        val client =
            CoinbaseOrderExecutionClient(
                apiKey = "key",
                rawSecret = TEST_PEM,
                httpClient = httpClient,
            )

        val result =
            client.editStopOrder(
                CoinbaseEditStopOrderRequest(
                    orderId = "bracket-1",
                    size = "0.00310000",
                    stopPrice = "64100",
                    averageEntryPrice = "65000.00",
                ),
            )

        assertThat(result.success).isTrue()
        assertThat(result.orderId).isEqualTo("bracket-1")
        val body = httpClient.lastBody()
        assertThat(body).contains(""""order_id":"bracket-1"""")
        assertThat(body).doesNotContain(""""price"""")
        assertThat(body).contains(""""size":"0.00310000"""")
        assertThat(body).contains(""""stop_price":"64100"""")
        assertThat(body).contains(""""average_entry_price":"65000.00"""")
        assertThat(body).doesNotContain(""""attached_order_configuration"""")
    }

    @Test
    fun `listOpenOrders parses trigger bracket protective fields`() {
        val client =
            CoinbaseOrderExecutionClient(
                apiKey = "key",
                rawSecret = TEST_PEM,
                httpClient =
                    FakeHttpClient(
                        status = 200,
                        body =
                            """
                            {
                              "orders": [
                                {
                                  "order_id": "bracket-1",
                                  "product_id": "BTC-PERP-INTX",
                                  "side": "SELL",
                                  "order_type": "BRACKET",
                                  "status": "OPEN",
                                  "price": "65000",
                                  "originating_order_id": "parent-1",
                                  "attached_order_id": "child-1",
                                  "order_configuration": {
                                    "trigger_bracket_gtc": {
                                      "limit_price": "65100",
                                      "stop_trigger_price": "64100"
                                    }
                                  },
                                  "attached_order_configuration": {
                                    "trigger_bracket_gtc": {
                                      "stop_trigger_price": "64200"
                                    }
                                  }
                                }
                              ]
                            }
                            """.trimIndent(),
                    ),
            )

        val orders = client.listOpenOrders("BTC-PERP-INTX")

        assertThat(orders).hasSize(1)
        assertThat(orders.single().orderId).isEqualTo("bracket-1")
        assertThat(orders.single().price).isEqualTo("65000")
        assertThat(orders.single().orderConfigurationType).isEqualTo("trigger_bracket_gtc")
        assertThat(orders.single().attachedOrderConfigurationType).isEqualTo("trigger_bracket_gtc")
        assertThat(orders.single().limitPrice).isEqualTo("65100")
        assertThat(orders.single().stopTriggerPrice).isEqualTo("64100")
        assertThat(orders.single().originatingOrderId).isEqualTo("parent-1")
        assertThat(orders.single().attachedOrderId).isEqualTo("child-1")
    }

    @Test
    fun `listFilledOrders parses filled order fields`() {
        val client =
            CoinbaseOrderExecutionClient(
                apiKey = "key",
                rawSecret = TEST_PEM,
                httpClient =
                    FakeHttpClient(
                        status = 200,
                        body =
                            """
                            {
                              "orders": [
                                {
                                  "order_id": "close-1",
                                  "product_id": "ETH-PERP-INTX",
                                  "side": "BUY",
                                  "order_type": "BRACKET",
                                  "status": "FILLED",
                                  "created_time": "2026-07-22T00:21:10Z",
                                  "last_fill_time": "2026-07-22T00:21:12Z",
                                  "filled_size": "0.103",
                                  "average_filled_price": "1940.51",
                                  "originating_order_id": "parent-1",
                                  "attached_order_id": "child-1",
                                  "order_configuration": {
                                    "trigger_bracket_gtc": {
                                      "stop_trigger_price": "1940.51"
                                    }
                                  }
                                }
                              ]
                            }
                            """.trimIndent(),
                    ),
            )

        val orders = client.listFilledOrders("ETH-PERP-INTX")

        assertThat(orders).hasSize(1)
        assertThat(orders.single().orderId).isEqualTo("close-1")
        assertThat(orders.single().productId).isEqualTo("ETH-PERP-INTX")
        assertThat(orders.single().side).isEqualTo("BUY")
        assertThat(orders.single().status).isEqualTo("FILLED")
        assertThat(orders.single().createdTime).isEqualTo("2026-07-22T00:21:10Z")
        assertThat(orders.single().lastFillTime).isEqualTo("2026-07-22T00:21:12Z")
        assertThat(orders.single().filledSize).isEqualTo("0.103")
        assertThat(orders.single().averageFilledPrice).isEqualTo("1940.51")
        assertThat(orders.single().orderConfigurationType).isEqualTo("trigger_bracket_gtc")
        assertThat(orders.single().originatingOrderId).isEqualTo("parent-1")
        assertThat(orders.single().attachedOrderId).isEqualTo("child-1")
    }

    @Test
    fun `getHistoricalOrder parses order status`() {
        val client =
            CoinbaseOrderExecutionClient(
                apiKey = "key",
                rawSecret = TEST_PEM,
                httpClient =
                    FakeHttpClient(
                        status = 200,
                        body =
                            """
                            {
                              "order": {
                                "order_id": "abc-123",
                                "status": "FILLED",
                                "filled_size": "0.010",
                                "average_filled_price": "68000.00",
                                "total_fees": "0.68",
                                "fee_currency": "USDC"
                              }
                            }
                            """.trimIndent(),
                    ),
            )

        val result = client.getHistoricalOrder("abc-123")

        assertThat(result.success).isTrue()
        assertThat(result.orderId).isEqualTo("abc-123")
        assertThat(result.status).isEqualTo("FILLED")
        assertThat(result.filledSize).isEqualTo("0.010")
        assertThat(result.totalFees).isEqualTo("0.68")
        assertThat(result.feeCurrency).isEqualTo("USDC")
    }
}
