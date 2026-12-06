package com.banjii.bot.indicators

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators

class IndicatorCalculator {
    fun calculateIndicators(candles: List<Candle>): MarketIndicators {
        require(candles.size >= PERIOD) { "At least $PERIOD candles are required to calculate indicators." }

        val recentCandles = candles.takeLast(PERIOD)
        val latestClose = recentCandles.last().close.toDouble()
        val recentHigh = recentCandles.maxOf { it.high }.toDouble()
        val recentLow = recentCandles.minOf { it.low }.toDouble()
        val sma20 =
            recentCandles
                .map { it.close.toDouble() }
                .average()
        val volatilityPercent = ((recentHigh - recentLow) / latestClose) * 100

        return MarketIndicators(
            sma20 = sma20,
            volatilityPercent = volatilityPercent,
            recentHigh = recentHigh,
            recentLow = recentLow,
        )
    }

    private companion object {
        const val PERIOD = 20
    }
}
