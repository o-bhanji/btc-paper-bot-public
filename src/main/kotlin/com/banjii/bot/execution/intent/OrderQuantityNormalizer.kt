package com.banjii.bot.execution.intent

import java.math.BigDecimal
import java.math.RoundingMode

object OrderQuantityNormalizer {
    fun normalizeBuyQuoteOrderQty(
        requestedNotional: Double,
        minNotional: Double,
        quoteAssetPrecision: Int,
    ): Double {
        val precision = quoteAssetPrecision.coerceIn(0, 8)
        val roundedRequested =
            BigDecimal.valueOf(requestedNotional)
                .setScale(precision, RoundingMode.DOWN)
        val roundedMin =
            BigDecimal.valueOf(minNotional)
                .setScale(precision, RoundingMode.UP)
        val normalized = if (roundedRequested < roundedMin) roundedMin else roundedRequested
        return normalized.toDouble()
    }

    fun normalizeSellQuantity(
        requestedQuantity: Double,
        latestPrice: Double,
        minQuantity: Double,
        stepSize: Double,
        minNotional: Double,
    ): Double {
        val step = BigDecimal.valueOf(stepSize.takeIf { it > 0.0 } ?: DEFAULT_STEP_SIZE)
        val resolvedMinQuantity = BigDecimal.valueOf(minQuantity.takeIf { it > 0.0 } ?: step.toDouble())
        var quantity =
            BigDecimal.valueOf(requestedQuantity)
                .max(resolvedMinQuantity)
                .let { alignToStepDown(it, step) }

        if (quantity < resolvedMinQuantity) {
            quantity = resolvedMinQuantity
        }

        if (latestPrice > 0.0 && minNotional > 0.0) {
            val notional = quantity.multiply(BigDecimal.valueOf(latestPrice))
            if (notional < BigDecimal.valueOf(minNotional)) {
                val minNotionalQty =
                    BigDecimal.valueOf(minNotional)
                        .divide(
                            BigDecimal.valueOf(latestPrice),
                            step.scale() + MIN_NOTIONAL_DIVISION_EXTRA_SCALE,
                            RoundingMode.UP,
                        )
                quantity =
                    minNotionalQty
                        .let { alignToStepUp(it, step) }
                        .max(resolvedMinQuantity)
            }
        }

        return quantity.toDouble()
    }

    private fun alignToStepDown(
        value: BigDecimal,
        step: BigDecimal,
    ): BigDecimal =
        value
            .divide(step, STEP_MULTIPLE_SCALE, RoundingMode.DOWN)
            .multiply(step)
            .setScale(step.scale(), RoundingMode.DOWN)

    private fun alignToStepUp(
        value: BigDecimal,
        step: BigDecimal,
    ): BigDecimal =
        value
            .divide(step, STEP_MULTIPLE_SCALE, RoundingMode.UP)
            .multiply(step)
            .setScale(step.scale(), RoundingMode.UP)

    private const val MIN_NOTIONAL_DIVISION_EXTRA_SCALE = 8
    private const val STEP_MULTIPLE_SCALE = 0
    private const val DEFAULT_STEP_SIZE = 0.00000001
}
