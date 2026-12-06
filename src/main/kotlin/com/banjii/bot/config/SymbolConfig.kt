package com.banjii.bot.config

import com.banjii.bot.model.TradingPair

data class SymbolConfig(
    val tradingPair: TradingPair,
    val venueProductId: String? = null,
    val minNotional: Double = 10.0,
    val stepSize: Double = 0.00001,
    val quotePrecision: Int = 2,
    val allocationLimitPercent: Double = 100.0,
) {
    val symbol: String = tradingPair.symbol
    val baseAsset: String = tradingPair.baseAsset
    val quoteAsset: String = tradingPair.quoteAsset
}
