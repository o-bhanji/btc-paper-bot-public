package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseApi
import com.banjii.bot.exchange.coinbase.CoinbaseJwtSigner
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Step 1 of `plans/passive-entry-execution-v1.md`: does Coinbase accept an attached protective
 * bracket on a **good-till-date, post-only limit** order for an INTX perp?
 *
 * This is the plan's hard gate. Today every entry is `market_market_ioc` with the stop attached, so
 * the position and its protection appear together and there is never an unprotected moment. Passive
 * entry is only worth building if that property survives. The documentation shows an attached bracket
 * paired with `limit_limit_gtc` and states the field is top-level, but never demonstrates it with
 * `limit_limit_gtd` — unverified rather than unsupported, which is not good enough for the mechanism
 * standing between a live position and an unbounded loss.
 *
 * Deliberately standalone. It does not touch `CoinbaseOrderExecutionClient`, because production code
 * should not ship before the gate it depends on has passed.
 *
 * **Why this order cannot hurt anyone.** It rests 10% away from the market, so it cannot fill. It is
 * minimum size, so even an impossible fill is a few euros. `end_time` is two minutes, so Coinbase
 * kills it even if the cancel fails. `post_only` means it cannot cross by construction. And it
 * carries the bracket, so even the absurd case has a stop.
 *
 * Usage: CONFIRM_LIVE_TEST_ORDER=yes ./gradlew runCoinbaseAttachedBracketProbe
 */
object CoinbaseAttachedBracketProbeMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val dryRun = System.getenv("PROBE_DRY_RUN") == "yes"
        require(dryRun || System.getenv("CONFIRM_LIVE_TEST_ORDER") == "yes") {
            "This submits a REAL order. Use PROBE_DRY_RUN=yes to see the exact payload first, or " +
                "CONFIRM_LIVE_TEST_ORDER=yes to submit it."
        }
        val apiKey = requireEnv("COINBASE_API_KEY")
        val secret = requireEnv("COINBASE_API_SECRET")
        val productId = System.getenv("PROBE_PRODUCT_ID")?.ifBlank { null } ?: DEFAULT_PRODUCT

        val readOnly = CoinbaseReadOnlyClient(apiKey = apiKey, rawSecret = secret, baseUrl = BASE_URL)
        val rules = readOnly.fetchProductRules(productId)
        val price = readOnly.fetchCurrentPrice(productId)

        println("  product rules: baseMinSize=${rules.baseMinSize} baseIncrement=${rules.baseIncrement}")
        println("                 quoteMinSize=${rules.quoteMinSize} quoteIncrement=${rules.quoteIncrement}")
        // Coinbase rejected the advertised baseMinSize as too small, so allow an explicit override.
        val requestedSize = System.getenv("PROBE_BASE_SIZE")?.ifBlank { null } ?: rules.baseMinSize
        val plan = buildPlan(requestedSize, rules.baseIncrement, rules.quoteIncrement, price)
        printPlan(productId, price, plan)

        val probe = Probe(apiKey, secret)
        if (dryRun) {
            println("DRY RUN — the exact payload that would be submitted:")
            println("  ${probe.payloadJson(productId, plan)}")
            println()
            println("Nothing was sent. Re-run with CONFIRM_LIVE_TEST_ORDER=yes to submit it.")
            return
        }
        val orderId = probe.submit(productId, plan)
        if (orderId != null) {
            probe.readBack(orderId)
            probe.cancel(orderId)
        }
        println()
        println("Done. Any order that survived is post-only, 10% away, and expires by itself.")
    }

    data class Plan(
        val baseSize: String,
        val limitPrice: String,
        val takeProfitPrice: String,
        val stopTriggerPrice: String,
        val endTime: String,
    )

    /** Buy far below the market; take-profit above the entry, stop below it, both still far away. */
    private fun buildPlan(
        baseMinSize: String?,
        baseIncrement: String,
        quoteIncrement: String,
        price: Double,
    ): Plan {
        val market = BigDecimal.valueOf(price)
        val size = BigDecimal(baseMinSize?.takeIf { it.isNotBlank() } ?: baseIncrement)
        return Plan(
            baseSize = size.roundTo(BigDecimal(baseIncrement)).toPlainString(),
            limitPrice = market.multiply(ENTRY_FACTOR).roundTo(BigDecimal(quoteIncrement)).toPlainString(),
            takeProfitPrice = market.multiply(TAKE_PROFIT_FACTOR).roundTo(BigDecimal(quoteIncrement)).toPlainString(),
            stopTriggerPrice = market.multiply(STOP_FACTOR).roundTo(BigDecimal(quoteIncrement)).toPlainString(),
            endTime = Instant.now().plus(EXPIRY_MINUTES, ChronoUnit.MINUTES).toString(),
        )
    }

    private fun BigDecimal.roundTo(increment: BigDecimal): BigDecimal =
        if (increment.signum() <= 0) {
            this
        } else {
            divide(increment, 0, RoundingMode.DOWN).multiply(increment).stripTrailingZeros()
        }

    private fun printPlan(
        productId: String,
        price: Double,
        plan: Plan,
    ) {
        println("=== ATTACHED-BRACKET PROBE (submits ONE real order) ===")
        println("  product        $productId")
        println("  market price   %.2f".format(price))
        println("  resting buy    ${plan.limitPrice}   (10% below market — cannot fill)")
        println("  size           ${plan.baseSize}   (product minimum)")
        println("  take profit    ${plan.takeProfitPrice}")
        println("  stop trigger   ${plan.stopTriggerPrice}")
        println("  expires        ${plan.endTime}")
        println()
    }

    private class Probe(apiKey: String, secret: String) {
        private val signer = CoinbaseJwtSigner(apiKey = apiKey, rawSecret = secret, issuer = ISSUER)
        private val mapper = jacksonObjectMapper()
        private val http: HttpClient = HttpClient.newHttpClient()
        private val host = URI(BASE_URL).host

        fun payloadJson(
            productId: String,
            plan: Plan,
        ): String = mapper.writeValueAsString(payload(productId, plan))

        fun submit(
            productId: String,
            plan: Plan,
        ): String? {
            val body = payloadJson(productId, plan)
            println("REQUEST")
            println("  $body")
            println()

            val response = post(CoinbaseApi.ORDERS_PATH, body)
            println("RESPONSE  HTTP ${response.statusCode()}")
            println("  ${response.body()}")
            println()

            val node = runCatching { mapper.readTree(response.body()) }.getOrNull()
            val success = node?.get("success")?.asBoolean() ?: false
            val orderId = node?.get("success_response")?.get("order_id")?.asString()
            println(
                if (success && !orderId.isNullOrBlank()) {
                    "VERDICT: ACCEPTED — a GTD post-only limit order carries an attached bracket. Gate passes."
                } else {
                    "VERDICT: REJECTED — read the error above. If the bracket is the cause, the plan's " +
                        "design must change before any code is written."
                },
            )
            return orderId?.takeIf { success && it.isNotBlank() }
        }

        private fun payload(
            productId: String,
            plan: Plan,
        ): Map<String, Any> {
            val payload =
                mapOf(
                    "client_order_id" to "probe-${UUID.randomUUID()}",
                    "product_id" to productId,
                    "side" to "BUY",
                    "order_configuration" to
                        mapOf(
                            "limit_limit_gtd" to
                                mapOf(
                                    "base_size" to plan.baseSize,
                                    "limit_price" to plan.limitPrice,
                                    "end_time" to plan.endTime,
                                    "post_only" to true,
                                ),
                        ),
                    "attached_order_configuration" to
                        mapOf(
                            "trigger_bracket_gtc" to
                                mapOf(
                                    "limit_price" to plan.takeProfitPrice,
                                    "stop_trigger_price" to plan.stopTriggerPrice,
                                ),
                        ),
                    "leverage" to "1",
                    "margin_type" to "CROSS",
                )
            return payload
        }

        /** Confirms the venue really recorded the bracket rather than silently dropping it. */
        fun readBack(orderId: String) {
            val response = get("${CoinbaseApi.HISTORICAL_ORDERS_PATH}/$orderId")
            println()
            println("READ BACK  HTTP ${response.statusCode()}")
            println("  ${response.body()}")
        }

        fun cancel(orderId: String) {
            val response = post(CoinbaseApi.CANCEL_ORDERS_PATH, """{"order_ids":["$orderId"]}""")
            println()
            println("CANCEL  HTTP ${response.statusCode()}")
            println("  ${response.body()}")
        }

        private fun post(
            path: String,
            body: String,
        ): HttpResponse<String> {
            val jwt = signer.buildRestJwt(method = "POST", host = host, path = path)
            val request =
                HttpRequest.newBuilder(URI("$BASE_URL$path"))
                    .header("Authorization", "Bearer $jwt")
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build()
            return http.send(request, HttpResponse.BodyHandlers.ofString())
        }

        private fun get(path: String): HttpResponse<String> {
            val jwt = signer.buildRestJwt(method = "GET", host = host, path = path)
            val request =
                HttpRequest.newBuilder(URI("$BASE_URL$path"))
                    .header("Authorization", "Bearer $jwt")
                    .header("Accept", "application/json")
                    .GET()
                    .build()
            return http.send(request, HttpResponse.BodyHandlers.ofString())
        }
    }

    private fun requireEnv(name: String): String =
        System.getenv(name)?.takeIf { it.isNotBlank() }
            ?: error("Missing required environment variable: $name")

    private const val DEFAULT_PRODUCT = "BTC-PERP-INTX"
    private const val BASE_URL = CoinbaseApi.BASE_URL
    private const val ISSUER = "coinbase-cloud"
    private const val EXPIRY_MINUTES = 2L

    private val ENTRY_FACTOR = BigDecimal("0.90")
    private val TAKE_PROFIT_FACTOR = BigDecimal("0.95")
    private val STOP_FACTOR = BigDecimal("0.85")
}
