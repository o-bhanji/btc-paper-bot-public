package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseCancelOrdersResult
import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderResult
import com.banjii.bot.exchange.coinbase.CoinbaseCreateStopOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseEditStopOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseOpenOrderSummary
import com.banjii.bot.execution.futures.ports.CoinbaseIntxOrderSubmissionPort
import com.banjii.bot.model.OrderSide
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CoinbaseIntxProtectiveStopManagerTest {
    @Test
    fun `hasOpenProtectiveStop returns true when matching stop exists`() {
        val port =
            FakeOrderSubmissionPort(
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "stop-1",
                            productId = "BTC-PERP-INTX",
                            side = "SELL",
                            orderType = "STOP_LIMIT",
                            status = "OPEN",
                        ),
                    ),
            )
        val manager =
            CoinbaseIntxProtectiveStopManager(
                productId = "BTC-PERP-INTX",
                orderExecutionClient = null,
                orderSubmissionPort = port,
            )

        assertThat(manager.hasOpenProtectiveStop(side = OrderSide.SELL)).isTrue()
    }

    @Test
    fun `hasOpenProtectiveStop returns true for matching bracket stop`() {
        val port =
            FakeOrderSubmissionPort(
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "bracket-1",
                            productId = "BTC-PERP-INTX",
                            side = "SELL",
                            orderType = "BRACKET",
                            status = "OPEN",
                            price = "65000",
                            orderConfigurationType = "trigger_bracket_gtc",
                            limitPrice = "65100",
                            stopTriggerPrice = "64000",
                        ),
                    ),
            )
        val manager =
            CoinbaseIntxProtectiveStopManager(
                productId = "BTC-PERP-INTX",
                orderExecutionClient = null,
                orderSubmissionPort = port,
            )

        assertThat(manager.hasOpenProtectiveStop(side = OrderSide.SELL)).isTrue()
    }

    @Test
    fun `hasOpenProtectiveStop returns true for attached bracket when Coinbase mirrors parent side`() {
        val port =
            FakeOrderSubmissionPort(
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "bracket-1",
                            productId = "BTC-PERP-INTX",
                            side = "BUY",
                            orderType = "BRACKET",
                            status = "OPEN",
                            orderConfigurationType = "trigger_bracket_gtc",
                            stopTriggerPrice = "64000",
                            originatingOrderId = "parent-1",
                        ),
                    ),
            )
        val manager =
            CoinbaseIntxProtectiveStopManager(
                productId = "BTC-PERP-INTX",
                orderExecutionClient = null,
                orderSubmissionPort = port,
            )

        assertThat(manager.hasOpenProtectiveStop(side = OrderSide.SELL)).isTrue()
    }

    @Test
    fun `editExistingAttachedProtectiveStop edits matching bracket stop`() {
        val port =
            FakeOrderSubmissionPort(
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "bracket-1",
                            productId = "BTC-PERP-INTX",
                            side = "SELL",
                            orderType = "BRACKET",
                            status = "OPEN",
                            price = "65000",
                            orderConfigurationType = "trigger_bracket_gtc",
                            limitPrice = "65100",
                            stopTriggerPrice = "64000",
                        ),
                    ),
            )
        val manager =
            CoinbaseIntxProtectiveStopManager(
                productId = "BTC-PERP-INTX",
                orderExecutionClient = null,
                orderSubmissionPort = port,
            )

        val result =
            manager.editExistingAttachedProtectiveStop(
                CoinbaseAttachedProtectiveStopEditRequest(
                    side = OrderSide.SELL,
                    stopPrice = "64100",
                    plannedReplacementLimitPrice = "64035",
                    size = "0.00310000",
                    averageEntryPrice = "65000.00",
                ),
            )

        assertThat(result?.success).isTrue()
        assertThat(port.lastEditRequest?.orderId).isEqualTo("bracket-1")
        assertThat(port.lastEditRequest?.stopPrice).isEqualTo("64100")
        assertThat(port.lastEditRequest?.price).isNull()
        assertThat(port.lastEditRequest?.size).isEqualTo("0.00310000")
        assertThat(port.lastEditRequest?.averageEntryPrice).isEqualTo("65000.00")
    }

    @Test
    fun `editExistingAttachedProtectiveStop edits attached bracket when Coinbase mirrors parent side`() {
        val port =
            FakeOrderSubmissionPort(
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "bracket-1",
                            productId = "BTC-PERP-INTX",
                            side = "BUY",
                            orderType = "BRACKET",
                            status = "OPEN",
                            price = "65000",
                            orderConfigurationType = "trigger_bracket_gtc",
                            stopTriggerPrice = "64000",
                        ),
                    ),
            )
        val manager =
            CoinbaseIntxProtectiveStopManager(
                productId = "BTC-PERP-INTX",
                orderExecutionClient = null,
                orderSubmissionPort = port,
            )

        val result =
            manager.editExistingAttachedProtectiveStop(
                CoinbaseAttachedProtectiveStopEditRequest(
                    side = OrderSide.SELL,
                    stopPrice = "64100",
                    plannedReplacementLimitPrice = "64035",
                    size = "0.00310000",
                    averageEntryPrice = "65000.00",
                ),
            )

        assertThat(result?.success).isTrue()
        assertThat(port.lastEditRequest?.orderId).isEqualTo("bracket-1")
        assertThat(port.lastEditRequest?.price).isNull()
    }

    @Test
    fun `editExistingAttachedProtectiveStop omits take profit edit price when Coinbase omits one`() {
        val port =
            FakeOrderSubmissionPort(
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "bracket-1",
                            productId = "BTC-PERP-INTX",
                            side = "SELL",
                            orderType = "BRACKET",
                            status = "OPEN",
                            orderConfigurationType = "trigger_bracket_gtc",
                            stopTriggerPrice = "64000",
                        ),
                    ),
            )
        val manager =
            CoinbaseIntxProtectiveStopManager(
                productId = "BTC-PERP-INTX",
                orderExecutionClient = null,
                orderSubmissionPort = port,
            )

        val result =
            manager.editExistingAttachedProtectiveStop(
                CoinbaseAttachedProtectiveStopEditRequest(
                    side = OrderSide.SELL,
                    stopPrice = "64100",
                    plannedReplacementLimitPrice = "64035",
                    size = "0.00310000",
                    averageEntryPrice = "65000.00",
                ),
            )

        assertThat(result?.success).isTrue()
        assertThat(port.lastEditRequest?.orderId).isEqualTo("bracket-1")
        assertThat(port.lastEditRequest?.price).isNull()
        assertThat(port.lastEditRequest?.stopPrice).isEqualTo("64100")
    }

    @Test
    fun `editExistingAttachedProtectiveStop omits buy-side take profit edit price`() {
        val port =
            FakeOrderSubmissionPort(
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "bracket-1",
                            productId = "BTC-PERP-INTX",
                            side = "BUY",
                            orderType = "BRACKET",
                            status = "OPEN",
                            orderConfigurationType = "trigger_bracket_gtc",
                            stopTriggerPrice = "66000",
                        ),
                    ),
            )
        val manager =
            CoinbaseIntxProtectiveStopManager(
                productId = "BTC-PERP-INTX",
                orderExecutionClient = null,
                orderSubmissionPort = port,
            )

        val result =
            manager.editExistingAttachedProtectiveStop(
                CoinbaseAttachedProtectiveStopEditRequest(
                    side = OrderSide.BUY,
                    stopPrice = "65900",
                    plannedReplacementLimitPrice = "65965",
                    size = "0.00310000",
                    averageEntryPrice = "65000.00",
                ),
            )

        assertThat(result?.success).isTrue()
        assertThat(port.lastEditRequest?.orderId).isEqualTo("bracket-1")
        assertThat(port.lastEditRequest?.price).isNull()
        assertThat(port.lastEditRequest?.stopPrice).isEqualTo("65900")
    }

    @Test
    fun `cancelExistingProtectiveStops returns true when no matching stops`() {
        val port = FakeOrderSubmissionPort(openOrders = emptyList())
        val manager =
            CoinbaseIntxProtectiveStopManager(
                productId = "BTC-PERP-INTX",
                orderExecutionClient = null,
                orderSubmissionPort = port,
            )

        val result = manager.cancelExistingProtectiveStops(side = OrderSide.SELL)

        assertThat(result).isTrue()
        assertThat(port.canceledIds).isEmpty()
    }

    @Test
    fun `cancelExistingProtectiveStops cancels matching stop orders`() {
        val port =
            FakeOrderSubmissionPort(
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "stop-1",
                            productId = "BTC-PERP-INTX",
                            side = "SELL",
                            orderType = "STOP_LIMIT",
                            status = "OPEN",
                        ),
                        CoinbaseOpenOrderSummary(
                            orderId = "other-1",
                            productId = "BTC-PERP-INTX",
                            side = "BUY",
                            orderType = "LIMIT",
                            status = "OPEN",
                        ),
                    ),
            )
        val manager =
            CoinbaseIntxProtectiveStopManager(
                productId = "BTC-PERP-INTX",
                orderExecutionClient = null,
                orderSubmissionPort = port,
            )

        val result = manager.cancelExistingProtectiveStops(side = OrderSide.SELL)

        assertThat(result).isTrue()
        assertThat(port.canceledIds).containsExactly("stop-1")
    }

    @Test
    fun `cancelExistingProtectiveStops cancels attached bracket when Coinbase mirrors parent side`() {
        val port =
            FakeOrderSubmissionPort(
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "bracket-1",
                            productId = "BTC-PERP-INTX",
                            side = "BUY",
                            orderType = "BRACKET",
                            status = "OPEN",
                            orderConfigurationType = "trigger_bracket_gtc",
                            stopTriggerPrice = "64000",
                        ),
                    ),
            )
        val manager =
            CoinbaseIntxProtectiveStopManager(
                productId = "BTC-PERP-INTX",
                orderExecutionClient = null,
                orderSubmissionPort = port,
            )

        val result = manager.cancelExistingProtectiveStops(side = OrderSide.SELL)

        assertThat(result).isTrue()
        assertThat(port.canceledIds).containsExactly("bracket-1")
    }

    @Test
    fun `stale side cleanup does not cancel attached bracket when Coinbase mirrors parent side`() {
        val port =
            FakeOrderSubmissionPort(
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "bracket-1",
                            productId = "BTC-PERP-INTX",
                            side = "BUY",
                            orderType = "BRACKET",
                            status = "OPEN",
                            orderConfigurationType = "trigger_bracket_gtc",
                            stopTriggerPrice = "64000",
                        ),
                    ),
            )
        val manager =
            CoinbaseIntxProtectiveStopManager(
                productId = "BTC-PERP-INTX",
                orderExecutionClient = null,
                orderSubmissionPort = port,
            )

        val result = manager.cancelProtectiveStops(side = OrderSide.BUY, abortOnFailure = false)

        assertThat(result).isTrue()
        assertThat(port.canceledIds).isEmpty()
    }

    @Test
    fun `cancelExistingProtectiveStops returns false when cancel fails`() {
        val port =
            FakeOrderSubmissionPort(
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "stop-1",
                            productId = "BTC-PERP-INTX",
                            side = "SELL",
                            orderType = "STOP_LIMIT",
                            status = "OPEN",
                        ),
                    ),
                cancelSuccess = false,
            )
        val manager =
            CoinbaseIntxProtectiveStopManager(
                productId = "BTC-PERP-INTX",
                orderExecutionClient = null,
                orderSubmissionPort = port,
            )

        val result = manager.cancelExistingProtectiveStops(side = OrderSide.SELL)

        assertThat(result).isFalse()
        assertThat(port.canceledIds).containsExactly("stop-1")
    }

    @Test
    fun `cancelAllProtectiveStops cancels both buy and sell stop orders`() {
        val port =
            FakeOrderSubmissionPort(
                openOrders =
                    listOf(
                        CoinbaseOpenOrderSummary(
                            orderId = "stop-buy",
                            productId = "BTC-PERP-INTX",
                            side = "BUY",
                            orderType = "STOP_LIMIT",
                            status = "OPEN",
                        ),
                        CoinbaseOpenOrderSummary(
                            orderId = "stop-sell",
                            productId = "BTC-PERP-INTX",
                            side = "SELL",
                            orderType = "STOP_LIMIT",
                            status = "OPEN",
                        ),
                    ),
            )
        val manager =
            CoinbaseIntxProtectiveStopManager(
                productId = "BTC-PERP-INTX",
                orderExecutionClient = null,
                orderSubmissionPort = port,
            )

        val result = manager.cancelAllProtectiveStops()

        assertThat(result).isTrue()
        assertThat(port.canceledIds).containsExactlyInAnyOrder("stop-buy", "stop-sell")
    }

    private class FakeOrderSubmissionPort(
        private val openOrders: List<CoinbaseOpenOrderSummary>,
        private val cancelSuccess: Boolean = true,
    ) : CoinbaseIntxOrderSubmissionPort {
        var canceledIds: List<String> = emptyList()
        var lastEditRequest: CoinbaseEditStopOrderRequest? = null

        override fun createMarketOrder(request: CoinbaseCreateOrderRequest): CoinbaseCreateOrderResult =
            CoinbaseCreateOrderResult(success = true, orderId = "mkt", errorMessage = null)

        override fun createStopOrder(request: CoinbaseCreateStopOrderRequest): CoinbaseCreateOrderResult =
            CoinbaseCreateOrderResult(success = true, orderId = "stop", errorMessage = null)

        override fun editStopOrder(request: CoinbaseEditStopOrderRequest): CoinbaseCreateOrderResult {
            lastEditRequest = request
            return CoinbaseCreateOrderResult(success = true, orderId = request.orderId, errorMessage = null)
        }

        override fun listOpenOrders(productId: String): List<CoinbaseOpenOrderSummary> = openOrders

        override fun cancelOrders(orderIds: List<String>): CoinbaseCancelOrdersResult {
            canceledIds = orderIds
            return if (cancelSuccess) {
                CoinbaseCancelOrdersResult(success = true, canceledOrderIds = orderIds, errorMessage = null)
            } else {
                CoinbaseCancelOrdersResult(
                    success = false,
                    canceledOrderIds = emptyList(),
                    errorMessage = "cancel failed",
                )
            }
        }
    }
}
