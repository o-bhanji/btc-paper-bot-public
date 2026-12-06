package com.banjii.bot

import com.banjii.bot.carry.config.CarryCredentials
import com.banjii.bot.exchange.coinbase.CoinbaseApi
import com.banjii.bot.exchange.coinbase.CoinbaseJwtSigner
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID

/**
 * Submits one perp order and prints **the venue's entire response**, which is the thing the production
 * path throws away.
 *
 * `CoinbaseOrderExecutionClient` reduces a rejection to `preview_failure_reason`; the raw response
 * can reveal venue precision errors that a simplified rejection message obscures.
 *
 * So this prints the raw body instead of interpreting it, and takes the payload apart via arguments so a
 * single variable can be changed per attempt.
 *
 * **This places real orders.** It is a probe, not a report. Nothing calls it; it exists to be run by hand.
 *
 * Usage:
 * ```
 * ./gradlew runResearchCarryPerpOrderProbe --args="AERO-PERP-INTX SELL 123.4 1 CROSS"
 * ./gradlew runResearchCarryPerpOrderProbe --args="AERO-PERP-INTX SELL 123.4 1 CROSS preview"
 * ```
 * Arguments: productId side baseSize leverage marginType [preview|live]
 */
@Suppress("SpreadOperator")
fun main(args: Array<String>) {
    val productId = args.getOrElse(0) { "AERO-PERP-INTX" }
    val side = args.getOrElse(1) { "SELL" }
    val baseSize = args.getOrElse(2) { error("baseSize argument is required") }
    val leverage = args.getOrElse(3) { "1" }
    val marginType = args.getOrElse(4) { "CROSS" }
    val mode = args.getOrElse(5) { "preview" }

    val credentials = CarryCredentials.fromEnvironment()
    val signer =
        CoinbaseJwtSigner(
            apiKey = credentials.perpetualsApiKey,
            rawSecret = credentials.perpetualsApiSecret,
        )

    // Built as a string rather than serialised from a model: the whole point is to vary the shape,
    // including sending fields the production model cannot express or omitting ones it always sends.
    val leverageField = if (leverage.isBlank() || leverage == "-") "" else """"leverage":"$leverage","""
    val marginField = if (marginType.isBlank() || marginType == "-") "" else """"margin_type":"$marginType","""
    val live = mode == "live"
    // The preview endpoint rejects `client_order_id` outright — it validates an order rather than
    // identifying one — so the field is only sent on the path that actually places something.
    val idField = if (live) """"client_order_id":"${UUID.randomUUID()}",""" else ""
    val body =
        """
        {$idField
         "product_id":"$productId",
         "side":"$side",
         $leverageField
         $marginField
         "order_configuration":{"market_market_ioc":{"base_size":"$baseSize"}}}
        """.trimIndent().replace("\n", "").replace(" ", "")

    val path = if (live) CoinbaseApi.ORDERS_PATH else PREVIEW_PATH
    println("=== CARRY PERP ORDER PROBE ===")
    println("  mode    $mode  (${if (live) "PLACES A REAL ORDER" else "preview only, nothing is placed"})")
    println("  path    $path")
    println("  body    $body")
    println()

    val host = URI(CoinbaseApi.BASE_URL).host
    val jwt = signer.buildRestJwt(method = "POST", host = host, path = path)
    val request =
        HttpRequest.newBuilder(URI("${CoinbaseApi.BASE_URL}$path"))
            .header("Authorization", "Bearer $jwt")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
    val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())

    println("  HTTP ${response.statusCode()}")
    println("  ${response.body()}")
}

/** Validates an order without placing it, and returns the reasons a create call only summarises. */
private const val PREVIEW_PATH = "/api/v3/brokerage/orders/preview"
