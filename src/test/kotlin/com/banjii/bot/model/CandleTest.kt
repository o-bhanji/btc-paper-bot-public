package com.banjii.bot.model

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class CandleTest {
    @Test
    fun `stores candle values`() {
        val candle =
            Candle(
                openTime = 1L,
                open = BigDecimal("100.00"),
                high = BigDecimal("110.00"),
                low = BigDecimal("90.00"),
                close = BigDecimal("105.00"),
                volume = BigDecimal("12.50"),
                closeTime = 2L,
            )

        assertThat(candle.close).isEqualTo(BigDecimal("105.00"))
    }
}
