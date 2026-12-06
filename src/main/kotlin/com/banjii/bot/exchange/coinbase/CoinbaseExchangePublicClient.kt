package com.banjii.bot.exchange.coinbase

import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant

/**
 * Public, unauthenticated reads from the Coinbase Exchange spot API.
 *
 * A third host with a third contract, so a third client: `api.exchange.coinbase.com` is where the
 * **spot** product list lives, while perps and their funding come from
 * `api.international.coinbase.com` ([CoinbaseInternationalPublicClient]) and the signed trading path
 * from `api.coinbase.com` ([CoinbaseReadOnlyClient]). Merging them would imply the wrong credentials
 * and the wrong base URL for two of the three.
 *
 * It exists for one question: which coins can actually be bought spot, since a hedged position needs
 * a spot leg and only 99 of the 151 traded perps have one.
 */
class CoinbaseExchangePublicClient(
    private val baseUrl: String = EXCHANGE_BASE_URL,
    private val httpClient: HttpClient =
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS)).build(),
) {
    private val objectMapper = jacksonObjectMapper()

    /** Base currencies with at least one online, non-disabled quote market. */
    fun spotBaseCurrencies(): Set<String> {
        val body = runCatching { get("/products") }.getOrNull() ?: return emptySet()
        val root = objectMapper.readTree(body)
        val rows = if (root.isArray) root else root["products"] ?: return emptySet()
        return rows.mapNotNull { node ->
            val quote = node["quote_currency"]?.asString()
            if (quote !in SUPPORTED_QUOTES) return@mapNotNull null
            if (node["status"]?.asString() != ONLINE_STATUS) return@mapNotNull null
            if (node["trading_disabled"]?.asBoolean() == true) return@mapNotNull null
            node["base_currency"]?.asString()
        }.toSet()
    }

    /**
     * Daily closes for a coin's spot market between [from] and [to], keyed by candle start.
     *
     * `USD` first, then `USDC`, because the carry products are USD-quoted and `{BASE}-USDC` frequently
     * does not exist. Throws when neither market is listed — a 404 here means the spot market is gone,
     * which is a finding rather than an error to swallow, and the caller decides what it means.
     */
    fun dailyCloses(
        base: String,
        from: Instant,
        to: Instant,
    ): Map<Instant, Double> {
        val query = "granularity=$DAILY_GRANULARITY&start=$from&end=$to"
        val body =
            SUPPORTED_QUOTES.firstNotNullOfOrNull { quote ->
                runCatching { get("/products/$base-$quote/candles?$query") }.getOrNull()
            } ?: error("no spot candles for $base — every quote market 404s")
        val closes = mutableMapOf<Instant, Double>()
        objectMapper.readTree(body).forEach { row ->
            val start = row[CANDLE_TIME]?.asLong()
            val close = row[CANDLE_CLOSE]?.asDouble()
            if (start != null && close != null) closes[Instant.ofEpochSecond(start)] = close
        }
        return closes
    }

    private fun get(path: String): String {
        val request =
            HttpRequest.newBuilder()
                .uri(URI.create("$baseUrl$path"))
                .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
                .header("User-Agent", USER_AGENT)
                .GET()
                .build()
        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() in SUCCESS_RANGE) {
            "Coinbase Exchange GET $path failed: ${response.statusCode()}"
        }
        return response.body()
    }

    private companion object {
        const val EXCHANGE_BASE_URL = "https://api.exchange.coinbase.com"
        const val ONLINE_STATUS = "online"
        const val DAILY_GRANULARITY = 86_400

        /** Candles arrive as bare arrays: `[ time, low, high, open, close, volume ]`. */
        const val CANDLE_TIME = 0
        const val CANDLE_CLOSE = 4
        const val CONNECT_TIMEOUT_SECONDS = 10L
        const val REQUEST_TIMEOUT_SECONDS = 30L

        /** The host rejects requests without one. */
        const val USER_AGENT = "btc-paper-bot-research"
        val SUPPORTED_QUOTES = setOf("USD", "USDC", "EUR")
        val SUCCESS_RANGE = 200..299
    }
}
