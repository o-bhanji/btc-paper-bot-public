package com.banjii.bot.market

object MarketSymbolMatcher {
    private const val BASE_ASSET_LENGTH = 3

    fun symbolsMatch(
        venueSymbol: String,
        configSymbol: String,
    ): Boolean {
        if (venueSymbol.equals(configSymbol, ignoreCase = true)) return true

        val venueBase = extractBaseAsset(venueSymbol)
        val configBase = extractBaseAsset(configSymbol)
        return venueBase.isNotEmpty() && venueBase == configBase
    }

    fun matchesInstrument(
        venueSymbol: String,
        configSymbol: String,
        venueProductId: String?,
    ): Boolean {
        if (!venueProductId.isNullOrBlank() && venueSymbol.equals(venueProductId, ignoreCase = true)) {
            return true
        }
        return symbolsMatch(venueSymbol, configSymbol)
    }

    fun extractBaseAsset(symbol: String): String {
        val normalized = symbol.uppercase().replace(Regex("[^A-Z0-9]"), "")
        if (normalized.isEmpty()) return ""
        return if (normalized.length >= BASE_ASSET_LENGTH) {
            normalized.substring(0, BASE_ASSET_LENGTH)
        } else {
            normalized
        }
    }
}
