package com.banjii.bot

import com.banjii.bot.carry.config.CarryCredentials
import com.banjii.bot.exchange.coinbase.CoinbaseJwtSigner
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * Asks the Deribit-powered gateway whether this account is enabled on it yet.
 *
 * Coinbase moves derivatives to `https://drb.coinbase.com/api/v2` on 2026-09-09. The gateway answers
 * public methods today, so the one thing documentation cannot settle — whether **this** account's CDP
 * key is accepted — is measurable rather than something to wait for.
 *
 * When it authenticates, `private/get_account_summary` reports the margin model, and that decides
 * whether a coin can still margin its own short — the question the carry strategy now hangs on.
 *
 * **Read-only.** It authenticates and reads. It places no orders and moves nothing.
 *
 * ## What 13004 does and does not tell you (2026-09-05)
 *
 * `13004 invalid_credentials` is returned for the literal string `not-a-jwt` as readily as for a
 * correctly signed CDP JWT, so it carries no information about whether the account is provisioned.
 * `-32602 Invalid params` comes back for an empty token or an unknown `grant_type`, which shows the
 * endpoint checks the request shape first and only then the credential. The documented request body
 * — `grant_type: coinbase_cdp` with a signed CDP JWT, POSTed to `/api/v2/public/auth` — is exactly
 * what this file sends, so a rejection is either a JWT claim this gateway wants differently or an
 * account that is not enabled, and nothing here can separate the two. That is a support question.
 *
 * ## What has already been ruled out (2026-08-16) — do not repeat it
 *
 * Every response was `13004 invalid_credentials`, across: three keys in two CDP organisations,
 * including one created that day in the CDP Portal scoped to the Perpetuals portfolio; `iss` of
 * `coinbase-cloud` and `cdp`; `aud` absent and `["cdp_service"]`; nonce as epoch seconds and as
 * sixteen hex characters; `sub`/`kid` as the full key name and as the bare key ID; seven credential
 * field names; three parameter sets; three request paths; and five `uri` claims — `POST host/path`,
 * `public/auth`, `/api/v2/public/auth`, `POST public/auth`, and omitted entirely.
 *
 * **The control:** that same Portal key authenticates against `api.coinbase.com` and reads the
 * perpetuals portfolio. A malformed token would fail on both hosts; this one fails on exactly one.
 *
 * **The routing is provably right.** `/api/v2` returns 404, `/api/v2/` returns
 * `11050 "method in request body does not match URL path"`, and the documented path clears both checks
 * before failing on the credential.
 *
 * Corroborating: `public/get_instruments` returns the same 22 perpetuals as `www.deribit.com`, so the
 * host still serves Deribit's pre-migration book and Coinbase's own instruments have not arrived.
 *
 * Usage: ./gradlew runResearchDeribitAuthProbe
 */
fun main() {
    val credentials = CarryCredentials.fromEnvironment()
    val http = HttpClient.newHttpClient()
    val mapper = jacksonObjectMapper()

    println("=== DERIBIT GATEWAY AUTH PROBE ===")
    println("  $GATEWAY$AUTH_PATH — read-only, places no orders")
    println()

    listOf(
        "perpetuals" to (credentials.perpetualsApiKey to credentials.perpetualsApiSecret),
        "primary" to (credentials.primaryApiKey to credentials.primaryApiSecret),
    ).forEach { (label, key) ->
        val (apiKey, secret) = key
        val signer = CoinbaseJwtSigner(apiKey = apiKey, rawSecret = secret)
        val body =
            mapper.writeValueAsString(
                mapOf(
                    "jsonrpc" to "2.0",
                    "id" to 1,
                    "method" to "public/auth",
                    "params" to
                        mapOf(
                            "grant_type" to GRANT_TYPE,
                            "token" to signer.buildRestJwt("POST", HOST, AUTH_PATH),
                        ),
                ),
            )
        println("  %-12s -> %s".format(label, post(http, "$GATEWAY$AUTH_PATH", body).take(RESPONSE_WIDTH)))
    }

    println()
    println("  13004 invalid_credentials — the token was REJECTED, and nothing more. Verified 2026-09-05:")
    println("    the string \"not-a-jwt\" returns the same 13004, so this cannot tell a malformed JWT")
    println("    from a valid one on an unprovisioned account. Do not read provisioning state from it.")
    println("  an access_token — enabled. Read private/get_account_summary for the margin model, then")
    println("    re-run the collateral test in plans/funding-carry-automation-v1.md.")
}

private fun post(
    http: HttpClient,
    url: String,
    body: String,
): String =
    runCatching {
        val request =
            HttpRequest.newBuilder(URI(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build()
        http.send(request, HttpResponse.BodyHandlers.ofString()).body()
    }.getOrElse { "request failed: ${it.message}" }

private const val HOST = "drb.coinbase.com"
private const val GATEWAY = "https://$HOST"
private const val AUTH_PATH = "/api/v2/public/auth"
private const val GRANT_TYPE = "coinbase_cdp"
private const val RESPONSE_WIDTH = 160
