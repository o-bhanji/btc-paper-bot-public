package com.banjii.bot.exchange.coinbase

import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

private const val HTTP_OK_MIN = 200
private const val HTTP_OK_MAX = 299

/**
 * Spot orders and portfolio transfers — the Primary-portfolio half of the funding-carry strategy.
 *
 * Separate from [CoinbaseOrderExecutionClient] because that client is a futures client: every payload it
 * builds carries `leverage` and `margin_type`, which a spot order must not send. Adding a spot branch
 * there would mean one class deciding, per call, whether it is trading spot or perps — exactly the
 * merged responsibility the layering rules exist to prevent.
 *
 * Grouped by **which key can do it** rather than by operation type. A Coinbase key binds to one
 * portfolio, and every method here needs the Primary key: buying the coin, selling it, and moving it to
 * and from the perpetuals portfolio.
 *
 * **Transfers survive the 2026-09-09 derivatives migration.** Coinbase's migration guide keeps
 * collateral funding on Coinbase itself while order flow moves to a Deribit gateway, so this uses
 * [CoinbaseApi.MOVE_FUNDS_PATH] and never the retiring `intx/allocate`.
 */
class CoinbaseSpotClient(
    apiKey: String,
    rawSecret: String,
    issuer: String = "coinbase-cloud",
    private val baseUrl: String = CoinbaseApi.BASE_URL,
    private val httpClient: HttpClient = HttpClient.newHttpClient(),
) {
    private val signer = CoinbaseJwtSigner(apiKey = apiKey, rawSecret = rawSecret, issuer = issuer)
    private val objectMapper = jacksonObjectMapper()
    private val host = URI(baseUrl).host

    /**
     * Buys a fixed cash amount of a coin, letting the venue decide how many units that buys.
     *
     * Quote-sized rather than base-sized because the strategy sizes positions in money. Asking for
     * units would mean computing them from a price that has already moved by the time the order lands,
     * and overshooting the intended position.
     */
    fun buy(
        productId: String,
        quoteSize: String,
        clientOrderId: String,
    ): CoinbaseCreateOrderResult =
        submitOrder(
            mapOf(
                "client_order_id" to clientOrderId,
                "product_id" to productId,
                "side" to "BUY",
                "order_configuration" to mapOf("market_market_ioc" to mapOf("quote_size" to quoteSize)),
            ),
        )

    /** Account-specific historical notes omitted from the public source. */
    fun sell(
        productId: String,
        baseSize: String,
        clientOrderId: String,
    ): CoinbaseCreateOrderResult =
        submitOrder(
            mapOf(
                "client_order_id" to clientOrderId,
                "product_id" to productId,
                "side" to "SELL",
                "order_configuration" to mapOf("market_market_ioc" to mapOf("base_size" to baseSize)),
            ),
        )

    /** Every portfolio this key can see. A transfer needs two of their UUIDs. */
    fun portfolios(): List<CoinbasePortfolioSummary> {
        val response = send("GET", CoinbaseApi.PORTFOLIOS_PATH, body = null)
        if (response.statusCode() !in HTTP_OK_MIN..HTTP_OK_MAX) return emptyList()
        return objectMapper.readTree(response.body())["portfolios"]?.mapNotNull { portfolio ->
            val uuid = portfolio["uuid"]?.stringOrNull() ?: return@mapNotNull null
            CoinbasePortfolioSummary(
                uuid = uuid,
                name = portfolio["name"]?.stringOrNull().orEmpty(),
                type = portfolio["type"]?.stringOrNull().orEmpty(),
                deleted = portfolio["deleted"]?.asBoolean() ?: false,
            )
        }.orEmpty()
    }

    /**
     * Moves an asset between two portfolios. The same call in both directions — only the UUIDs swap.
     *
     * `currency` is the **token symbol** and `value` is in **units**, not cash.
     *
     * A 200 means accepted, not settled. The caller must confirm against the destination balance —
     * which is why [com.banjii.bot.carry.CarryPhase.COLLATERAL_PENDING] exists.
     */
    fun moveFunds(request: CoinbaseMoveFundsRequest): CoinbaseMoveFundsResult {
        val payload =
            mapOf(
                "funds" to mapOf("value" to request.units, "currency" to request.currency),
                "source_portfolio_uuid" to request.sourcePortfolioUuid,
                "target_portfolio_uuid" to request.targetPortfolioUuid,
            )
        val response =
            send("POST", CoinbaseApi.MOVE_FUNDS_PATH, objectMapper.writeValueAsString(payload))
        return if (response.statusCode() in HTTP_OK_MIN..HTTP_OK_MAX) {
            CoinbaseMoveFundsResult(accepted = true, errorMessage = null)
        } else {
            CoinbaseMoveFundsResult(
                accepted = false,
                errorMessage = "HTTP ${response.statusCode()}: ${extractErrorMessage(response.body())}",
            )
        }
    }

    private fun submitOrder(payload: Map<String, Any>): CoinbaseCreateOrderResult {
        val response =
            send("POST", CoinbaseApi.ORDERS_PATH, objectMapper.writeValueAsString(payload))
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

    private fun send(
        method: String,
        path: String,
        body: String?,
    ): HttpResponse<String> {
        val jwt = signer.buildRestJwt(method = method, host = host, path = path)
        val builder =
            HttpRequest.newBuilder(URI("$baseUrl$path"))
                .header("Authorization", "Bearer $jwt")
                .header("Accept", "application/json")
        if (body == null) {
            builder.GET()
        } else {
            builder.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    /**
     * The venue's reason, not ours.
     *
     * A rejected spot order and a rejected transfer both fail for reasons only Coinbase knows —
     * insufficient funds, a size below the minimum, an asset that cannot be moved — and a generic
     * message would send someone to the logs to guess.
     */
    private fun extractErrorMessage(body: String): String {
        val node =
            runCatching { objectMapper.readTree(body) }.getOrNull()
                ?: return body.ifBlank { "Unknown error" }
        return listOfNotNull(
            node["error_response"]?.get("message")?.stringOrNull(),
            node["error_response"]?.get("preview_failure_reason")?.stringOrNull(),
            node["message"]?.stringOrNull(),
            node["error"]?.stringOrNull(),
        ).firstOrNull() ?: body.ifBlank { "Unknown error" }
    }

    private fun JsonNode.stringOrNull(): String? = if (isNull || isMissingNode) null else asString()
}
