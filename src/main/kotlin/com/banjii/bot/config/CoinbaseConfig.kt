package com.banjii.bot.config

import com.banjii.bot.exchange.coinbase.CoinbaseApi

data class CoinbaseConfig(
    val apiKey: String = "",
    val apiSecret: String = "",
    val baseUrl: String = CoinbaseApi.BASE_URL,
) {
    fun hasCredentials(): Boolean = apiKey.isNotBlank() && apiSecret.isNotBlank()
}
