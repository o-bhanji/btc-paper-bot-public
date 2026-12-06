package com.banjii.bot.execution.futures

import java.math.BigDecimal
import java.math.RoundingMode

internal object CoinbaseIntxOrderSizing {
    private const val MIN_STOP_TICK_FALLBACK = 0.1

    fun normalizeBaseSize(
        requestedQuantity: Double,
        latestPrice: Double,
        baseIncrement: String?,
        baseMinSize: String?,
        quoteMinSize: String?,
    ): Double {
        if (requestedQuantity <= 0.0 || latestPrice <= 0.0) return 0.0
        val quantity = BigDecimal.valueOf(requestedQuantity)
        val increment = baseIncrement?.toBigDecimalOrNull()
        val minSize = baseMinSize?.toBigDecimalOrNull()
        val quoteMin = quoteMinSize?.toBigDecimalOrNull()
        val quoteFloorBase =
            if (quoteMin != null && quoteMin > BigDecimal.ZERO) {
                quoteMin.divide(BigDecimal.valueOf(latestPrice), 16, RoundingMode.UP)
            } else {
                BigDecimal.ZERO
            }
        val requiredMin = maxOf(minSize ?: BigDecimal.ZERO, quoteFloorBase)

        val steppedDown =
            if (increment != null && increment > BigDecimal.ZERO) {
                quantity
                    .divide(increment, 0, RoundingMode.DOWN)
                    .multiply(increment)
            } else {
                quantity
            }

        val adjusted =
            if (steppedDown < requiredMin) {
                if (increment != null && increment > BigDecimal.ZERO) {
                    requiredMin
                        .divide(increment, 0, RoundingMode.UP)
                        .multiply(increment)
                } else {
                    requiredMin
                }
            } else {
                steppedDown
            }

        return adjusted.toDouble()
    }

    fun normalizePrice(
        value: Double,
        quoteIncrement: BigDecimal?,
        roundingMode: RoundingMode,
    ): BigDecimal {
        val price = BigDecimal.valueOf(value)
        if (quoteIncrement == null || quoteIncrement <= BigDecimal.ZERO) {
            return price
        }
        return price
            .divide(quoteIncrement, 0, roundingMode)
            .multiply(quoteIncrement)
    }

    fun adjustStopTriggerToPositionSide(
        candidateStopPrice: Double,
        latestPrice: Double,
        isLongPosition: Boolean,
        quoteIncrement: BigDecimal,
    ): Double {
        val tick = quoteIncrement.toDouble().coerceAtLeast(MIN_STOP_TICK_FALLBACK)
        return if (isLongPosition) {
            if (candidateStopPrice < latestPrice) candidateStopPrice else latestPrice - tick
        } else {
            if (candidateStopPrice > latestPrice) candidateStopPrice else latestPrice + tick
        }
    }
}
