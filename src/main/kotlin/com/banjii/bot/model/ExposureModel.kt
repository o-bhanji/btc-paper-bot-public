package com.banjii.bot.model

object ExposureModel {
    private const val PERCENT_SCALE = 100

    fun baseAssetExposurePercent(
        baseAssetBalance: Double,
        baseAssetPriceInQuote: Double,
        totalPortfolioValueInQuote: Double,
    ): Double {
        if (totalPortfolioValueInQuote <= 0.0) {
            return 0.0
        }

        return ((baseAssetBalance * baseAssetPriceInQuote) / totalPortfolioValueInQuote) * PERCENT_SCALE
    }
}
