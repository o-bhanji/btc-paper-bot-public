package com.banjii.bot.exchange.coinbase

import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant

/**
 * Public, unauthenticated reads from the Coinbase International Exchange REST API.
 *
 * Separate from [CoinbaseReadOnlyClient] because it is a different host with a different contract:
 * `api.international.coinbase.com` needs no JWT, no signing and no key at all. Folding it into the
 * signed client would imply a credential requirement that does not exist.
 *
 * **Why this matters.** The historical funding endpoint publishes hourly funding *and* mark price
 * back to 2023-10-08 for BTC — roughly 25,000 observations. The project spent a session concluding
 * that funding history did not exist anywhere reachable and building an hourly collector on that
 * premise; the conclusion came from checking what our client could reach rather than what the venue
 * publishes. The data was public the whole time.
 *
 * Instrument names here drop the suffix used by the Advanced Trade API: `BTC-PERP`, not
 * `BTC-PERP-INTX`, which returns 400.
 */
class CoinbaseInternationalPublicClient(
    private val baseUrl: String = INTERNATIONAL_BASE_URL,
    private val httpClient: HttpClient =
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS)).build(),
) {
    data class FundingPoint(
        val instrument: String,
        val eventTime: Instant,
        val fundingRate: Double,
        val markPrice: Double?,
    )

    data class Instrument(
        val symbol: String,
        val tradingState: String,
        /** Rolling 30-day traded notional as the venue reports it today. */
        val avgThirtyDayNotional: Double?,
    ) {
        val isDelisted: Boolean get() = tradingState == DELISTED_STATE
    }

    /** One instrument's traded notional on one day, in quote currency. */
    data class DailyVolume(
        val instrument: String,
        val day: Instant,
        val notional: Double,
    )

    private val objectMapper = jacksonObjectMapper()

    /**
     * Every perpetual the venue knows about, **including delisted ones**.
     *
     * This is why the list does not come from the signed Advanced Trade client: that one returns only
     * what is tradeable today, which is 151 of the 264 perps that existed over the past year. Building
     * a study universe from it silently drops every contract that died — the 113 delisted perps have
     * funding history running out at scattered dates across the study window, and a carry study that
     * cannot see them cannot see what happens to extreme funders that do not survive.
     */
    fun perpetualInstruments(): List<Instrument> {
        val body = runCatching { get("/api/v1/instruments") }.getOrNull() ?: return emptyList()
        val root = objectMapper.readTree(body)
        val rows = if (root.isArray) root else root["results"] ?: return emptyList()
        return rows.mapNotNull { node ->
            val symbol = node["symbol"]?.asString() ?: return@mapNotNull null
            if (!symbol.endsWith(PERP_SUFFIX)) return@mapNotNull null
            Instrument(
                symbol = symbol,
                tradingState = node["trading_state"]?.asString().orEmpty(),
                avgThirtyDayNotional = node["avg_30day_notional"]?.asString()?.toDoubleOrNull(),
            )
        }
    }

    /**
     * Assets accepted as perp collateral, mapped to their collateral weight.
     *
     * Weight is the haircut: at 0.85, €100 of the asset counts as €85 of collateral. This is what
     * makes a spot-hedged position self-collateralising — hold the coin, short its own perp, and the
     * collateral moves with the hedge instead of sitting idle in USDC.
     */
    fun collateralWeights(): Map<String, Double> {
        val body = runCatching { get("/api/v1/assets") }.getOrNull() ?: return emptyMap()
        val root = objectMapper.readTree(body)
        val rows = if (root.isArray) root else root["results"] ?: return emptyMap()
        return rows.mapNotNull { node ->
            val name = node["asset_name"]?.asString() ?: return@mapNotNull null
            val weight = node["collateral_weight"]?.asDouble()?.takeIf { it > 0.0 } ?: return@mapNotNull null
            name to weight
        }.toMap()
    }

    /**
     * Daily traded notional per instrument, newest first.
     *
     * The venue retains only about 91 days regardless of `time_from` or paging offset, so this cannot
     * screen a full year — it is a point-in-time liquidity measure for the recent window only.
     * Instruments are requested in batches because the whole universe in one query is a large URL.
     */
    fun dailyVolumes(
        instruments: List<String>,
        pageLimit: Int = MAX_VOLUME_PAGE,
    ): List<DailyVolume> = instruments.chunked(VOLUME_BATCH_SIZE).flatMap { batch -> dailyVolumeBatch(batch, pageLimit) }

    private fun dailyVolumeBatch(
        batch: List<String>,
        pageLimit: Int,
    ): List<DailyVolume> {
        val query = "instruments=${batch.joinToString(",")}&result_limit=$pageLimit"
        val body = runCatching { get("/api/v1/instruments/volumes/daily?$query") }.getOrNull() ?: return emptyList()
        val results = objectMapper.readTree(body)["results"]?.takeIf { !it.isNull } ?: return emptyList()
        return results.flatMap { dayNode ->
            val day = dayNode["timestamp"]?.asString()?.let(Instant::parse)
            val rows = dayNode["instruments"]
            if (day == null || rows == null) {
                emptyList()
            } else {
                rows.mapNotNull { row ->
                    val symbol = row["symbol"]?.asString() ?: return@mapNotNull null
                    val notional = row["notional"]?.asString()?.toDoubleOrNull() ?: return@mapNotNull null
                    DailyVolume(instrument = symbol, day = day, notional = notional)
                }
            }
        }
    }

    /**
     * Hourly funding history for [instrument], newest first, walking back until [notBefore] or until
     * the venue runs out.
     *
     * Paging is offset-based, so a new hourly point arriving mid-walk shifts every subsequent offset
     * by one and would duplicate a row. Points are therefore de-duplicated on event time rather than
     * trusted to be distinct.
     */
    fun fundingHistory(
        instrument: String,
        notBefore: Instant,
        pageLimit: Int = MAX_PAGE_LIMIT,
    ): List<FundingPoint> {
        val collected = LinkedHashMap<Instant, FundingPoint>()
        var offset = 0
        while (offset < MAX_OFFSET) {
            val body =
                runCatching { get("/api/v1/instruments/$instrument/funding?result_limit=$pageLimit&result_offset=$offset") }
                    .getOrNull() ?: break
            val results = objectMapper.readTree(body)["results"]?.takeIf { !it.isNull } ?: break
            val page =
                results.mapNotNull { node ->
                    val eventTime = node["event_time"]?.asString()?.let(Instant::parse) ?: return@mapNotNull null
                    val rate = node["funding_rate"]?.asString()?.toDoubleOrNull() ?: return@mapNotNull null
                    FundingPoint(
                        instrument = instrument,
                        eventTime = eventTime,
                        fundingRate = rate,
                        markPrice = node["mark_price"]?.asString()?.toDoubleOrNull(),
                    )
                }
            if (page.isEmpty()) break
            page.forEach { collected.putIfAbsent(it.eventTime, it) }
            if (page.minOf { it.eventTime } <= notBefore) break
            offset += pageLimit
        }
        return collected.values.filter { it.eventTime >= notBefore }.sortedBy { it.eventTime }
    }

    private fun get(path: String): String {
        val request =
            HttpRequest.newBuilder()
                .uri(URI.create("$baseUrl$path"))
                .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
                .GET()
                .build()
        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() in SUCCESS_RANGE) {
            "Coinbase International GET $path failed: ${response.statusCode()}"
        }
        return response.body()
    }

    private companion object {
        const val INTERNATIONAL_BASE_URL = "https://api.international.coinbase.com"
        const val MAX_PAGE_LIMIT = 100
        const val MAX_OFFSET = 30_000
        const val MAX_VOLUME_PAGE = 100
        const val VOLUME_BATCH_SIZE = 60
        const val PERP_SUFFIX = "-PERP"
        const val DELISTED_STATE = "DELISTED"
        const val CONNECT_TIMEOUT_SECONDS = 10L
        const val REQUEST_TIMEOUT_SECONDS = 30L
        val SUCCESS_RANGE = 200..299
    }
}
