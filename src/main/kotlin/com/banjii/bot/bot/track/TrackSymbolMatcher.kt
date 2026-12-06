package com.banjii.bot.bot.track

import com.banjii.bot.market.MarketSymbolMatcher

object TrackSymbolMatcher {
    fun symbolsMatch(
        venueSymbol: String,
        configSymbol: String,
    ): Boolean = MarketSymbolMatcher.symbolsMatch(venueSymbol, configSymbol)

    fun matchesInstrument(
        venueSymbol: String,
        configSymbol: String,
        venueProductId: String?,
    ): Boolean = MarketSymbolMatcher.matchesInstrument(venueSymbol, configSymbol, venueProductId)
}
