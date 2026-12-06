package com.banjii.bot.exchange.coinbase

import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Public reads from **the venue that actually executes** — Advanced Trade's own product catalogue.
 *
 * Unauthenticated, so a strategy can ask what it may trade without holding credentials.
 *
 * Deliberately not [CoinbaseExchangePublicClient], which reads `api.exchange.coinbase.com`. That is
 * Coinbase Exchange, a different venue with a different catalogue, and asking it what is tradeable
 * answers a question about somewhere the orders will never go. Measured 2026-08-16: `EURC-USD` is
 * online on Exchange and **absent from Advanced Trade entirely**, so the carry universe carried one
 * coin it could neither price nor buy.
 *
 * That is the third time a Coinbase question has been answered against the wrong host in this project.
 * The rule the others produced applies here too: ask the venue that will do the thing.
 */
class CoinbaseAdvancedTradePublicClient(
    private val baseUrl: String = CoinbaseApi.BASE_URL,
    private val httpClient: HttpClient =
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS)).build(),
) {
    private val objectMapper = jacksonObjectMapper()

    /**
     * Base currencies with a live USD spot market on Advanced Trade.
     *
     * USD only, because every downstream call assumes it: the price lookup builds `<COIN>-USD`, the buy
     * is quote-sized in USD and [CoinbaseSpotClient] posts to that product. Admitting a coin that trades
     * only against EUR or USDC would put it in the universe and then fail at the order.
     *
     * `limit` is explicit because the catalogue is ~920 products and the endpoint's default page is far
     * smaller. A truncated page silently shrinks the universe, which looks like coins being delisted.
     */
    fun tradeableUsdBases(): Set<String> {
        val body =
            runCatching { get("${CoinbaseApi.PUBLIC_MARKET_PRODUCTS_PATH}?limit=$PRODUCT_PAGE_LIMIT") }
                .getOrNull() ?: return emptySet()
        val products = objectMapper.readTree(body)[PRODUCTS] ?: return emptySet()
        return products.mapNotNull { product ->
            if (product[QUOTE_CURRENCY]?.asString() != USD) return@mapNotNull null
            if (product[STATUS]?.asString() != ONLINE_STATUS) return@mapNotNull null
            // Three separate ways the venue says "listed but you cannot trade it".
            if (product[TRADING_DISABLED]?.asBoolean() == true) return@mapNotNull null
            if (product[IS_DISABLED]?.asBoolean() == true) return@mapNotNull null
            if (product[VIEW_ONLY]?.asBoolean() == true) return@mapNotNull null
            product[BASE_CURRENCY]?.asString()
        }.toSet()
    }

    private fun get(path: String): String {
        val request =
            HttpRequest.newBuilder()
                .uri(URI.create("$baseUrl$path"))
                .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
                .header("Accept", "application/json")
                .GET()
                .build()
        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() in SUCCESS_RANGE) {
            "Coinbase Advanced Trade GET $path failed: ${response.statusCode()}"
        }
        return response.body()
    }

    private companion object {
        const val PRODUCT_PAGE_LIMIT = 1000
        const val PRODUCTS = "products"
        const val QUOTE_CURRENCY = "quote_currency_id"
        const val BASE_CURRENCY = "base_currency_id"
        const val STATUS = "status"
        const val TRADING_DISABLED = "trading_disabled"
        const val IS_DISABLED = "is_disabled"
        const val VIEW_ONLY = "view_only"
        const val ONLINE_STATUS = "online"
        const val USD = "USD"
        const val CONNECT_TIMEOUT_SECONDS = 10L
        const val REQUEST_TIMEOUT_SECONDS = 30L
        val SUCCESS_RANGE = 200..299
    }
}
