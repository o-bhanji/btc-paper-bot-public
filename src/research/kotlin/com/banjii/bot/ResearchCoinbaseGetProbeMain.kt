package com.banjii.bot

import com.banjii.bot.carry.config.CarryCredentials
import com.banjii.bot.exchange.coinbase.CoinbaseApi
import com.banjii.bot.exchange.coinbase.CoinbaseJwtSigner
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * Signs and sends a GET to any Coinbase path, and prints what comes back.
 *
 * Read-only, and deliberately unopinionated about the path: the INTX endpoints are deprecated and
 * therefore barely documented, so the only reliable way to learn whether one exists is to ask for it.
 * Built while looking for a funding-payment history, which the documentation mentions as an "hourly
 * aggregate in the transaction history view" without naming an endpoint.
 *
 * Keep it for the Deribit cutover, where the documented surface and the served surface are unlikely to
 * agree either.
 *
 * Usage:
 * ```
 * ./gradlew runResearchCoinbaseGetProbe --args="/api/v3/brokerage/intx/positions/<uuid>"
 * ./gradlew runResearchCoinbaseGetProbe --args="PORTFOLIO_UUID"   # substituted into the path
 * ```
 */
fun main(args: Array<String>) {
    val credentials = CarryCredentials.fromEnvironment()
    val signer =
        CoinbaseJwtSigner(
            apiKey = credentials.perpetualsApiKey,
            rawSecret = credentials.perpetualsApiSecret,
        )
    val client = HttpClient.newHttpClient()
    // Coinbase serves the same account across more than one host, and the documented surface for a
    // given path is not always the one that answers. `COINBASE_PROBE_BASE` points the probe at another
    // one — the JWT is scoped to the host it names, so this asks whether the credential is accepted
    // there at all, which is a different question from whether the path exists.
    val baseUrl = System.getenv(PROBE_BASE)?.ifBlank { null } ?: CoinbaseApi.BASE_URL
    val host = URI(baseUrl).host
    println("  base $baseUrl")

    args.forEach { path ->
        val jwt = signer.buildRestJwt(method = "GET", host = host, path = path.substringBefore('?'))
        val response =
            runCatching {
                client.send(
                    HttpRequest.newBuilder(URI("$baseUrl$path"))
                        .header("Authorization", "Bearer $jwt")
                        .header("Accept", "application/json")
                        .GET()
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            }.getOrNull()
        if (response == null) {
            println("  %-64s UNREACHABLE".format(path))
            return@forEach
        }
        println("  %-64s HTTP %d".format(path, response.statusCode()))
        // Truncated only when scanning several paths at once, where the question is which of them exist.
        // A single path is being read, not surveyed, so it prints whole.
        val body = response.body()
        println("      ${if (args.size == 1) body else body.take(BODY_LIMIT)}")
        println()
    }
}

private const val BODY_LIMIT = 700

/** Overrides the host, e.g. `https://api.international.coinbase.com` for the institutional surface. */
private const val PROBE_BASE = "COINBASE_PROBE_BASE"
