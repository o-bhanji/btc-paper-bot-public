package com.banjii.bot.exchange.coinbase

import com.banjii.bot.execution.futures.CoinbaseIntxSnapshotAdapter
import com.banjii.bot.execution.futures.ports.CoinbaseIntxAllocationPort
import com.banjii.bot.execution.futures.ports.CoinbaseIntxMarketRulesPort
import com.banjii.bot.execution.futures.ports.CoinbaseIntxOrderSubmissionPort
import com.banjii.bot.execution.futures.ports.CoinbaseIntxSnapshotPort

class CoinbaseIntxSnapshotAdapterPort(
    private val readOnlyClient: CoinbaseReadOnlyClient,
    private val portfolioUuid: String,
    private val snapshotAdapter: CoinbaseIntxSnapshotAdapter = CoinbaseIntxSnapshotAdapter(),
) : CoinbaseIntxSnapshotPort {
    override fun fetchAccountSnapshot() =
        snapshotAdapter.fetchAccountSnapshot(
            source =
                object : CoinbaseIntxSnapshotAdapter.Source {
                    override fun fetchPortfolioRaw(): String = readOnlyClient.fetchIntxPortfolioRaw(portfolioUuid)

                    override fun fetchPositionsRaw(): String = readOnlyClient.fetchIntxPositionsRaw(portfolioUuid)
                },
        )
}

class CoinbaseIntxMarketRulesAdapter(
    private val readOnlyClient: CoinbaseReadOnlyClient,
) : CoinbaseIntxMarketRulesPort {
    override fun fetchProductRules(productId: String): CoinbaseProductRules = readOnlyClient.fetchProductRules(productId)
}

class CoinbaseIntxOrderSubmissionAdapter(
    private val orderExecutionClient: CoinbaseOrderExecutionClient,
) : CoinbaseIntxOrderSubmissionPort {
    override fun createMarketOrder(request: CoinbaseCreateOrderRequest): CoinbaseCreateOrderResult =
        orderExecutionClient.createMarketOrder(request)

    override fun createStopOrder(request: CoinbaseCreateStopOrderRequest): CoinbaseCreateOrderResult =
        orderExecutionClient.createStopLimitOrder(request)

    override fun listOpenOrders(productId: String): List<CoinbaseOpenOrderSummary> = orderExecutionClient.listOpenOrders(productId)

    override fun cancelOrders(orderIds: List<String>): CoinbaseCancelOrdersResult = orderExecutionClient.cancelOrders(orderIds)

    override fun editStopOrder(request: CoinbaseEditStopOrderRequest): CoinbaseCreateOrderResult =
        orderExecutionClient.editStopOrder(request)
}

class CoinbaseIntxAllocationAdapter(
    private val orderExecutionClient: CoinbaseOrderExecutionClient,
) : CoinbaseIntxAllocationPort {
    override fun allocateIntxPortfolio(request: CoinbaseIntxAllocateRequest): CoinbaseIntxAllocateResult =
        orderExecutionClient.allocateIntxPortfolio(request)
}
