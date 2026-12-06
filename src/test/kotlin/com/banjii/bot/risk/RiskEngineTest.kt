package com.banjii.bot.risk

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.FuturesOverlayExitReason
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.strategy.TrendEpisodeReasons
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class RiskEngineTest {
    private val riskEngine = RiskEngine()

    @Test
    fun `hold is rejected`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.HOLD,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio = portfolio(),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("No trade signal generated")
    }

    @Test
    fun `pause grid is rejected`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.PAUSE_GRID,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio = portfolio(),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Grid paused due to market regime")
    }

    @Test
    fun `high volatility regime is rejected`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.HIGH_VOLATILITY,
                indicators = indicators(),
                portfolio = portfolio(),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Volatility too high")
    }

    @Test
    fun `volatility above risk threshold is rejected`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                indicators = indicators(volatilityPercent = 3.1),
                portfolio = portfolio(),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Volatility exceeds risk threshold")
    }

    @Test
    fun `would sell with zero btc is rejected`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio = portfolio(btcBalance = 0.0),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Cannot sell because simulated BTC balance is zero")
    }

    @Test
    fun `would sell with zero btc is approved for futures sell when shorting is enabled`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio = portfolio(btcBalance = 0.0),
                futuresAllowShortFromFlat = true,
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine (futures sell with shorting enabled)")
    }

    @Test
    fun `futures short-from-flat is blocked when sell cooldown is active`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio = portfolio(btcBalance = 0.0),
                latestApprovedSell = approvedSell("2026-05-07T09:30:00Z"),
                sellCooldownMinutes = 60,
                futuresAllowShortFromFlat = true,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Sell cooldown active")
    }

    @Test
    fun `futures short-from-flat is blocked after recent short regime invalidation close`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio = portfolio(btcBalance = 0.0),
                latestRegimeInvalidationClose =
                    regimeInvalidationClose(
                        timestamp = "2026-05-07T09:30:00Z",
                        invalidatingRegime = MarketRegime.TREND_UP,
                    ),
                sellCooldownMinutes = 60,
                futuresAllowShortFromFlat = true,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Recent failed short thesis cooldown active")
    }

    @Test
    fun `futures short-from-flat is approved after short regime invalidation cooldown expires`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio = portfolio(btcBalance = 0.0),
                latestRegimeInvalidationClose =
                    regimeInvalidationClose(
                        timestamp = "2026-05-07T08:30:00Z",
                        invalidatingRegime = MarketRegime.TREND_UP,
                    ),
                sellCooldownMinutes = 60,
                futuresAllowShortFromFlat = true,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine (futures sell with shorting enabled)")
    }

    @Test
    fun `futures short-from-flat is blocked in bullish range drift`() {
        val engine =
            RiskEngine(
                trendStabilityConfig =
                    TrendStabilityConfig(
                        enabled = true,
                        minScore = 70.0,
                    ),
            )

        val decision =
            engine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                indicators = indicators(sma20 = 100.0),
                latestPrice = 100.5,
                portfolio = portfolio(btcBalance = 0.0, lastPrice = 100.5),
                futuresAllowShortFromFlat = true,
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason)
            .isEqualTo(
                "Range bullish drift guard blocked futures short " +
                    "(rangeBias=RANGE_BULLISH_DRIFT)",
            )
    }

    @Test
    fun `futures short-from-flat is blocked in bullish range drift even when trend stability clears minimum`() {
        val engine =
            RiskEngine(
                trendStabilityConfig =
                    TrendStabilityConfig(
                        enabled = true,
                        minScore = 70.0,
                    ),
            )

        val decision =
            engine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                indicators = indicators(sma20 = 100.0),
                latestPrice = 100.0,
                portfolio = portfolio(btcBalance = 0.0, lastPrice = 100.0),
                futuresAllowShortFromFlat = true,
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason)
            .isEqualTo(
                "Range bullish drift guard blocked futures short " +
                    "(rangeBias=RANGE_BULLISH_DRIFT)",
            )
    }

    @Test
    fun `futures short-from-flat remains allowed in bullish range drift when safety gate is disabled`() {
        val engine =
            RiskEngine(
                trendStabilityConfig =
                    TrendStabilityConfig(
                        enabled = false,
                        minScore = 70.0,
                    ),
            )

        val decision =
            engine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
                indicators = indicators(sma20 = 100.0),
                latestPrice = 100.0,
                portfolio = portfolio(btcBalance = 0.0, lastPrice = 100.0),
                futuresAllowShortFromFlat = true,
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine (futures sell with shorting enabled)")
    }

    @Test
    fun `futures short-from-flat remains allowed in neutral range drift`() {
        val engine =
            RiskEngine(
                trendStabilityConfig =
                    TrendStabilityConfig(
                        enabled = true,
                        minScore = 70.0,
                    ),
            )

        val decision =
            engine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_NEUTRAL,
                indicators = indicators(sma20 = 100.0),
                latestPrice = 100.5,
                portfolio = portfolio(btcBalance = 0.0, lastPrice = 100.5),
                futuresAllowShortFromFlat = true,
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine (futures sell with shorting enabled)")
    }

    @Test
    fun `valid would buy is approved`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio = portfolio(),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
    }

    @Test
    fun `range buy below trend stability minimum remains rejected when challenger is disabled`() {
        val engine =
            RiskEngine(
                trendStabilityConfig =
                    TrendStabilityConfig(
                        enabled = true,
                        minScore = 70.0,
                    ),
            )

        val decision =
            engine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                indicators = indicators(sma20 = 100.0),
                latestPrice = 100.5,
                portfolio = portfolio(lastPrice = 100.5),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason)
            .isEqualTo("Trend stability guard blocked buy (score=66.3, min=70.0, rangeBias=UNKNOWN)")
    }

    @Test
    fun `range buy inside trend stability challenger band is approved when bearish drift qualified`() {
        val engine =
            RiskEngine(
                trendStabilityConfig =
                    TrendStabilityConfig(
                        enabled = true,
                        minScore = 70.0,
                        buyChallengerEnabled = true,
                        buyChallengerMinScore = 65.0,
                        buyChallengerMaxScore = 70.0,
                    ),
            )

        val decision =
            engine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                indicators = indicators(sma20 = 100.0),
                latestPrice = 100.5,
                portfolio = portfolio(lastPrice = 100.5),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason)
            .isEqualTo(
                "Signal approved by risk engine " +
                    "(trend stability bearish range BUY exception: score=66.3, min=65.0, " +
                    "mainMin=70.0, rangeBias=RANGE_BEARISH_DRIFT)",
            )
    }

    @Test
    fun `range buy challenger is blocked after recent long regime invalidation close`() {
        val engine =
            RiskEngine(
                trendStabilityConfig =
                    TrendStabilityConfig(
                        enabled = true,
                        minScore = 70.0,
                        buyChallengerEnabled = true,
                        buyChallengerMinScore = 65.0,
                        buyChallengerMaxScore = 70.0,
                    ),
            )

        val decision =
            engine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                indicators = indicators(sma20 = 100.0),
                latestPrice = 100.5,
                portfolio = portfolio(lastPrice = 100.5),
                latestRegimeInvalidationClose =
                    regimeInvalidationClose(
                        timestamp = "2026-05-07T09:30:00Z",
                        invalidatingRegime = MarketRegime.TREND_DOWN,
                    ),
                buyCooldownMinutes = 60,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Recent failed long thesis cooldown active")
    }

    @Test
    fun `range buy challenger is approved after long regime invalidation cooldown expires`() {
        val engine =
            RiskEngine(
                trendStabilityConfig =
                    TrendStabilityConfig(
                        enabled = true,
                        minScore = 70.0,
                        buyChallengerEnabled = true,
                        buyChallengerMinScore = 65.0,
                        buyChallengerMaxScore = 70.0,
                    ),
            )

        val decision =
            engine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                indicators = indicators(sma20 = 100.0),
                latestPrice = 100.5,
                portfolio = portfolio(lastPrice = 100.5),
                latestRegimeInvalidationClose =
                    regimeInvalidationClose(
                        timestamp = "2026-05-07T08:30:00Z",
                        invalidatingRegime = MarketRegime.TREND_DOWN,
                    ),
                buyCooldownMinutes = 60,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason)
            .isEqualTo(
                "Signal approved by risk engine " +
                    "(trend stability bearish range BUY exception: score=66.3, min=65.0, " +
                    "mainMin=70.0, rangeBias=RANGE_BEARISH_DRIFT)",
            )
    }

    @Test
    fun `range buy inside trend stability challenger band is rejected when drift is not bearish`() {
        val engine =
            RiskEngine(
                trendStabilityConfig =
                    TrendStabilityConfig(
                        enabled = true,
                        minScore = 70.0,
                        buyChallengerEnabled = true,
                        buyChallengerMinScore = 65.0,
                        buyChallengerMaxScore = 70.0,
                    ),
            )

        val decision =
            engine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_NEUTRAL,
                indicators = indicators(sma20 = 100.0),
                latestPrice = 100.5,
                portfolio = portfolio(lastPrice = 100.5),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason)
            .isEqualTo("Trend stability guard blocked buy (score=66.3, min=70.0, rangeBias=RANGE_NEUTRAL)")
    }

    @Test
    fun `range buy below challenger band remains rejected when challenger is enabled`() {
        val engine =
            RiskEngine(
                trendStabilityConfig =
                    TrendStabilityConfig(
                        enabled = true,
                        minScore = 70.0,
                        buyChallengerEnabled = true,
                        buyChallengerMinScore = 65.0,
                        buyChallengerMaxScore = 70.0,
                    ),
            )

        val decision =
            engine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                indicators = indicators(sma20 = 100.0),
                latestPrice = 101.0,
                portfolio = portfolio(lastPrice = 101.0),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason)
            .isEqualTo("Trend stability guard blocked buy (score=59.3, min=70.0, rangeBias=UNKNOWN)")
    }

    @Test
    fun `trend up buy below trend stability minimum is not eligible for range challenger`() {
        val engine =
            RiskEngine(
                trendStabilityConfig =
                    TrendStabilityConfig(
                        enabled = true,
                        minScore = 70.0,
                        buyChallengerEnabled = true,
                        buyChallengerMinScore = 65.0,
                        buyChallengerMaxScore = 70.0,
                    ),
            )

        val decision =
            engine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.TREND_UP,
                indicators = indicators(sma20 = 100.0),
                latestPrice = 100.5,
                portfolio = portfolio(lastPrice = 100.5),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason)
            .isEqualTo("Trend stability guard blocked buy (score=66.3, min=70.0, rangeBias=UNKNOWN)")
    }

    @Test
    fun `range would buy is rejected when btc exposure exceeds dynamic target`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 440.0,
                        btcBalance = 5.6,
                        lastPrice = 100.0,
                    ),
                rangeTargetBtcExposurePercent = 55.0,
                absoluteMaxBtcExposurePercent = 85.0,
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason.startsWith("BTC exposure exceeds dynamic buy threshold"))
        assertThat(decision.reason.contains("target=55.0%"))
        assertThat(decision.reason.contains("regime=RANGE"))
    }

    @Test
    fun `live-like range buy with high exposure is rejected`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 101.11292168,
                        btcBalance = 0.00298814,
                        lastPrice = 67851.76,
                    ),
                rangeTargetBtcExposurePercent = 55.0,
                absoluteMaxBtcExposurePercent = 85.0,
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason.startsWith("BTC exposure exceeds dynamic buy threshold"))
        assertThat(decision.reason.contains("target=55.0%"))
        assertThat(decision.reason.contains("regime=RANGE"))
    }

    @Test
    fun `trend up allows higher btc exposure than range`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.TREND_UP,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 500.0,
                        btcBalance = 10.0,
                        lastPrice = 100.0,
                    ),
                rangeTargetBtcExposurePercent = 55.0,
                trendUpTargetBtcExposurePercent = 80.0,
                absoluteMaxBtcExposurePercent = 85.0,
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
    }

    @Test
    fun `trend up buy is blocked above trend up target exposure`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.TREND_UP,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 200.0,
                        btcBalance = 8.0,
                        lastPrice = 100.0,
                    ),
                trendUpTargetBtcExposurePercent = 75.0,
                absoluteMaxBtcExposurePercent = 85.0,
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason.startsWith("BTC exposure exceeds dynamic buy threshold"))
        assertThat(decision.reason.contains("target=75.0%"))
        assertThat(decision.reason.contains("regime=TREND_UP"))
    }

    @Test
    fun `trend down blocks buys earlier than range`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.TREND_DOWN,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 500.0,
                        btcBalance = 5.0,
                        lastPrice = 100.0,
                    ),
                trendDownTargetBtcExposurePercent = 35.0,
                absoluteMaxBtcExposurePercent = 85.0,
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason.startsWith("BTC exposure exceeds dynamic buy threshold"))
        assertThat(decision.reason.contains("target=35.0%"))
        assertThat(decision.reason.contains("regime=TREND_DOWN"))
    }

    @Test
    fun `high volatility uses low dynamic buy target before volatility rejection`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.HIGH_VOLATILITY,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 700.0,
                        btcBalance = 3.0,
                        lastPrice = 100.0,
                    ),
                highVolatilityTargetBtcExposurePercent = 25.0,
                absoluteMaxBtcExposurePercent = 85.0,
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason.startsWith("BTC exposure exceeds dynamic buy threshold"))
        assertThat(decision.reason.contains("target=25.0%"))
        assertThat(decision.reason.contains("regime=HIGH_VOLATILITY"))
    }

    @Test
    fun `absolute max btc exposure blocks buys`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.TREND_UP,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 10.0,
                        btcBalance = 9.0,
                        lastPrice = 100.0,
                    ),
                trendUpTargetBtcExposurePercent = 95.0,
                absoluteMaxBtcExposurePercent = 85.0,
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason.startsWith("BTC exposure exceeds absolute max threshold"))
        assertThat(decision.reason.contains("absoluteMax=85.0%"))
    }

    @Test
    fun `would buy is rejected when cooldown is active`() {
        val currentTimestamp = Instant.parse("2026-05-07T10:00:00Z")
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio = portfolio(),
                latestApprovedBuy = approvedBuy("2026-05-07T09:30:00Z"),
                buyCooldownMinutes = 60,
                currentTimestamp = currentTimestamp,
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Buy cooldown active")
    }

    @Test
    fun `bearish range buy fresh setup reset blocks recent losing same setup`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                indicators = indicators(),
                portfolio = portfolio(eurBalance = 896.0, btcBalance = 1.0),
                latestApprovedBuy =
                    approvedBuy(
                        timestamp = "2026-05-07T09:30:00Z",
                        rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                        portfolioValue = 1000.0,
                    ),
                buyCooldownMinutes = 60,
                bearishRangeBuyFreshSetupResetEnabled = true,
                bearishRangeBuyFreshSetupResetMinLossPercent = 0.20,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason)
            .isEqualTo("Fresh setup reset required after failed bearish range buy (loss=0.4%, min=0.2%, window=60m)")
    }

    @Test
    fun `bearish range buy fresh setup reset allows when disabled`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                indicators = indicators(),
                portfolio = portfolio(eurBalance = 896.0, btcBalance = 1.0),
                latestApprovedBuy =
                    approvedBuy(
                        timestamp = "2026-05-07T09:30:00Z",
                        rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                    ),
                buyCooldownMinutes = 60,
                bearishRangeBuyFreshSetupResetEnabled = false,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Buy cooldown active")
    }

    @Test
    fun `bearish range buy fresh setup reset allows non bearish range setup`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_NEUTRAL,
                indicators = indicators(),
                portfolio = portfolio(eurBalance = 896.0, btcBalance = 1.0),
                latestApprovedBuy =
                    approvedBuy(
                        timestamp = "2026-05-07T09:30:00Z",
                        rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                    ),
                buyCooldownMinutes = 60,
                bearishRangeBuyFreshSetupResetEnabled = true,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Buy cooldown active")
    }

    @Test
    fun `bearish range buy fresh setup reset allows when loss is below threshold`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                indicators = indicators(),
                portfolio = portfolio(eurBalance = 899.0, btcBalance = 1.0),
                latestApprovedBuy =
                    approvedBuy(
                        timestamp = "2026-05-07T09:30:00Z",
                        rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                    ),
                buyCooldownMinutes = 60,
                bearishRangeBuyFreshSetupResetEnabled = true,
                bearishRangeBuyFreshSetupResetMinLossPercent = 0.20,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Buy cooldown active")
    }

    @Test
    fun `bearish range buy fresh setup reset allows when cooldown window expired`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                indicators = indicators(),
                portfolio = portfolio(eurBalance = 896.0, btcBalance = 1.0),
                latestApprovedBuy =
                    approvedBuy(
                        timestamp = "2026-05-07T08:30:00Z",
                        rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
                    ),
                buyCooldownMinutes = 60,
                bearishRangeBuyFreshSetupResetEnabled = true,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
    }

    @Test
    fun `trend up would buy uses longer trend up cooldown`() {
        val currentTimestamp = Instant.parse("2026-05-07T12:00:00Z")
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.TREND_UP,
                indicators = indicators(),
                portfolio = portfolio(),
                latestApprovedBuy = approvedBuy("2026-05-07T09:00:00Z"),
                buyCooldownMinutes = 60,
                trendUpCooldownMinutes = 240,
                trendUpTargetBtcExposurePercent = 70.0,
                currentTimestamp = currentTimestamp,
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Trend-up buy cooldown active")
    }

    @Test
    fun `trend up would buy is approved when trend up cooldown expired`() {
        val currentTimestamp = Instant.parse("2026-05-07T14:00:00Z")
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.TREND_UP,
                indicators = indicators(),
                portfolio = portfolio(),
                latestApprovedBuy = approvedBuy("2026-05-07T09:00:00Z"),
                buyCooldownMinutes = 60,
                trendUpCooldownMinutes = 240,
                trendUpTargetBtcExposurePercent = 70.0,
                currentTimestamp = currentTimestamp,
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
    }

    @Test
    fun `would buy is approved when exposure is below threshold and cooldown expired`() {
        val currentTimestamp = Instant.parse("2026-05-07T10:00:00Z")
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_BUY,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio = portfolio(),
                latestApprovedBuy = approvedBuy("2026-05-07T08:30:00Z"),
                buyCooldownMinutes = 60,
                currentTimestamp = currentTimestamp,
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
    }

    @Test
    fun `would sell is rejected when btc exposure is below dynamic sell threshold`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 500.0,
                        btcBalance = 5.0,
                        lastPrice = 100.0,
                    ),
                rangeTargetBtcExposurePercent = 55.0,
                exposureBufferPercent = 5.0,
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason.startsWith("BTC exposure below dynamic sell threshold"))
        assertThat(decision.reason.contains("target=55.0%"))
        assertThat(decision.reason.contains("buffer=5.0%"))
    }

    @Test
    fun `range sell uses partial allocation after recent trend up buy inside retention band`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 350.0,
                        btcBalance = 6.5,
                        lastPrice = 100.0,
                    ),
                latestApprovedTrendUpBuy = approvedTrendUpBuy("2026-05-07T09:00:00Z"),
                trendUpExposureRetentionEnabled = true,
                trendUpRetentionPartialSellEnabled = true,
                trendUpRetentionPartialSellAllocationPercent = 5.0,
                trendUpRetentionWindowMinutes = 1440,
                trendUpRetentionFloorPercent = 60.0,
                trendUpRetentionAllowSellAbovePercent = 70.0,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Range sell reduced by trend-up exposure retention")
        assertThat(decision.tradeAllocationPercentOverride).isEqualTo(5.0)
    }

    @Test
    fun `range sell is suppressed inside retention band when partial sell is disabled`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 350.0,
                        btcBalance = 6.5,
                        lastPrice = 100.0,
                    ),
                latestApprovedTrendUpBuy = approvedTrendUpBuy("2026-05-07T09:00:00Z"),
                trendUpExposureRetentionEnabled = true,
                trendUpRetentionPartialSellEnabled = false,
                trendUpRetentionWindowMinutes = 1440,
                trendUpRetentionFloorPercent = 60.0,
                trendUpRetentionAllowSellAbovePercent = 70.0,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Range sell suppressed by trend-up exposure retention")
    }

    @Test
    fun `range sell is allowed above retention allow sell threshold`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 300.0,
                        btcBalance = 7.0,
                        lastPrice = 100.0,
                    ),
                latestApprovedTrendUpBuy = approvedTrendUpBuy("2026-05-07T09:00:00Z"),
                trendUpExposureRetentionEnabled = true,
                trendUpRetentionWindowMinutes = 1440,
                trendUpRetentionFloorPercent = 60.0,
                trendUpRetentionAllowSellAbovePercent = 70.0,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
        assertThat(decision.tradeAllocationPercentOverride).isEqualTo(null)
    }

    @Test
    fun `range sell follows normal logic below retention floor`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 410.0,
                        btcBalance = 5.9,
                        lastPrice = 100.0,
                    ),
                latestApprovedTrendUpBuy = approvedTrendUpBuy("2026-05-07T09:00:00Z"),
                rangeTargetBtcExposurePercent = 50.0,
                exposureBufferPercent = 5.0,
                trendUpExposureRetentionEnabled = true,
                trendUpRetentionWindowMinutes = 1440,
                trendUpRetentionFloorPercent = 60.0,
                trendUpRetentionAllowSellAbovePercent = 70.0,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
    }

    @Test
    fun `range sell is allowed when there is no recent trend up buy`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 350.0,
                        btcBalance = 6.5,
                        lastPrice = 100.0,
                    ),
                trendUpExposureRetentionEnabled = true,
                trendUpRetentionWindowMinutes = 1440,
                trendUpRetentionFloorPercent = 60.0,
                trendUpRetentionAllowSellAbovePercent = 70.0,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
    }

    @Test
    fun `range sell is allowed when sma20 support is broken beyond retention threshold`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(sma20 = 100.0),
                portfolio =
                    portfolio(
                        eurBalance = 350.0,
                        btcBalance = 6.5,
                        lastPrice = 98.5,
                    ),
                latestPrice = 98.5,
                latestApprovedTrendUpBuy = approvedTrendUpBuy("2026-05-07T09:00:00Z"),
                trendUpExposureRetentionEnabled = true,
                trendUpRetentionWindowMinutes = 720,
                trendUpRetentionFloorPercent = 60.0,
                trendUpRetentionAllowSellAbovePercent = 70.0,
                trendUpRetentionRequireAboveSma20 = true,
                trendUpRetentionMaxSmaBreakPercent = 1.0,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
    }

    @Test
    fun `range sell is reduced when price is within allowed sma20 support noise`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(sma20 = 100.0),
                portfolio =
                    portfolio(
                        eurBalance = 350.0,
                        btcBalance = 6.5,
                        lastPrice = 99.5,
                    ),
                latestPrice = 99.5,
                latestApprovedTrendUpBuy = approvedTrendUpBuy("2026-05-07T09:00:00Z"),
                trendUpExposureRetentionEnabled = true,
                trendUpRetentionPartialSellEnabled = true,
                trendUpRetentionPartialSellAllocationPercent = 5.0,
                trendUpRetentionWindowMinutes = 720,
                trendUpRetentionFloorPercent = 60.0,
                trendUpRetentionAllowSellAbovePercent = 70.0,
                trendUpRetentionRequireAboveSma20 = true,
                trendUpRetentionMaxSmaBreakPercent = 1.0,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Range sell reduced by trend-up exposure retention")
        assertThat(decision.tradeAllocationPercentOverride).isEqualTo(5.0)
    }

    @Test
    fun `range sell uses trend episode partial allocation after recent episode entry`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 350.0,
                        btcBalance = 6.5,
                        lastPrice = 100.0,
                    ),
                latestApprovedTrendEpisodeBuy = approvedTrendEpisodeBuy("2026-05-07T09:00:00Z"),
                trendEpisodeRetentionEnabled = true,
                trendEpisodePartialSellAllocationPercent = 3.0,
                trendEpisodeRetentionWindowMinutes = 1440,
                trendEpisodeRetentionFloorPercent = 60.0,
                trendEpisodeRetentionAllowSellAbovePercent = 70.0,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo(TrendEpisodeReasons.PARTIAL_SELL)
        assertThat(decision.tradeAllocationPercentOverride).isEqualTo(3.0)
    }

    @Test
    fun `range sell uses trend campaign partial allocation after recent campaign entry`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 350.0,
                        btcBalance = 6.5,
                        lastPrice = 100.0,
                    ),
                latestApprovedTrendCampaignBuy = approvedTrendCampaignBuy("2026-05-07T09:00:00Z"),
                trendCampaignRetentionEnabled = true,
                trendCampaignPartialSellAllocationPercent = 3.0,
                trendCampaignRetentionWindowMinutes = 1440,
                trendCampaignRetentionFloorPercent = 60.0,
                trendCampaignRetentionAllowSellAbovePercent = 70.0,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo(TrendEpisodeReasons.CAMPAIGN_PARTIAL_SELL)
        assertThat(decision.tradeAllocationPercentOverride).isEqualTo(3.0)
    }

    @Test
    fun `range sell is allowed when trend up retention window expired`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 350.0,
                        btcBalance = 6.5,
                        lastPrice = 100.0,
                    ),
                latestApprovedTrendUpBuy = approvedTrendUpBuy("2026-05-07T09:00:00Z"),
                trendUpExposureRetentionEnabled = true,
                trendUpRetentionWindowMinutes = 720,
                trendUpRetentionFloorPercent = 60.0,
                trendUpRetentionAllowSellAbovePercent = 70.0,
                currentTimestamp = Instant.parse("2026-05-07T22:00:01Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
    }

    @Test
    fun `trend down sell is not suppressed by trend up retention guard`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.TREND_DOWN,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 350.0,
                        btcBalance = 6.5,
                        lastPrice = 100.0,
                    ),
                latestApprovedTrendUpBuy = approvedTrendUpBuy("2026-05-07T09:00:00Z"),
                trendUpExposureRetentionEnabled = true,
                trendUpRetentionWindowMinutes = 1440,
                trendUpRetentionFloorPercent = 60.0,
                trendUpRetentionAllowSellAbovePercent = 70.0,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
    }

    @Test
    fun `high volatility sell is not suppressed by trend up retention guard`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.HIGH_VOLATILITY,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 350.0,
                        btcBalance = 6.5,
                        lastPrice = 100.0,
                    ),
                latestApprovedTrendUpBuy = approvedTrendUpBuy("2026-05-07T09:00:00Z"),
                trendUpExposureRetentionEnabled = true,
                trendUpRetentionWindowMinutes = 1440,
                trendUpRetentionFloorPercent = 60.0,
                trendUpRetentionAllowSellAbovePercent = 70.0,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
    }

    @Test
    fun `range sell behavior is unchanged when trend up retention guard is disabled`() {
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 350.0,
                        btcBalance = 6.5,
                        lastPrice = 100.0,
                    ),
                latestApprovedTrendUpBuy = approvedTrendUpBuy("2026-05-07T09:00:00Z"),
                trendUpExposureRetentionEnabled = false,
                trendUpRetentionWindowMinutes = 1440,
                trendUpRetentionFloorPercent = 60.0,
                trendUpRetentionAllowSellAbovePercent = 70.0,
                currentTimestamp = Instant.parse("2026-05-07T10:00:00Z"),
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
    }

    @Test
    fun `would sell is rejected when sell cooldown is active`() {
        val currentTimestamp = Instant.parse("2026-05-07T10:00:00Z")
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 100.0,
                        btcBalance = 2.0,
                        lastPrice = 100.0,
                    ),
                latestApprovedSell = approvedSell("2026-05-07T09:30:00Z"),
                targetBtcExposurePercent = 50.0,
                sellCooldownMinutes = 60,
                currentTimestamp = currentTimestamp,
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Sell cooldown active")
    }

    @Test
    fun `would sell is approved when exposure is above threshold and cooldown expired`() {
        val currentTimestamp = Instant.parse("2026-05-07T10:00:00Z")
        val decision =
            riskEngine.validate(
                signal = TradeSignal.WOULD_SELL,
                regime = MarketRegime.RANGE,
                indicators = indicators(),
                portfolio =
                    portfolio(
                        eurBalance = 100.0,
                        btcBalance = 2.0,
                        lastPrice = 100.0,
                    ),
                latestApprovedSell = approvedSell("2026-05-07T08:30:00Z"),
                targetBtcExposurePercent = 50.0,
                sellCooldownMinutes = 60,
                currentTimestamp = currentTimestamp,
            )

        assertThat(decision.approved).isTrue()
        assertThat(decision.reason).isEqualTo("Signal approved by risk engine")
    }

    /** Account-specific historical notes omitted from the public source. */
    @Test
    fun `bearish drift longs are blocked when only neutral longs are admitted`() {
        val decision =
            riskEngine.validate(
                context = longContext(RangeBias.RANGE_BEARISH_DRIFT),
                config = RiskEngineConfig(longNeutralBiasOnlyEnabled = true),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Long blocked: range bias RANGE_BEARISH_DRIFT is not RANGE_NEUTRAL")
    }

    @Test
    fun `bullish drift longs are blocked when only neutral longs are admitted`() {
        val decision =
            riskEngine.validate(
                context = longContext(RangeBias.RANGE_BULLISH_DRIFT),
                config = RiskEngineConfig(longNeutralBiasOnlyEnabled = true),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Long blocked: range bias RANGE_BULLISH_DRIFT is not RANGE_NEUTRAL")
    }

    /** The exception exists for a specific measured population. An unclassifiable bias is not it. */
    @Test
    fun `longs with an unknown range bias are blocked when only neutral longs are admitted`() {
        val decision =
            riskEngine.validate(
                context = longContext(rangeBias = null),
                config = RiskEngineConfig(longNeutralBiasOnlyEnabled = true),
            )

        assertThat(decision.approved).isFalse()
        assertThat(decision.reason).isEqualTo("Long blocked: range bias UNKNOWN is not RANGE_NEUTRAL")
    }

    @Test
    fun `neutral longs are not blocked by the direction rule`() {
        val decision =
            riskEngine.validate(
                context = longContext(RangeBias.RANGE_NEUTRAL),
                config = RiskEngineConfig(longNeutralBiasOnlyEnabled = true),
            )

        assertThat(decision.reason).doesNotContain("Long blocked")
    }

    @Test
    fun `shorts are untouched when only neutral longs are admitted`() {
        val decision =
            riskEngine.validate(
                context = longContext(RangeBias.RANGE_BEARISH_DRIFT).copy(signal = TradeSignal.WOULD_SELL),
                config = RiskEngineConfig(longNeutralBiasOnlyEnabled = true),
            )

        assertThat(decision.reason).doesNotContain("Long blocked")
    }

    /** Absent config must leave today's behaviour exactly as it is. */
    @Test
    fun `bearish drift longs are admitted when the rule is off`() {
        val decision =
            riskEngine.validate(
                context = longContext(RangeBias.RANGE_BEARISH_DRIFT),
                config = RiskEngineConfig(),
            )

        assertThat(decision.reason).doesNotContain("Long blocked")
    }

    private fun longContext(rangeBias: RangeBias?): RiskValidationContext =
        RiskValidationContext(
            signal = TradeSignal.WOULD_BUY,
            regime = MarketRegime.RANGE,
            rangeBias = rangeBias,
            indicators = indicators(),
            portfolio = portfolio(),
            latestPrice = 100.0,
        )

    private fun indicators(
        volatilityPercent: Double = 1.0,
        sma20: Double = 100.0,
    ): MarketIndicators =
        MarketIndicators(
            sma20 = sma20,
            volatilityPercent = volatilityPercent,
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

    private fun approvedBuy(
        timestamp: String,
        rangeBias: RangeBias? = null,
        portfolioValue: Double = 1000.0,
    ): DecisionRecord {
        return approvedDecision(
            timestamp = timestamp,
            signal = TradeSignal.WOULD_BUY,
            rangeBias = rangeBias,
            portfolioValue = portfolioValue,
        )
    }

    private fun approvedTrendUpBuy(timestamp: String): DecisionRecord =
        approvedDecision(
            timestamp = timestamp,
            signal = TradeSignal.WOULD_BUY,
            marketRegime = MarketRegime.TREND_UP,
        )

    private fun approvedTrendEpisodeBuy(timestamp: String): DecisionRecord =
        approvedDecision(
            timestamp = timestamp,
            signal = TradeSignal.WOULD_BUY,
            marketRegime = MarketRegime.TREND_UP,
            strategyReason = TrendEpisodeReasons.INITIAL_ACCUMULATION,
        )

    private fun approvedTrendCampaignBuy(timestamp: String): DecisionRecord =
        approvedDecision(
            timestamp = timestamp,
            signal = TradeSignal.WOULD_BUY,
            marketRegime = MarketRegime.TREND_UP,
            strategyReason = TrendEpisodeReasons.CAMPAIGN_INITIAL_ACCUMULATION,
        )

    private fun approvedSell(timestamp: String): DecisionRecord {
        return approvedDecision(timestamp = timestamp, signal = TradeSignal.WOULD_SELL)
    }

    private fun regimeInvalidationClose(
        timestamp: String,
        invalidatingRegime: MarketRegime,
    ): DecisionRecord =
        approvedDecision(
            timestamp = timestamp,
            signal = TradeSignal.HOLD,
            marketRegime = invalidatingRegime,
        ).copy(
            riskApproved = false,
            riskReason = "No trade signal generated",
            futuresLifecycleExitReason = FuturesOverlayExitReason.REGIME_INVALIDATION.name,
            futuresLifecycleCloseExecutedQty = 0.0031,
        )

    private fun approvedDecision(
        timestamp: String,
        signal: TradeSignal,
        marketRegime: MarketRegime = MarketRegime.RANGE,
        rangeBias: RangeBias? = null,
        strategyReason: String = "Test strategy reason",
        portfolioValue: Double = 1000.0,
    ): DecisionRecord =
        DecisionRecord(
            timestamp = timestamp,
            symbol = "BTCEUR",
            latestPrice = 100.0,
            sma20 = 100.0,
            volatilityPercent = 1.0,
            recentHigh = 110.0,
            recentLow = 90.0,
            marketRegime = marketRegime.name,
            tradeSignal = signal.name,
            strategyReason = strategyReason,
            rangeBias = rangeBias?.name,
            riskApproved = true,
            riskReason = "Signal approved by risk engine",
            eurBalance = 800.0,
            btcBalance = 2.0,
            portfolioValue = portfolioValue,
            pnl = 0.0,
        )
}
