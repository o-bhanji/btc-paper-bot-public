package com.banjii.bot.exchange.coinbase

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant

class CoinbaseCdeReadOnlyClient(
    private val apiKey: String,
    private val apiSecret: String,
    private val passphrase: String,
    private val baseUrl: String = "https://api.exchange.fairx.net",
    private val httpClient: HttpClient = HttpClient.newHttpClient(),
) {
    private val signer = CoinbaseCdeSigner(apiSecret = apiSecret)

    fun getBlockTradesRaw(): String = signedGet("/rest/block-trade")

    private fun signedGet(path: String): String {
        val timestamp = Instant.now().epochSecond.toString()
        val signature =
            signer.sign(
                timestampSeconds = timestamp,
                method = "GET",
                requestPath = path,
                body = "",
            )
        val request =
            HttpRequest.newBuilder(URI("$baseUrl$path"))
                .header("CB-ACCESS-KEY", apiKey)
                .header("CB-ACCESS-TIMESTAMP", timestamp)
                .header("CB-ACCESS-PASSPHRASE", passphrase)
                .header("CB-ACCESS-SIGN", signature)
                .header("Accept", "application/json")
                .GET()
                .build()
        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            error("Coinbase CDE GET $path failed with status ${response.statusCode()}: ${response.body()}")
        }
        return response.body()
    }
}
