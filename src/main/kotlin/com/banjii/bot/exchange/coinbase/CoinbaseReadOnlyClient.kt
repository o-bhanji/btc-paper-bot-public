package com.banjii.bot.exchange.coinbase

import com.banjii.bot.model.Candle
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.math.BigDecimal
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.temporal.ChronoUnit

private const val DEFAULT_COINBASE_ISSUER = "coinbase-cloud"
private const val DEFAULT_CANDLE_GRANULARITY = "ONE_HOUR"
private const val DEFAULT_CANDLE_LIMIT = 50
private const val MIN_CANDLE_LIMIT = 1
private const val MAX_CANDLE_LIMIT = 350
private const val MILLIS_PER_SECOND = 1000L
private const val EMPTY_START_TIME_SECONDS = 0L
private const val CLOSE_TIME_OFFSET_MILLIS = 1L
private const val ONE_MINUTE_SECONDS = 60L
private const val FIVE_MINUTE_SECONDS = 300L
private const val FIFTEEN_MINUTE_SECONDS = 900L
private const val THIRTY_MINUTE_SECONDS = 1800L
private const val ONE_HOUR_SECONDS = 3600L
private const val TWO_HOUR_SECONDS = 7200L
private const val SIX_HOUR_SECONDS = 21600L
private const val ONE_DAY_SECONDS = 86400L
private const val HTTP_OK_MIN = 200
private const val HTTP_OK_MAX = 299
private const val DEFAULT_PRODUCT_LIST_LIMIT = 250
private const val HISTORICAL_ORDER_LIMIT = 100

/**
 * Runaway guard on cursor following, not an expected ceiling: 50 pages is 5,000 orders, far beyond
 * any window this system reports on. Hitting it means the cursor is not advancing.
 */
private const val MAX_HISTORICAL_ORDER_PAGES = 50

class CoinbaseReadOnlyClient(
    private val apiKey: String,
    rawSecret: String,
    private val issuer: String = DEFAULT_COINBASE_ISSUER,
    private val baseUrl: String = CoinbaseApi.BASE_URL,
    private val httpClient: HttpClient = HttpClient.newHttpClient(),
) {
    data class CoinbaseProductSummary(
        val productId: String,
        val productType: String?,
    )

    private val signer = CoinbaseJwtSigner(apiKey = apiKey, rawSecret = rawSecret, issuer = issuer)
    private val objectMapper = jacksonObjectMapper()
    private val host = URI(baseUrl).host

    fun fetchKeyPermissions(): CoinbaseKeyPermissions {
        val body = get(CoinbaseApi.KEY_PERMISSIONS_PATH)
        val node = objectMapper.readTree(body)
        return CoinbaseKeyPermissions(
            canView = node["can_view"]?.asBoolean() ?: false,
            canTrade = node["can_trade"]?.asBoolean() ?: false,
            canTransfer = node["can_transfer"]?.asBoolean() ?: false,
            portfolioUuid = node["portfolio_uuid"]?.asString(),
            portfolioType = node["portfolio_type"]?.asString(),
        )
    }

    fun listAccounts(): List<CoinbaseAccountSummary> {
        val body = get(CoinbaseApi.BROKERAGE_ACCOUNTS_PATH)
        val node = objectMapper.readTree(body)
        val accounts = node["accounts"] ?: return emptyList()
        return accounts.map { account ->
            CoinbaseAccountSummary(
                uuid = account["uuid"]?.asString().orEmpty(),
                name = account["name"]?.asString().orEmpty(),
                currency = account["currency"]?.asString().orEmpty(),
                availableValue = account["available_balance"]?.get("value")?.asString().orEmpty(),
                availableCurrency = account["available_balance"]?.get("currency")?.asString().orEmpty(),
                platform = account["platform"]?.asString(),
            )
        }
    }

    fun fetchProductRules(productId: String): CoinbaseProductRules {
        val body = get("${CoinbaseApi.PRODUCTS_PATH}/$productId")
        val node = objectMapper.readTree(body)
        return CoinbaseProductRules(
            productId = node["product_id"]?.asString().orEmpty(),
            baseCurrencyId = node["base_currency_id"]?.asString().orEmpty(),
            quoteCurrencyId = node["quote_currency_id"]?.asString().orEmpty(),
            baseIncrement = node["base_increment"]?.asString().orEmpty(),
            quoteIncrement = node["quote_increment"]?.asString().orEmpty(),
            quoteMinSize = node["quote_min_size"]?.asString(),
            quoteMaxSize = node["quote_max_size"]?.asString(),
            baseMinSize = node["base_min_size"]?.asString(),
            baseMaxSize = node["base_max_size"]?.asString(),
            status = node["status"]?.asString(),
        )
    }

    fun fetchCurrentPrice(productId: String): Double {
        val body = get("${CoinbaseApi.PRODUCTS_PATH}/$productId")
        val node = objectMapper.readTree(body)
        return node["price"]?.asString()?.toDoubleOrNull()
            ?: error("Missing price for productId=$productId")
    }

    /**
     * Top of book for one product.
     *
     * `fetchCurrentPrice` returns the last trade, which is the wrong reference for a resting order: it
     * can sit on either side of the spread, or outside it entirely on a thin book. Pricing a
     * `post_only` order from it risks a rejection rather than a fill.
     *
     * Throws when the venue returns no book, or a book whose top-of-book prices are missing,
     * unparseable, or non-positive — matching [fetchCurrentPrice]. A crossed book is *not* an error;
     * it is reported through [CoinbaseBestQuote.crossed] for the caller to act on.
     */
    fun fetchBestQuote(productId: String): CoinbaseBestQuote {
        val body = get("${CoinbaseApi.BEST_BID_ASK_PATH}?product_ids=${encode(productId)}")
        val node = objectMapper.readTree(body)
        val book =
            node["pricebooks"]?.firstOrNull { it["product_id"]?.asString() == productId }
                ?: error("Missing best bid/ask book for productId=$productId")
        val bid = book["bids"]?.firstOrNull() ?: error("Empty bid side for productId=$productId")
        val ask = book["asks"]?.firstOrNull() ?: error("Empty ask side for productId=$productId")
        return CoinbaseBestQuote(
            productId = productId,
            bidPrice = bid.requirePositive("bid price", productId),
            bidSize = bid["size"]?.asString()?.toDoubleOrNull() ?: 0.0,
            askPrice = ask.requirePositive("ask price", productId),
            askSize = ask["size"]?.asString()?.toDoubleOrNull() ?: 0.0,
            at = book["time"]?.asString(),
        )
    }

    private fun JsonNode.requirePositive(
        label: String,
        productId: String,
    ): Double {
        val value = this["price"]?.asString()?.toDoubleOrNull()
        require(value != null && value > 0.0) {
            "Invalid $label '${this["price"]?.asString()}' for productId=$productId"
        }
        return value
    }

    fun fetchFuturesFundingSnapshot(productId: String): CoinbaseFuturesFundingSnapshot {
        val body = get("${CoinbaseApi.PRODUCTS_PATH}/$productId")
        val node = objectMapper.readTree(body)
        val futureDetails = node["future_product_details"]
        val perpetualDetails = futureDetails?.get("perpetual_details")
        val rawFundingRate =
            perpetualDetails?.get("funding_rate")?.asString()
                ?: futureDetails?.get("funding_rate")?.asString()
                ?: error("Missing futures funding_rate for productId=$productId")
        return CoinbaseFuturesFundingSnapshot(
            productId = node["product_id"]?.asString().orEmpty().ifBlank { productId },
            fundingRatePercentPerHour = rawFundingRate.toFundingRatePercentPerHour(productId),
            rawFundingRate = rawFundingRate,
            fundingTime =
                perpetualDetails?.get("funding_time")?.asString()
                    ?: futureDetails?.get("funding_time")?.asString(),
            fundingInterval = futureDetails?.get("funding_interval")?.asString(),
            openInterest =
                perpetualDetails?.get("open_interest")?.asString()
                    ?: futureDetails?.get("open_interest")?.asString(),
            indexPrice = futureDetails?.get("index_price")?.asString()?.toDoubleOrNull(),
            markPrice = node["price"]?.asString()?.toDoubleOrNull(),
        )
    }

    fun listProductIds(limit: Int = DEFAULT_PRODUCT_LIST_LIMIT): List<String> {
        val body = get("${CoinbaseApi.PRODUCTS_PATH}?limit=$limit")
        val node = objectMapper.readTree(body)
        val products = node["products"] ?: return emptyList()
        return products.mapNotNull { product -> product["product_id"]?.asString() }
    }

    /**
     * @param productType `"FUTURE"` to reach the INTX perpetuals. The endpoint defaults to spot, and
     *   the default silently fills the whole page with spot pairs — 500 of them, none tradeable by
     *   this system — so an unfiltered call looks like "no perps exist" rather than "wrong query".
     * @param contractExpiryType `"PERPETUAL"` to exclude dated futures once [productType] is FUTURE.
     */
    fun listProductSummaries(
        limit: Int = DEFAULT_PRODUCT_LIST_LIMIT,
        productType: String? = null,
        contractExpiryType: String? = null,
    ): List<CoinbaseProductSummary> {
        val query =
            buildString {
                append("?limit=$limit")
                productType?.let { append("&product_type=$it") }
                contractExpiryType?.let { append("&contract_expiry_type=$it") }
            }
        val body = get("${CoinbaseApi.PRODUCTS_PATH}$query")
        val node = objectMapper.readTree(body)
        val products = node["products"] ?: return emptyList()
        return products.map { product ->
            CoinbaseProductSummary(
                productId = product["product_id"]?.asString().orEmpty(),
                productType = product["product_type"]?.asString(),
            )
        }
    }

    /**
     * Raw fee-tier summary. Read-only: the system currently has no concept of maker versus taker and
     * submits every order as `market_market_ioc`, so this is the only way to learn what passive
     * execution would cost.
     */
    fun fetchTransactionSummaryRaw(): String = get(CoinbaseApi.TRANSACTION_SUMMARY_PATH)

    fun fetchIntxPortfolioRaw(portfolioUuid: String): String = get("${CoinbaseApi.INTX_PORTFOLIO_PATH}/$portfolioUuid")

    /**
     * The account's total value, as the venue reports it.
     *
     * `total_balance` is collateral plus realised P&L. Combined with `unrealized_pnl` it gives what
     * the account would be worth if every position closed now — the number a daily equity series
     * needs, and the only P&L instrument this system has that a withdrawal cannot corrupt.
     *
     * Returns null when the response carries no balance rather than defaulting to zero: a zero would
     * appear on the equity curve as a total loss.
     */
    fun fetchIntxAccountValue(portfolioUuid: String): CoinbaseIntxAccountValue? =
        parseIntxAccountValue(fetchIntxPortfolioRaw(portfolioUuid))

    /**
     * Split out so the parsing can be tested against a real response body.
     *
     * The venue wraps money in an object — `"total_balance":{"value":"396.10","currency":"USDC"}` —
     * not as a bare number. Reading it as a scalar returns nothing, which is how the first deployment
     * of this logged "account value unavailable" on every cycle. Both shapes are handled because a
     * silent null here means the equity series simply never starts.
     */
    internal fun parseIntxAccountValue(body: String): CoinbaseIntxAccountValue? {
        val node = objectMapper.readTree(body)
        val balance = node.monetary("total_balance") ?: return null
        return CoinbaseIntxAccountValue(
            totalBalance = balance,
            unrealizedPnl = node.monetary("unrealized_pnl") ?: 0.0,
        )
    }

    /** Reads `{"value":"1.23"}` or a bare `1.23`, wherever the field appears in the document. */
    private fun JsonNode.monetary(field: String): Double? {
        val found = findValue(field) ?: return null
        return if (found.isObject) {
            found["value"]?.asString()?.toDoubleOrNull()
        } else {
            found.asString()?.toDoubleOrNull()
        }
    }

    /** Counts open positions, so a snapshot records whether it was taken flat. */
    fun fetchIntxOpenPositionCount(portfolioUuid: String): Int =
        Regex("\"symbol\"\\s*:\\s*\"").findAll(fetchIntxPositionsRaw(portfolioUuid)).count()

    fun fetchIntxPositionsRaw(portfolioUuid: String): String = get("${CoinbaseApi.INTX_POSITIONS_PATH}/$portfolioUuid")

    /**
     * Every order the venue recorded for a product since [startTime].
     *
     * The venue's own account of what happened, needed when our records disagree with it. The
     * flat-close backfill writes a synthetic exit row whenever it finds a position gone, so a local
     * row is not evidence that a fill occurred — only this is.
     */
    fun fetchHistoricalOrdersRaw(
        productId: String,
        startTime: Instant,
    ): String = fetchHistoricalOrderPage(productId, startTime, cursor = null)

    /** Account-specific historical notes omitted from the public source. */
    fun fetchAllHistoricalOrdersRaw(
        productId: String,
        startTime: Instant,
    ): List<String> {
        val pages = mutableListOf<String>()
        var cursor: String? = null
        do {
            val body = fetchHistoricalOrderPage(productId, startTime, cursor)
            pages += body
            val parsed = objectMapper.readTree(body)
            cursor = parsed["cursor"]?.takeIf { !it.isNull }?.asString()?.takeIf { it.isNotBlank() }
            val hasNext = parsed["has_next"]?.takeIf { !it.isNull }?.asBoolean() ?: false
        } while (hasNext && cursor != null && pages.size < MAX_HISTORICAL_ORDER_PAGES)
        return pages
    }

    private fun fetchHistoricalOrderPage(
        productId: String,
        startTime: Instant,
        cursor: String?,
    ): String =
        get(
            "${CoinbaseApi.HISTORICAL_ORDERS_BATCH_PATH}?product_id=$productId" +
                "&start_date=${startTime.truncatedTo(ChronoUnit.SECONDS)}&limit=$HISTORICAL_ORDER_LIMIT" +
                (cursor?.let { "&cursor=$it" } ?: ""),
        )

    fun fetchIntxBalancesRaw(portfolioUuid: String): String = get("${CoinbaseApi.INTX_BALANCES_PATH}/$portfolioUuid")

    /**
     * Every portfolio this key can see, with its type.
     *
     * A transfer needs a source and target UUID, and the types say which is which. Unlike the INTX
     * endpoints this one survives the 2026-09-09 derivatives migration — see [CoinbaseApi.PORTFOLIOS_PATH].
     */
    fun fetchPortfoliosRaw(): String = get(CoinbaseApi.PORTFOLIOS_PATH)

    fun fetchCandles(
        productId: String,
        granularity: String = DEFAULT_CANDLE_GRANULARITY,
        limit: Int = DEFAULT_CANDLE_LIMIT,
    ): List<Candle> {
        require(limit in MIN_CANDLE_LIMIT..MAX_CANDLE_LIMIT) {
            "Coinbase candle limit must be between $MIN_CANDLE_LIMIT and $MAX_CANDLE_LIMIT."
        }
        val secondsPerCandle = granularitySeconds(granularity)
        val end = Instant.now().epochSecond
        val start = end - (secondsPerCandle * limit)
        return fetchCandlesPage(
            productId = productId,
            granularity = granularity,
            startEpochSeconds = start,
            endEpochSeconds = end,
            secondsPerCandle = secondsPerCandle,
        )
    }

    fun fetchCandlesBetween(
        productId: String,
        granularity: String = DEFAULT_CANDLE_GRANULARITY,
        startTime: Instant,
        endTime: Instant,
        pageLimit: Int = MAX_CANDLE_LIMIT,
    ): List<Candle> {
        require(pageLimit in MIN_CANDLE_LIMIT..MAX_CANDLE_LIMIT) {
            "Coinbase candle page limit must be between $MIN_CANDLE_LIMIT and $MAX_CANDLE_LIMIT."
        }
        require(!endTime.isBefore(startTime)) {
            "Candle endTime must not be before startTime."
        }

        val secondsPerCandle = granularitySeconds(granularity)
        val endEpochSeconds = endTime.epochSecond
        val pageSpanSeconds = secondsPerCandle * pageLimit
        val candles = mutableListOf<Candle>()
        var pageStartEpochSeconds = startTime.epochSecond

        while (pageStartEpochSeconds < endEpochSeconds) {
            val pageEndEpochSeconds = minOf(pageStartEpochSeconds + pageSpanSeconds, endEpochSeconds)
            candles +=
                fetchCandlesPage(
                    productId = productId,
                    granularity = granularity,
                    startEpochSeconds = pageStartEpochSeconds,
                    endEpochSeconds = pageEndEpochSeconds,
                    secondsPerCandle = secondsPerCandle,
                )
            pageStartEpochSeconds = pageEndEpochSeconds
        }

        return candles.distinctBy { it.openTime }.sortedBy { it.openTime }
    }

    private fun fetchCandlesPage(
        productId: String,
        granularity: String,
        startEpochSeconds: Long,
        endEpochSeconds: Long,
        secondsPerCandle: Long,
    ): List<Candle> {
        val path =
            "${CoinbaseApi.PUBLIC_MARKET_PRODUCTS_PATH}/$productId/candles" +
                "?start=${encode(startEpochSeconds.toString())}" +
                "&end=${encode(endEpochSeconds.toString())}" +
                "&granularity=${encode(granularity)}"

        val body = get(path)
        val node = objectMapper.readTree(body)
        val candles = node["candles"] ?: return emptyList()
        return candles.map { candleNode ->
            val startTimeSeconds = candleNode["start"]?.asLong() ?: EMPTY_START_TIME_SECONDS
            val openTimeMs = startTimeSeconds * MILLIS_PER_SECOND
            Candle(
                openTime = openTimeMs,
                open = candleNode["open"].asBigDecimalText(),
                high = candleNode["high"].asBigDecimalText(),
                low = candleNode["low"].asBigDecimalText(),
                close = candleNode["close"].asBigDecimalText(),
                volume = candleNode["volume"].asBigDecimalText(),
                closeTime = openTimeMs + (secondsPerCandle * MILLIS_PER_SECOND) - CLOSE_TIME_OFFSET_MILLIS,
            )
        }.sortedBy { it.openTime }
    }

    private fun get(path: String): String {
        val jwt = signer.buildRestJwt(method = "GET", host = host, path = canonicalJwtPath(path))
        val request =
            HttpRequest.newBuilder(URI("$baseUrl$path"))
                .header("Authorization", "Bearer $jwt")
                .header("Accept", "application/json")
                .GET()
                .build()
        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in HTTP_OK_MIN..HTTP_OK_MAX) {
            error("Coinbase GET $path failed with status ${response.statusCode()}: ${response.body()}")
        }
        return response.body()
    }

    private fun granularitySeconds(granularity: String): Long =
        when (granularity) {
            "ONE_MINUTE" -> ONE_MINUTE_SECONDS
            "FIVE_MINUTE" -> FIVE_MINUTE_SECONDS
            "FIFTEEN_MINUTE" -> FIFTEEN_MINUTE_SECONDS
            "THIRTY_MINUTE" -> THIRTY_MINUTE_SECONDS
            "ONE_HOUR" -> ONE_HOUR_SECONDS
            "TWO_HOUR" -> TWO_HOUR_SECONDS
            "SIX_HOUR" -> SIX_HOUR_SECONDS
            "ONE_DAY" -> ONE_DAY_SECONDS
            else -> error("Unsupported Coinbase granularity: $granularity")
        }

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

    private fun JsonNode?.asBigDecimalText(): BigDecimal {
        val text = this?.asString().orEmpty()
        if (text.isEmpty()) return BigDecimal.ZERO
        return BigDecimal(text)
    }

    private fun String.toFundingRatePercentPerHour(productId: String): Double =
        fundingRateFractionToPercentPerHour()
            ?: error("Invalid futures funding_rate '$this' for productId=$productId")

    private fun canonicalJwtPath(path: String): String = path.substringBefore('?')
}
