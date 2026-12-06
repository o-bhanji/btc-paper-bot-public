package com.banjii.bot.execution.futures.ports

import com.banjii.bot.exchange.coinbase.CoinbaseCancelOrdersResult
import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseCreateOrderResult
import com.banjii.bot.exchange.coinbase.CoinbaseCreateStopOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseEditStopOrderRequest
import com.banjii.bot.exchange.coinbase.CoinbaseIntxAllocateRequest
import com.banjii.bot.exchange.coinbase.CoinbaseIntxAllocateResult
import com.banjii.bot.exchange.coinbase.CoinbaseOpenOrderSummary
import com.banjii.bot.exchange.coinbase.CoinbaseProductRules
import com.banjii.bot.execution.futures.FuturesLiveExecutionService

interface CoinbaseIntxSnapshotPort {
    fun fetchAccountSnapshot(): FuturesLiveExecutionService.AccountSnapshot
}

interface CoinbaseIntxMarketRulesPort {
    fun fetchProductRules(productId: String): CoinbaseProductRules
}

interface CoinbaseIntxOrderSubmissionPort {
    fun createMarketOrder(request: CoinbaseCreateOrderRequest): CoinbaseCreateOrderResult

    fun createStopOrder(request: CoinbaseCreateStopOrderRequest): CoinbaseCreateOrderResult

    fun listOpenOrders(productId: String): List<CoinbaseOpenOrderSummary>

    fun cancelOrders(orderIds: List<String>): CoinbaseCancelOrdersResult

    fun editStopOrder(request: CoinbaseEditStopOrderRequest): CoinbaseCreateOrderResult
}

interface CoinbaseIntxAllocationPort {
    fun allocateIntxPortfolio(request: CoinbaseIntxAllocateRequest): CoinbaseIntxAllocateResult
}
