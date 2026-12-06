package com.banjii.bot.bot.track

import com.banjii.bot.bot.orchestration.BotRunner
import com.banjii.bot.config.AppConfig
import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.PortfolioKey
import com.banjii.bot.model.StrategyDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.risk.RegimeAwarePolicyShaper
import com.banjii.bot.strategy.adaptive.AdaptiveDownsideReleaseDecider
import com.banjii.bot.strategy.adaptive.AdaptiveDownsideReleaseReasons
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class TrackPolicyRiskPreparationUseCaseTest {
    @Test
    fun `keeps signal when adaptive release is disabled`() {
        val useCase =
            TrackPolicyRiskPreparationUseCase(
                adaptiveDownsideReleaseDecider = AdaptiveDownsideReleaseDecider(),
                regimeAwarePolicyShaper = RegimeAwarePolicyShaper(),
            )
        val request = buildRequest(adaptiveReleaseEnabled = false)
        val strategyDecision = StrategyDecision(TradeSignal.WOULD_BUY, "original", 0.0, 0.0, 0.0)

        val result =
            useCase.prepare(
                request = request,
                trackContext = buildTrackContext(),
                strategyDecision = strategyDecision,
            )

        assertThat(result.strategyDecision.signal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(result.strategyDecision.reason).isEqualTo("original")
    }

    @Test
    fun `overrides hold to would-sell in trend-down adaptive release`() {
        val useCase =
            TrackPolicyRiskPreparationUseCase(
                adaptiveDownsideReleaseDecider = AdaptiveDownsideReleaseDecider(),
                regimeAwarePolicyShaper = RegimeAwarePolicyShaper(),
            )
        val request = buildRequest(adaptiveReleaseEnabled = true, marketRegime = MarketRegime.TREND_DOWN)
        val strategyDecision = StrategyDecision(TradeSignal.HOLD, "hold", 0.0, 0.0, 0.0)
        val history =
            List(request.campaignConfig.adaptiveDownsideTier1PersistenceCandles) {
                decisionRecord(regime = MarketRegime.TREND_DOWN, signal = TradeSignal.HOLD)
            }
        val trackContext = buildTrackContext(history)

        val result =
            useCase.prepare(
                request = request,
                trackContext = trackContext,
                strategyDecision = strategyDecision,
            )

        assertThat(result.strategyDecision.signal).isEqualTo(TradeSignal.WOULD_SELL)
        assertThat(result.strategyDecision.reason).isEqualTo(AdaptiveDownsideReleaseReasons.ADAPTIVE_DOWNSIDE_RELEASE)
    }

    private fun buildRequest(
        adaptiveReleaseEnabled: Boolean,
        marketRegime: MarketRegime = MarketRegime.RANGE,
    ): TrackExecutionRequest {
        val appConfig =
            AppConfig(
                symbol = "BTCEUR",
                interval = "15m",
                candleLimit = 200,
                volatilityThresholdPercent = 2.0,
                tradeAllocationPercent = 5.0,
                strategyVersion = "C02",
                executionMode = "FUTURES_LIVE",
                initialEurBalance = 50.9,
            )
        val campaignConfig =
            appConfig
                .campaignConfig()
                .copy(
                    adaptiveDownsideReleaseEnabled = adaptiveReleaseEnabled,
                    adaptiveDownsideAllowReleaseOnHold = true,
                    adaptiveDownsideTier1PersistenceCandles = 2,
                )
        return TrackExecutionRequest(
            track =
                BotRunner.StrategyTrack(
                    strategyVersion = "C02",
                    experimentName = "exp",
                    strategyRouterEnabled = true,
                    trendCampaignEnabled = false,
                    campaignQualityScoringEnabled = false,
                    portfolioKey = PortfolioKey("BTCEUR", "FUTURES_LIVE", "C02", "exp", "active"),
                ),
            latestPrice = 77_000.0,
            executionMode = ExecutionMode.FUTURES_LIVE,
            marketRegime = marketRegime,
            indicators = MarketIndicators(76_900.0, 1.2, 77_200.0, 76_500.0),
            currentTimestamp = Instant.now(),
            config = appConfig,
            strategyConfig = appConfig.strategyConfig(),
            campaignConfig = campaignConfig,
        )
    }

    private fun buildTrackContext(records: List<DecisionRecord> = emptyList()): TrackContext =
        TrackContext(
            trackRecords = records,
            cooldownRecords = emptyList(),
            currentPortfolio =
                PaperPortfolio(
                    eurBalance = 50.9,
                    btcBalance = 0.0,
                    initialEurBalance = 50.9,
                    lastPrice = 77_000.0,
                    portfolioValue = 50.9,
                    pnl = 0.0,
                ),
        )

    private fun decisionRecord(
        regime: MarketRegime,
        signal: TradeSignal,
    ) = DecisionRecord(
        timestamp = Instant.now().toString(),
        symbol = "BTCEUR",
        latestPrice = 77_000.0,
        sma20 = 76_900.0,
        volatilityPercent = 1.0,
        recentHigh = 77_500.0,
        recentLow = 76_500.0,
        marketRegime = regime.name,
        tradeSignal = signal.name,
        strategyVersion = "C02",
        experimentName = "exp",
        executionMode = "FUTURES_LIVE",
        decisionSource = "STRATEGY",
        strategyReason = "test",
        riskApproved = false,
        riskReason = "test",
        eurBalance = 50.9,
        btcBalance = 0.0,
        portfolioValue = 50.9,
        pnl = 0.0,
    )
}
