package com.banjii.bot.exchange.coinbase

import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.format.DateTimeFormatter

private const val DEFAULT_COINBASE_ISSUER = "coinbase-cloud"
private const val HTTP_OK_MIN = 200
private const val HTTP_OK_MAX = 299

/** Enough of a rejection body to diagnose it, short enough not to flood a log line. */
private const val RAW_BODY_LOG_LIMIT = 600

class CoinbaseOrderExecutionClient(
    private val apiKey: String,
    rawSecret: String,
    private val issuer: String = DEFAULT_COINBASE_ISSUER,
    private val baseUrl: String = CoinbaseApi.BASE_URL,
    private val httpClient: HttpClient = HttpClient.newHttpClient(),
) {
    private val signer = CoinbaseJwtSigner(apiKey = apiKey, rawSecret = rawSecret, issuer = issuer)
    private val objectMapper = jacksonObjectMapper()
    private val host = URI(baseUrl).host

    fun createMarketOrder(request: CoinbaseCreateOrderRequest): CoinbaseCreateOrderResult = submitOrder(buildMarketOrderPayload(request))

    /**
     * Submits a resting entry: a post-only limit order Coinbase holds until [
     * CoinbaseCreateLimitOrderRequest.endTime], carrying the same protective bracket as a market
     * entry.
     *
     * A failed result is not necessarily an error here. `post_only` makes "the market moved and the
     * order would have crossed" an ordinary outcome, reported the same way as a genuine rejection —
     * callers must classify before treating it as a fault.
     */
    fun createLimitOrder(request: CoinbaseCreateLimitOrderRequest): CoinbaseCreateOrderResult = submitOrder(buildLimitOrderPayload(request))

    fun createStopLimitOrder(request: CoinbaseCreateStopOrderRequest): CoinbaseCreateOrderResult =
        submitOrder(
            mapOf(
                "client_order_id" to request.clientOrderId,
                "product_id" to request.productId,
                "side" to request.side,
                "order_configuration" to
                    mapOf(
                        "stop_limit_stop_limit_gtc" to
                            mapOf(
                                "base_size" to request.baseSize,
                                "limit_price" to request.limitPrice,
                                "stop_price" to request.stopPrice,
                                "stop_direction" to request.stopDirection,
                            ),
                    ),
                "leverage" to request.leverage,
                "margin_type" to request.marginType,
            ),
        )

    /**
     * Closes the position in [productId] without naming a size.
     *
     * `size` is optional in the API and its omitted behaviour is **undocumented** — see
     * [CoinbaseApi.CLOSE_POSITION_PATH]. Omitting it is the deliberate choice: sizing it here races a
     * funding settlement or a partial fill between the read and the order, and a close that misses by a
     * fraction leaves a residual short against no spot.
     */
    fun closePosition(
        productId: String,
        clientOrderId: String,
    ): CoinbaseCreateOrderResult =
        submitOrder(
            payload = mapOf("client_order_id" to clientOrderId, "product_id" to productId),
            path = CoinbaseApi.CLOSE_POSITION_PATH,
        )

    /**
     * POSTs an order payload and reads the venue's answer. Every order type differs only in its
     * payload; the submit, the status check and the success/error extraction were identical, and a
     * third copy for limit orders would have been the point where they drifted apart.
     *
     * [path] varies only for `close_position`, which is a different endpoint with the same envelope.
     */
    private fun submitOrder(
        payload: Map<String, Any>,
        path: String = CoinbaseApi.ORDERS_PATH,
    ): CoinbaseCreateOrderResult {
        val body = objectMapper.writeValueAsString(payload)
        val jwt = signer.buildRestJwt(method = "POST", host = host, path = path)
        val response = sendPost(path = path, jwt = jwt, body = body)
        if (response.statusCode() !in HTTP_OK_MIN..HTTP_OK_MAX) {
            return CoinbaseCreateOrderResult(
                success = false,
                orderId = null,
                errorMessage = "HTTP ${response.statusCode()}: ${extractErrorMessage(response.body())}",
            )
        }
        val node = objectMapper.readTree(response.body())
        val success = node["success"]?.asBoolean() ?: false
        return CoinbaseCreateOrderResult(
            success = success,
            orderId = node["success_response"]?.get("order_id")?.stringOrNull(),
            errorMessage = if (success) null else extractErrorMessage(response.body()),
        )
    }

    fun getHistoricalOrder(orderId: String): CoinbaseGetOrderResult {
        val path = "${CoinbaseApi.HISTORICAL_ORDERS_PATH}/$orderId"
        val jwt = signer.buildRestJwt(method = "GET", host = host, path = path)
        val httpRequest =
            HttpRequest.newBuilder(URI("$baseUrl$path"))
                .header("Authorization", "Bearer $jwt")
                .header("Accept", "application/json")
                .GET()
                .build()
        val response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in HTTP_OK_MIN..HTTP_OK_MAX) {
            return CoinbaseGetOrderResult(
                success = false,
                orderId = orderId,
                status = null,
                rejectReason = null,
                rejectMessage = null,
                filledSize = null,
                averageFilledPrice = null,
                totalFees = null,
                feeCurrency = null,
                errorMessage = "HTTP ${response.statusCode()}: ${response.body()}",
            )
        }
        val node = objectMapper.readTree(response.body())
        val orderNode = node["order"]
        return CoinbaseGetOrderResult(
            success = orderNode != null && !orderNode.isMissingNode,
            orderId = orderNode?.get("order_id")?.stringOrNull() ?: orderId,
            status = orderNode?.get("status")?.stringOrNull(),
            rejectReason = orderNode?.get("reject_reason")?.stringOrNull(),
            rejectMessage = orderNode?.get("reject_message")?.stringOrNull(),
            filledSize = orderNode?.get("filled_size")?.stringOrNull(),
            averageFilledPrice = orderNode?.get("average_filled_price")?.stringOrNull(),
            totalFees = orderNode?.get("total_fees")?.stringOrNull(),
            feeCurrency = orderNode?.get("fee_currency")?.stringOrNull(),
            errorMessage = if (orderNode == null || orderNode.isMissingNode) "Missing order in response" else null,
        )
    }

    fun allocateIntxPortfolio(request: CoinbaseIntxAllocateRequest): CoinbaseIntxAllocateResult {
        val payload =
            mapOf(
                "portfolio_uuid" to request.portfolioUuid,
                "symbol" to request.symbol,
                "amount" to request.amount,
                "currency" to request.currency,
            )
        val body = objectMapper.writeValueAsString(payload)
        val jwt = signer.buildRestJwt(method = "POST", host = host, path = CoinbaseApi.INTX_ALLOCATE_PATH)
        val httpRequest =
            HttpRequest.newBuilder(URI("$baseUrl${CoinbaseApi.INTX_ALLOCATE_PATH}"))
                .header("Authorization", "Bearer $jwt")
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build()
        val response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in HTTP_OK_MIN..HTTP_OK_MAX) {
            return CoinbaseIntxAllocateResult(
                success = false,
                errorMessage = "HTTP ${response.statusCode()}: ${response.body()}",
            )
        }

        return CoinbaseIntxAllocateResult(success = true, errorMessage = null)
    }

    fun listOpenOrders(productId: String): List<CoinbaseOpenOrderSummary> {
        val queryPath =
            "${CoinbaseApi.HISTORICAL_ORDERS_BATCH_PATH}?product_id=${encode(productId)}&order_status=OPEN&limit=100"
        val jwt = signer.buildRestJwt(method = "GET", host = host, path = CoinbaseApi.HISTORICAL_ORDERS_BATCH_PATH)
        val response = sendGet(path = queryPath, jwt = jwt)
        if (response.statusCode() !in HTTP_OK_MIN..HTTP_OK_MAX) {
            error("Coinbase open-order query failed (${response.statusCode()}): ${response.body()}")
        }
        val node = objectMapper.readTree(response.body())
        val orders = node["orders"] ?: return emptyList()
        return orders.map { order ->
            val orderConfiguration = order["order_configuration"]
            val attachedOrderConfiguration = order["attached_order_configuration"]
            val triggerBracket =
                orderConfiguration?.get("trigger_bracket_gtc")
                    ?: orderConfiguration?.get("trigger_bracket_gtd")
                    ?: attachedOrderConfiguration?.get("trigger_bracket_gtc")
                    ?: attachedOrderConfiguration?.get("trigger_bracket_gtd")
            val stopLimit =
                orderConfiguration?.get("stop_limit_stop_limit_gtc")
                    ?: orderConfiguration?.get("stop_limit_stop_limit_gtd")
            CoinbaseOpenOrderSummary(
                orderId = order["order_id"]?.stringOrNull().orEmpty(),
                productId = order["product_id"]?.stringOrNull(),
                side = order["side"]?.stringOrNull(),
                orderType = order["order_type"]?.stringOrNull(),
                status = order["status"]?.stringOrNull(),
                price = order["price"]?.stringOrNull(),
                orderConfigurationType = orderConfiguration.firstFieldNameOrNull(),
                attachedOrderConfigurationType = attachedOrderConfiguration.firstFieldNameOrNull(),
                limitPrice = triggerBracket?.get("limit_price")?.stringOrNull(),
                stopTriggerPrice = triggerBracket?.get("stop_trigger_price")?.stringOrNull(),
                stopPrice = stopLimit?.get("stop_price")?.stringOrNull(),
                originatingOrderId = order["originating_order_id"]?.stringOrNull(),
                attachedOrderId = order["attached_order_id"]?.stringOrNull(),
            )
        }.filter { it.orderId.isNotBlank() }
    }

    fun listFilledOrders(productId: String): List<CoinbaseHistoricalOrderSummary> {
        val queryPath =
            "${CoinbaseApi.HISTORICAL_ORDERS_BATCH_PATH}?product_id=${encode(productId)}&order_status=FILLED&limit=100"
        val jwt = signer.buildRestJwt(method = "GET", host = host, path = CoinbaseApi.HISTORICAL_ORDERS_BATCH_PATH)
        val response = sendGet(path = queryPath, jwt = jwt)
        if (response.statusCode() !in HTTP_OK_MIN..HTTP_OK_MAX) {
            error("Coinbase filled-order query failed (${response.statusCode()}): ${response.body()}")
        }
        val node = objectMapper.readTree(response.body())
        val orders = node["orders"] ?: return emptyList()
        return orders.map { order ->
            val orderConfiguration = order["order_configuration"]
            val attachedOrderConfiguration = order["attached_order_configuration"]
            CoinbaseHistoricalOrderSummary(
                orderId = order["order_id"]?.stringOrNull().orEmpty(),
                productId = order["product_id"]?.stringOrNull(),
                side = order["side"]?.stringOrNull(),
                status = order["status"]?.stringOrNull(),
                createdTime = order["created_time"]?.stringOrNull(),
                lastFillTime = order["last_fill_time"]?.stringOrNull(),
                filledSize = order["filled_size"]?.stringOrNull(),
                averageFilledPrice = order["average_filled_price"]?.stringOrNull(),
                orderType = order["order_type"]?.stringOrNull(),
                orderConfigurationType = orderConfiguration.firstFieldNameOrNull(),
                attachedOrderConfigurationType = attachedOrderConfiguration.firstFieldNameOrNull(),
                originatingOrderId = order["originating_order_id"]?.stringOrNull(),
                attachedOrderId = order["attached_order_id"]?.stringOrNull(),
            )
        }.filter { it.orderId.isNotBlank() }
    }

    fun editStopOrder(request: CoinbaseEditStopOrderRequest): CoinbaseCreateOrderResult {
        val payload =
            mutableMapOf<String, Any>(
                "order_id" to request.orderId,
                "size" to request.size,
                "stop_price" to request.stopPrice,
            ).apply {
                request.price?.takeIf { it.isNotBlank() }?.let { put("price", it) }
                request.averageEntryPrice?.takeIf { it.isNotBlank() }?.let { put("average_entry_price", it) }
            }
        val body = objectMapper.writeValueAsString(payload)
        val jwt = signer.buildRestJwt(method = "POST", host = host, path = CoinbaseApi.EDIT_ORDER_PATH)
        val response = sendPost(path = CoinbaseApi.EDIT_ORDER_PATH, jwt = jwt, body = body)
        if (response.statusCode() !in HTTP_OK_MIN..HTTP_OK_MAX) {
            return CoinbaseCreateOrderResult(
                success = false,
                orderId = request.orderId,
                errorMessage = "HTTP ${response.statusCode()}: ${extractErrorMessage(response.body())}",
            )
        }
        val node = objectMapper.readTree(response.body())
        val success = node["success"]?.asBoolean() ?: false
        return CoinbaseCreateOrderResult(
            success = success,
            orderId = request.orderId,
            errorMessage = if (success) null else extractErrorMessage(response.body()),
        )
    }

    fun cancelOrders(orderIds: List<String>): CoinbaseCancelOrdersResult {
        if (orderIds.isEmpty()) {
            return CoinbaseCancelOrdersResult(success = true, canceledOrderIds = emptyList(), errorMessage = null)
        }
        val payload = mapOf("order_ids" to orderIds)
        val body = objectMapper.writeValueAsString(payload)
        val jwt = signer.buildRestJwt(method = "POST", host = host, path = CoinbaseApi.CANCEL_ORDERS_PATH)
        val response = sendPost(path = CoinbaseApi.CANCEL_ORDERS_PATH, jwt = jwt, body = body)
        if (response.statusCode() !in HTTP_OK_MIN..HTTP_OK_MAX) {
            return CoinbaseCancelOrdersResult(
                success = false,
                canceledOrderIds = emptyList(),
                errorMessage = "HTTP ${response.statusCode()}: ${extractErrorMessage(response.body())}",
            )
        }

        val node = objectMapper.readTree(response.body())
        val results = node["results"]
        if (results != null && results.isArray) {
            val failed = results.firstOrNull { result -> !(result["success"]?.asBoolean() ?: false) }
            if (failed != null) {
                return CoinbaseCancelOrdersResult(
                    success = false,
                    canceledOrderIds = emptyList(),
                    errorMessage =
                        failed["failure_reason"]?.stringOrNull()
                            ?: failed["error_message"]?.stringOrNull()
                            ?: "UNKNOWN: cancel failed",
                )
            }
        }

        return CoinbaseCancelOrdersResult(
            success = true,
            canceledOrderIds = orderIds,
            errorMessage = null,
        )
    }

    private fun JsonNode.stringOrNull(): String? =
        if (isNull || isMissingNode) {
            null
        } else {
            toString().trim('"').takeIf { it.isNotBlank() }
        }

    private fun JsonNode?.firstFieldNameOrNull(): String? =
        takeUnless { it == null || it.isNull || it.isMissingNode || !it.isObject }
            ?.propertyNames()
            ?.firstOrNull()

    private fun sendGet(
        path: String,
        jwt: String,
    ): HttpResponse<String> {
        val request =
            HttpRequest.newBuilder(URI("$baseUrl$path"))
                .header("Authorization", "Bearer $jwt")
                .header("Accept", "application/json")
                .GET()
                .build()
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString())
    }

    private fun sendPost(
        path: String,
        jwt: String,
        body: String,
    ): HttpResponse<String> {
        val request =
            HttpRequest.newBuilder(URI("$baseUrl$path"))
                .header("Authorization", "Bearer $jwt")
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build()
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString())
    }

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

    /**
     * Every reason the venue gave, not the first one it happened to list.
     *
     * Coinbase reports more than one fault per rejection and `preview_failure_reason` carries only one of
     * them. On 2026-08-16 three carry shorts were refused as `PREVIEW_INVALID_BASE_SIZE_TOO_SMALL` for
     * sizes an order of magnitude above both venues' published minimums; the order preview showed the
     * same request failing `['PREVIEW_INVALID_BASE_SIZE_TOO_SMALL', 'PREVIEW_INVALID_SIZE_PRECISION']`,
     * and precision was the real fault. Reporting one code cost an hour of chasing margin and liquidity.
     *
     * The raw body is appended because these codes are enum names with no detail in them — the fields
     * that say *which* limit was breached live elsewhere in the response, and a truncated error is
     * exactly what made this expensive.
     */
    private fun extractErrorMessage(body: String): String {
        val node = runCatching { objectMapper.readTree(body) }.getOrNull()
        if (node == null) return body.ifBlank { "Unknown execution error" }

        val named =
            listOfNotNull(
                node["error_response"]?.get("message")?.stringOrNull(),
                node["error_response"]?.get("error_details")?.stringOrNull(),
                node["error_response"]?.get("preview_failure_reason")?.stringOrNull(),
                node["error_response"]?.get("new_order_failure_reason")?.stringOrNull(),
                node["message"]?.stringOrNull(),
                node["error"]?.stringOrNull(),
            )
        // `errs` is the array form the preview endpoint returns, and the one that carried the fault the
        // single-valued fields dropped.
        val listed = node["errs"]?.mapNotNull { it.stringOrNull() }.orEmpty()
        val summary = (named + listed).distinct().joinToString(" | ").ifBlank { "Unknown execution error" }
        return "$summary — raw: ${body.take(RAW_BODY_LOG_LIMIT)}"
    }
}

private fun buildMarketOrderPayload(request: CoinbaseCreateOrderRequest): Map<String, Any> {
    val marketConfig = mutableMapOf<String, Any>()
    request.baseSize?.takeIf { it.isNotBlank() }?.let { marketConfig["base_size"] = it }
    request.quoteSize?.takeIf { it.isNotBlank() }?.let { marketConfig["quote_size"] = it }
    return mutableMapOf<String, Any>(
        "client_order_id" to request.clientOrderId,
        "product_id" to request.productId,
        "side" to request.side,
        "order_configuration" to mapOf("market_market_ioc" to marketConfig),
        "leverage" to request.leverage,
        "margin_type" to request.marginType,
    ).apply {
        request.attachedTriggerBracketGtc?.let { bracket ->
            put(
                "attached_order_configuration",
                mapOf("trigger_bracket_gtc" to buildTriggerBracketPayload(bracket)),
            )
        }
    }
}

/**
 * A good-till-date limit order, with the protective bracket attached exactly as the market path
 * attaches it.
 *
 * `attached_order_configuration` is a top-level field, not part of `order_configuration`, so the same
 * bracket rides on either order type unchanged. Verified against the live venue on 2026-08-10: the
 * documentation pairs an attached bracket with `limit_limit_gtc` and never with `gtd`, so this was
 * unverified rather than unsupported until a real order proved it.
 *
 * `end_time` is what makes the wait safe. The bot is a five-minute Lambda and cannot sit watching an
 * order; the venue expires it instead, so an unfilled entry disappears without anyone acting.
 */
private fun buildLimitOrderPayload(request: CoinbaseCreateLimitOrderRequest): Map<String, Any> =
    mutableMapOf<String, Any>(
        "client_order_id" to request.clientOrderId,
        "product_id" to request.productId,
        "side" to request.side,
        "order_configuration" to
            mapOf(
                "limit_limit_gtd" to
                    mapOf(
                        "base_size" to request.baseSize,
                        "limit_price" to request.limitPrice,
                        "end_time" to DateTimeFormatter.ISO_INSTANT.format(request.endTime),
                        "post_only" to request.postOnly,
                    ),
            ),
        "leverage" to request.leverage,
        "margin_type" to request.marginType,
    ).apply {
        request.attachedTriggerBracketGtc?.let { bracket ->
            put("attached_order_configuration", mapOf("trigger_bracket_gtc" to buildTriggerBracketPayload(bracket)))
        }
    }

private fun buildTriggerBracketPayload(bracket: CoinbaseAttachedTriggerBracketGtc): Map<String, String> =
    mutableMapOf<String, String>().apply {
        bracket.baseSize?.takeIf { it.isNotBlank() }?.let { put("base_size", it) }
        bracket.limitPrice?.takeIf { it.isNotBlank() }?.let { put("limit_price", it) }
        bracket.stopTriggerPrice?.takeIf { it.isNotBlank() }?.let { put("stop_trigger_price", it) }
    }
