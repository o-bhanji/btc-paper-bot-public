package com.banjii.bot.market

import com.banjii.bot.model.Candle

interface SignalCandleProvider {
    fun fetchCandles(
        symbol: String,
        interval: String,
        limit: Int,
    ): List<Candle>
}
