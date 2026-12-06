package com.banjii.bot.regime

import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RegimeDetectorTest {
    private val detector = RegimeDetector()

    @Test
    fun `volatility above threshold returns high volatility`() {
        val regime =
            detector.detectRegime(
                latestClose = 100.0,
                indicators = indicators(sma20 = 100.0, volatilityPercent = 3.1),
            )

        assertThat(regime).isEqualTo(MarketRegime.HIGH_VOLATILITY)
    }

    @Test
    fun `close above sma threshold returns trend up`() {
        val regime =
            detector.detectRegime(
                latestClose = 102.0,
                indicators = indicators(sma20 = 100.0),
            )

        assertThat(regime).isEqualTo(MarketRegime.TREND_UP)
    }

    @Test
    fun `close below sma threshold returns trend down`() {
        val regime =
            detector.detectRegime(
                latestClose = 98.0,
                indicators = indicators(sma20 = 100.0),
            )

        assertThat(regime).isEqualTo(MarketRegime.TREND_DOWN)
    }

    @Test
    fun `close near sma returns range`() {
        val regime =
            detector.detectRegime(
                latestClose = 100.0,
                indicators = indicators(sma20 = 100.0),
            )

        assertThat(regime).isEqualTo(MarketRegime.RANGE)
    }

    private fun indicators(
        sma20: Double = 100.0,
        volatilityPercent: Double = 1.0,
    ): MarketIndicators =
        MarketIndicators(
            sma20 = sma20,
            volatilityPercent = volatilityPercent,
            recentHigh = 110.0,
            recentLow = 90.0,
        )
}
