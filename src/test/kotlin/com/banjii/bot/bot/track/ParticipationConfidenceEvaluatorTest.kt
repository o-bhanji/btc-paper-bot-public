package com.banjii.bot.bot.track

import com.banjii.bot.config.AppConfig
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.persistence.FuturesLifecycleState
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class ParticipationConfidenceEvaluatorTest {
    @Test
    fun `returns strong band for aligned trend clean volatility and progressed protection`() {
        val outcome =
            ParticipationConfidenceEvaluator.evaluate(
                input(
                    positionAmt = 0.0002,
                    marketRegime = MarketRegime.TREND_UP,
                    volatilityPercent = 1.0,
                    latestPrice = 70250.0,
                    lifecycleState =
                        lifecycleState(
                            partialTpTaken = true,
                            stopMovedToProfitLock = true,
                            bestFavorablePrice = 70250.0,
                        ),
                ),
            )

        assertThat(outcome.band).isEqualTo(ParticipationConfidenceEvaluator.Band.STRONG)
        assertThat(outcome.score).isGreaterThan(80.0)
        assertThat(outcome.reasons).containsExactly(
            ParticipationConfidenceEvaluator.ReasonCode.REGIME_ALIGNED_TREND,
            ParticipationConfidenceEvaluator.ReasonCode.VOLATILITY_CLEAN,
            ParticipationConfidenceEvaluator.ReasonCode.PROTECTION_BOTH_PROGRESS_FLAGS,
            ParticipationConfidenceEvaluator.ReasonCode.GIVEBACK_MINIMAL,
        )
    }

    @Test
    fun `returns collapse band for opposite-trend high-vol stress and missing protection`() {
        val config = baseConfig().copy(participationConfidenceSoftCollapseScore = 45.0)
        val outcome =
            ParticipationConfidenceEvaluator.evaluate(
                input(
                    positionAmt = 0.0002,
                    marketRegime = MarketRegime.TREND_DOWN,
                    volatilityPercent = 7.0,
                    latestPrice = 69800.0,
                    lifecycleState = null,
                    config = config,
                ),
            )

        assertThat(outcome.band).isEqualTo(ParticipationConfidenceEvaluator.Band.COLLAPSE)
        assertThat(outcome.reasons).containsExactly(
            ParticipationConfidenceEvaluator.ReasonCode.REGIME_OPPOSITE_TREND,
            ParticipationConfidenceEvaluator.ReasonCode.VOLATILITY_STRESSED,
            ParticipationConfidenceEvaluator.ReasonCode.PROTECTION_STATE_MISSING,
            ParticipationConfidenceEvaluator.ReasonCode.GIVEBACK_UNAVAILABLE,
        )
    }

    @Test
    fun `returns neutral-ish profile in range with moderate volatility and single protection flag`() {
        val outcome =
            ParticipationConfidenceEvaluator.evaluate(
                input(
                    positionAmt = -0.0002,
                    marketRegime = MarketRegime.RANGE,
                    volatilityPercent = 4.0,
                    latestPrice = 70450.0,
                    lifecycleState =
                        lifecycleState(
                            partialTpTaken = true,
                            stopMovedToProfitLock = false,
                            bestFavorablePrice = 69900.0,
                        ),
                ),
            )

        assertThat(outcome.band).isIn(
            ParticipationConfidenceEvaluator.Band.NEUTRAL,
            ParticipationConfidenceEvaluator.Band.WEAK,
        )
        assertThat(outcome.reasons).containsExactly(
            ParticipationConfidenceEvaluator.ReasonCode.REGIME_RANGE_NEUTRAL,
            ParticipationConfidenceEvaluator.ReasonCode.VOLATILITY_ELEVATED,
            ParticipationConfidenceEvaluator.ReasonCode.PROTECTION_SINGLE_PROGRESS_FLAG,
            ParticipationConfidenceEvaluator.ReasonCode.GIVEBACK_ELEVATED,
        )
    }

    @Test
    fun `treats runner protection as lifecycle progress`() {
        val outcome =
            ParticipationConfidenceEvaluator.evaluate(
                input(
                    positionAmt = 0.0002,
                    marketRegime = MarketRegime.TREND_UP,
                    volatilityPercent = 1.0,
                    latestPrice = 70250.0,
                    lifecycleState =
                        lifecycleState(
                            partialTpTaken = false,
                            runnerProtectionActivated = true,
                            stopMovedToProfitLock = true,
                            bestFavorablePrice = 70250.0,
                        ),
                ),
            )

        assertThat(outcome.band).isEqualTo(ParticipationConfidenceEvaluator.Band.STRONG)
        assertThat(outcome.reasons).contains(
            ParticipationConfidenceEvaluator.ReasonCode.PROTECTION_BOTH_PROGRESS_FLAGS,
        )
    }

    private fun input(
        positionAmt: Double,
        marketRegime: MarketRegime,
        volatilityPercent: Double,
        latestPrice: Double,
        lifecycleState: FuturesLifecycleState?,
        config: AppConfig = baseConfig(),
    ): ParticipationConfidenceEvaluator.Input =
        ParticipationConfidenceEvaluator.Input(
            positionAmt = positionAmt,
            marketRegime = marketRegime,
            indicators =
                MarketIndicators(
                    sma20 = 70000.0,
                    volatilityPercent = volatilityPercent,
                    recentHigh = 71000.0,
                    recentLow = 69000.0,
                ),
            latestPrice = latestPrice,
            lifecycleState = lifecycleState,
            config = config,
        )

    private fun lifecycleState(
        partialTpTaken: Boolean,
        runnerProtectionActivated: Boolean = false,
        stopMovedToProfitLock: Boolean,
        bestFavorablePrice: Double?,
    ): FuturesLifecycleState =
        FuturesLifecycleState(
            trackId = "track",
            symbol = "BTC-USD",
            side = "LONG",
            entryPrice = 70000.0,
            quantity = 0.0002,
            partialTpTaken = partialTpTaken,
            runnerProtectionActivated = runnerProtectionActivated,
            stopMovedToProfitLock = stopMovedToProfitLock,
            bestFavorablePrice = bestFavorablePrice,
            suggestedStopPrice = null,
            lastTpSlActionAt = null,
            openedAt = Instant.parse("2026-05-30T11:30:00Z"),
            updatedAt = Instant.parse("2026-05-30T11:59:00Z"),
        )

    private fun baseConfig(): AppConfig =
        AppConfig(
            symbol = "BTC-USD",
            interval = "15m",
            candleLimit = 100,
            volatilityThresholdPercent = 3.0,
            tradeAllocationPercent = 20.0,
            initialEurBalance = 1000.0,
            persistenceMode = "LOCAL",
        )
}
