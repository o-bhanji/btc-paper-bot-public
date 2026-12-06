package com.banjii.bot.carry.execution

import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.logging.BotLogger

/** Account-specific historical notes omitted from the public source. */
class CarryDustThreshold(
    private val config: CarryConfig,
    private val priceOf: (String) -> Double?,
    private val log: (String) -> Unit = BotLogger::info,
) {
    private val cache = mutableMapOf<String, Double>()

    /**
     * Units of [asset] worth [CarryConfig.dustUsd], or zero when the price is unknown.
     *
     * Zero is the safe direction. It makes any residue count as a real holding, so the strategy reports
     * a position it might not have rather than declaring one gone that it still owns — the second
     * mistake leaves an unhedged coin nobody is looking for.
     */
    fun unitsFor(asset: String): Double =
        cache.getOrPut(asset) {
            val price = runCatching { priceOf(asset) }.getOrNull()
            if (price == null || price <= 0.0) {
                log("$UNPRICED $asset has no usable price; treating any residue as a live holding")
                return@getOrPut 0.0
            }
            config.dustUsd / price
        }

    private companion object {
        const val UNPRICED = "CARRY: dust threshold unavailable —"
    }
}
