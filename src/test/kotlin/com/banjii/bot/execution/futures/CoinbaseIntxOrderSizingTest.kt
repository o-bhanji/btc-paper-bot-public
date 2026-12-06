package com.banjii.bot.execution.futures

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.math.RoundingMode

class CoinbaseIntxOrderSizingTest {
    @Test
    fun `normalizeBaseSize rounds down to increment when above minimums`() {
        val result =
            CoinbaseIntxOrderSizing.normalizeBaseSize(
                requestedQuantity = 0.00027,
                latestPrice = 75000.0,
                baseIncrement = "0.0001",
                baseMinSize = "0.0001",
                quoteMinSize = "10",
            )

        assertThat(result).isEqualTo(0.0002)
    }

    @Test
    fun `normalizeBaseSize rounds up to required minimum when below minimums`() {
        val result =
            CoinbaseIntxOrderSizing.normalizeBaseSize(
                requestedQuantity = 0.00005,
                latestPrice = 75000.0,
                baseIncrement = "0.0001",
                baseMinSize = "0.0001",
                quoteMinSize = "15",
            )

        assertThat(result).isEqualTo(0.0002)
    }

    @Test
    fun `adjustStopTriggerToPositionSide keeps long stop below market`() {
        val adjusted =
            CoinbaseIntxOrderSizing.adjustStopTriggerToPositionSide(
                candidateStopPrice = 76000.0,
                latestPrice = 75000.0,
                isLongPosition = true,
                quoteIncrement = BigDecimal("0.1"),
            )

        assertThat(adjusted).isEqualTo(74999.9)
    }

    @Test
    fun `adjustStopTriggerToPositionSide keeps short stop above market`() {
        val adjusted =
            CoinbaseIntxOrderSizing.adjustStopTriggerToPositionSide(
                candidateStopPrice = 74000.0,
                latestPrice = 75000.0,
                isLongPosition = false,
                quoteIncrement = BigDecimal("0.1"),
            )

        assertThat(adjusted).isEqualTo(75000.1)
    }

    @Test
    fun `normalizePrice follows rounding mode and increment`() {
        val down =
            CoinbaseIntxOrderSizing.normalizePrice(
                value = 73860.37,
                quoteIncrement = BigDecimal("0.1"),
                roundingMode = RoundingMode.DOWN,
            )
        val up =
            CoinbaseIntxOrderSizing.normalizePrice(
                value = 73860.31,
                quoteIncrement = BigDecimal("0.1"),
                roundingMode = RoundingMode.UP,
            )

        assertThat(down.toPlainString()).isEqualTo("73860.3")
        assertThat(up.toPlainString()).isEqualTo("73860.4")
    }
}
