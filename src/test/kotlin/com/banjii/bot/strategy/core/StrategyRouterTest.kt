package com.banjii.bot.strategy.core

import com.banjii.bot.model.Candle
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RangeBias
import com.banjii.bot.strategy.RangeStrategy
import com.banjii.bot.strategy.TrendCampaignState
import com.banjii.bot.strategy.TrendEpisodeReasons
import com.banjii.bot.strategy.TrendEpisodeState
import com.banjii.bot.strategy.TrendUpStrategy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class StrategyRouterTest {
    private val router = StrategyRouter()

    @Test
    fun `range routes to range strategy`() {
        val decision =
            router.generateSignal(
                latestClose = 94.0,
                indicators = indicators(),
                regime = MarketRegime.RANGE,
                portfolio = portfolio(),
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(decision.reason).isEqualTo("Price near lower range zone")
    }

    @Test
    fun `trend up routes to trend up strategy`() {
        val decision =
            router.generateSignal(
                latestClose = 101.0,
                indicators = indicators(sma20 = 100.0),
                regime = MarketRegime.TREND_UP,
                portfolio = portfolio(eurBalance = 900.0, btcBalance = 1.0),
                trendUpTargetBtcExposurePercent = 70.0,
                trendUpStrategyAllocationPercent = 5.0,
                trendUpMaxSmaPremiumPercent = 1.5,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(decision.reason).isEqualTo("Trend-up controlled pullback accumulation")
        assertThat(decision.tradeAllocationPercentOverride).isEqualTo(5.0)
    }

    @Test
    fun `trend down preserves baseline hold behavior`() {
        val decision =
            router.generateSignal(
                latestClose = 98.0,
                indicators = indicators(),
                regime = MarketRegime.TREND_DOWN,
                portfolio = portfolio(eurBalance = 200.0, btcBalance = 8.0),
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo("Holding due to trend down")
    }

    @Test
    fun `high volatility routes to high volatility strategy`() {
        val decision =
            router.generateSignal(
                latestClose = 100.0,
                indicators = indicators(),
                regime = MarketRegime.HIGH_VOLATILITY,
                portfolio = portfolio(),
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.PAUSE_GRID)
        assertThat(decision.reason).isEqualTo("Grid paused due to high volatility")
    }

    @Test
    fun `range strategy matches old upper range sell behavior`() {
        val decision =
            RangeStrategy().generateSignal(
                latestClose = 106.0,
                indicators = indicators(),
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.WOULD_SELL)
        assertThat(decision.reason).isEqualTo("Price near upper range zone")
    }

    @Test
    fun `range router suppresses upper range sell in bullish range drift`() {
        val decision =
            router.generateSignal(
                latestClose = 106.0,
                indicators = indicators(),
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                portfolio = portfolio(),
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo("Upper range sell suppressed by bullish range drift")
    }

    @Test
    fun `range router blocks lower range buy during active downside momentum`() {
        val decision =
            router.generateSignal(
                latestClose = 93.0,
                indicators = indicators(),
                regime = MarketRegime.RANGE,
                portfolio = portfolio(),
                candles =
                    candles(
                        100.0 to 99.3,
                        99.3 to 97.6,
                        97.6 to 95.1,
                        95.1 to 93.0,
                    ),
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo("Lower range buy blocked by active downside momentum")
    }

    @Test
    fun `trend up strategy does not sell upper range automatically`() {
        val decision =
            TrendUpStrategy().generateSignal(
                latestClose = 106.0,
                indicators = indicators(sma20 = 100.0),
                portfolio = portfolio(eurBalance = 200.0, btcBalance = 8.0),
                trendUpTargetBtcExposurePercent = 75.0,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo("Holding during trend up")
    }

    @Test
    fun `trend up strategy holds when price is too far from sma20`() {
        val decision =
            TrendUpStrategy().generateSignal(
                latestClose = 102.0,
                indicators = indicators(sma20 = 100.0),
                portfolio = portfolio(eurBalance = 900.0, btcBalance = 1.0),
                trendUpTargetBtcExposurePercent = 70.0,
                trendUpMaxSmaPremiumPercent = 1.5,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo("Holding during trend up")
    }

    @Test
    fun `trend up strategy holds when exposure is already near target`() {
        val decision =
            TrendUpStrategy().generateSignal(
                latestClose = 101.0,
                indicators = indicators(sma20 = 100.0),
                portfolio = portfolio(eurBalance = 300.0, btcBalance = 7.0),
                trendUpTargetBtcExposurePercent = 70.0,
                trendUpMaxSmaPremiumPercent = 1.5,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo("Holding during trend up")
    }

    @Test
    fun `trend episode emits one initial accumulation when entry unused`() {
        val decision =
            TrendUpStrategy().generateSignal(
                latestClose = 101.0,
                indicators = indicators(sma20 = 100.0),
                portfolio = portfolio(eurBalance = 900.0, btcBalance = 1.0),
                trendEpisodeEnabled = true,
                trendEpisodeState = TrendEpisodeState(active = true, entryUsed = false),
                trendEpisodeEntryAllocationPercent = 5.0,
                trendEpisodeMaxEntryExposurePercent = 70.0,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(decision.reason).isEqualTo(TrendEpisodeReasons.INITIAL_ACCUMULATION)
        assertThat(decision.tradeAllocationPercentOverride).isEqualTo(5.0)
    }

    @Test
    fun `trend episode blocks repeated accumulation after entry used`() {
        val decision =
            TrendUpStrategy().generateSignal(
                latestClose = 101.0,
                indicators = indicators(sma20 = 100.0),
                portfolio = portfolio(eurBalance = 900.0, btcBalance = 1.0),
                trendEpisodeEnabled = true,
                trendEpisodeState = TrendEpisodeState(active = true, entryUsed = true),
                trendEpisodeEntryAllocationPercent = 5.0,
                trendEpisodeMaxEntryExposurePercent = 70.0,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo(TrendEpisodeReasons.ENTRY_ALREADY_USED)
    }

    @Test
    fun `trend campaign emits initial accumulation when campaign is active and unused`() {
        val decision =
            TrendUpStrategy().generateSignal(
                latestClose = 101.0,
                indicators = indicators(sma20 = 100.0),
                portfolio = portfolio(eurBalance = 900.0, btcBalance = 1.0),
                trendCampaignEnabled = true,
                trendCampaignState = TrendCampaignState(active = true, entryUsed = false),
                trendCampaignEntryAllocationPercent = 5.0,
                trendCampaignMaxEntryExposurePercent = 70.0,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(decision.reason).isEqualTo(TrendEpisodeReasons.CAMPAIGN_INITIAL_ACCUMULATION)
        assertThat(decision.tradeAllocationPercentOverride).isEqualTo(5.0)
    }

    @Test
    fun `trend campaign holds before campaign is active`() {
        val decision =
            TrendUpStrategy().generateSignal(
                latestClose = 101.0,
                indicators = indicators(sma20 = 100.0),
                portfolio = portfolio(eurBalance = 900.0, btcBalance = 1.0),
                trendCampaignEnabled = true,
                trendCampaignState = TrendCampaignState(active = false, entryUsed = false),
                trendCampaignEntryAllocationPercent = 5.0,
                trendCampaignMaxEntryExposurePercent = 70.0,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo(TrendEpisodeReasons.CAMPAIGN_NOT_ACTIVE)
    }

    @Test
    fun `trend campaign blocks repeated accumulation after entry used`() {
        val decision =
            TrendUpStrategy().generateSignal(
                latestClose = 101.0,
                indicators = indicators(sma20 = 100.0),
                portfolio = portfolio(eurBalance = 900.0, btcBalance = 1.0),
                trendCampaignEnabled = true,
                trendCampaignState = TrendCampaignState(active = true, entryUsed = true),
                trendCampaignEntryAllocationPercent = 5.0,
                trendCampaignMaxEntryExposurePercent = 70.0,
            )

        assertThat(decision.signal).isEqualTo(TradeSignal.HOLD)
        assertThat(decision.reason).isEqualTo(TrendEpisodeReasons.CAMPAIGN_ENTRY_ALREADY_USED)
    }

    private fun indicators(sma20: Double = 100.0): MarketIndicators =
        MarketIndicators(
            sma20 = sma20,
            volatilityPercent = 1.0,
            recentHigh = 110.0,
            recentLow = 90.0,
        )

    private fun portfolio(
        eurBalance: Double = 1000.0,
        btcBalance: Double = 0.1,
        lastPrice: Double = 100.0,
    ): PaperPortfolio {
        val portfolioValue = eurBalance + (btcBalance * lastPrice)

        return PaperPortfolio(
            eurBalance = eurBalance,
            btcBalance = btcBalance,
            initialEurBalance = 1000.0,
            lastPrice = lastPrice,
            portfolioValue = portfolioValue,
            pnl = portfolioValue - 1000.0,
        )
    }

    private fun candles(vararg prices: Pair<Double, Double>): List<Candle> =
        prices.mapIndexed { index, (open, close) ->
            Candle(
                openTime = index.toLong(),
                open = open.toBigDecimal(),
                high = maxOf(open, close).toBigDecimal(),
                low = minOf(open, close).toBigDecimal(),
                close = close.toBigDecimal(),
                volume = BigDecimal.ONE,
                closeTime = index.toLong(),
            )
        }
}
