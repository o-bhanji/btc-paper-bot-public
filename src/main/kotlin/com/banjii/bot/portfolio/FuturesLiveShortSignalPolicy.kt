package com.banjii.bot.portfolio

object FuturesLiveShortSignalPolicy {
    fun shouldShort(
        latestPrice: Double,
        sma20: Double,
        prevPrice: Double,
        prev2Price: Double,
    ): Boolean {
        val belowSma = latestPrice < sma20 * 0.99
        val persistentWeakness = latestPrice < prevPrice && prevPrice < prev2Price
        return belowSma && persistentWeakness
    }
}
