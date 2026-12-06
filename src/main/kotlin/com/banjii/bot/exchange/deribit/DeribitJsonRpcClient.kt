package com.banjii.bot.exchange.deribit

import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/** A JSON-RPC error carrying the venue's own code, because only Coinbase knows what 13009 means. */
class DeribitRpcException(
    val code: Int,
    val rpcMessage: String,
    val data: String?,
) : RuntimeException("Deribit RPC $code: $rpcMessage${data?.let { " ($it)" } ?: ""}")

/**
 * Sends JSON-RPC calls to the Deribit-powered gateway, authenticating each private one.
 *
 * **Numbers arrive as numbers, not decimal strings.** This is the difference most likely to break
 * quietly: every Coinbase adapter in this repo reads values with `asString()?.toDoubleOrNull()`, and
 * against a JSON number that yields **null** — which the carry state machine reads as "no position",
 * the direction that looks like safety while being wrong. [number] and [decimal] accept both encodings
 * so a schema that changes under us cannot silently zero a holding.
 *
 * **The path carries the method.** Verified against the closed gateway: `/api/v2` returns 404, and
 * `/api/v2/` returns `11050 "method in request body does not match URL path"`, so the two must agree.
 *
 * Unverified against a live venue — see [DeribitAuthenticator]. The envelope handling is built from the
 * migration guide, which is explicit that responses carry "a top-level result or error object plus the
 * request ID, not a bare REST body".
 */
class DeribitJsonRpcClient(
    private val authenticator: DeribitAuthenticator,
    private val baseUrl: String = DeribitAuthenticator.DERIBIT_GATEWAY_URL,
    private val httpClient: HttpClient = HttpClient.newHttpClient(),
) {
    private val objectMapper = jacksonObjectMapper()
    private var requestId = 0

    /** A method needing no identity. Instruments, order book, ticker. */
    fun public(
        method: String,
        params: Map<String, Any> = emptyMap(),
    ): JsonNode = call(method, params, bearer = null)

    /**
     * A method needing identity, with one retry on an expired token.
     *
     * The retry exists because a token can lapse between the cache check and the call it authorises,
     * and re-minting is cheap next to failing an invocation that may be mid-unwind.
     */
    fun private(
        method: String,
        params: Map<String, Any> = emptyMap(),
    ): JsonNode =
        try {
            call(method, params, bearer = authenticator.accessToken())
        } catch (expired: DeribitRpcException) {
            if (expired.code !in RETRYABLE_AUTH_CODES) throw expired
            authenticator.invalidate()
            call(method, params, bearer = authenticator.accessToken())
        }

    private fun call(
        method: String,
        params: Map<String, Any>,
        bearer: String?,
    ): JsonNode {
        requestId += 1
        val body =
            objectMapper.writeValueAsString(
                mapOf(
                    "jsonrpc" to DeribitAuthenticator.JSON_RPC_VERSION,
                    "id" to requestId,
                    "method" to method,
                    "params" to params,
                ),
            )
        // The method sits on the path as well as in the body; the gateway rejects a mismatch.
        val builder =
            HttpRequest.newBuilder(URI("$baseUrl$API_ROOT/$method"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
        bearer?.let { builder.header("Authorization", "Bearer $it") }

        val response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        val node =
            runCatching { objectMapper.readTree(response.body()) }
                .getOrElse { error("Deribit $method returned unparseable body (HTTP ${response.statusCode()})") }

        node["error"]?.takeIf { !it.isNull }?.let { rpcError ->
            throw DeribitRpcException(
                code = rpcError["code"]?.asInt() ?: 0,
                rpcMessage = rpcError["message"]?.asString().orEmpty(),
                data = rpcError["data"]?.takeIf { !it.isNull }?.toString(),
            )
        }
        return node["result"] ?: error("Deribit $method returned neither result nor error")
    }

    companion object {
        private const val API_ROOT = "/api/v2"

        /** Token lapsed or rejected. Anything else is a real failure and must not be retried blindly. */
        private val RETRYABLE_AUTH_CODES = setOf(13009, 13004)
    }
}

/**
 * A numeric field, however the venue encodes it.
 *
 * The new gateway sends JSON numbers where the Coinbase spot API sends decimal strings, and this repo
 * is written entirely for the latter. Accepting both is what stops a schema change from reading as a
 * missing value — and a missing position reads as "nothing to unwind".
 */
fun JsonNode?.decimal(field: String): Double? {
    val node = this?.get(field) ?: return null
    if (node.isNull || node.isMissingNode) return null
    return if (node.isNumber) node.asDouble() else node.asString().toDoubleOrNull()
}

/** As [decimal], for whole numbers. */
fun JsonNode?.number(field: String): Long? {
    val node = this?.get(field) ?: return null
    if (node.isNull || node.isMissingNode) return null
    return if (node.isNumber) node.asLong() else node.asString().toLongOrNull()
}

/** A string field, tolerating a venue that sends it as a number. */
fun JsonNode?.text(field: String): String? {
    val node = this?.get(field) ?: return null
    if (node.isNull || node.isMissingNode) return null
    return if (node.isNumber) node.asString() else node.asString().takeIf { it.isNotBlank() }
}
