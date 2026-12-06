package com.banjii.bot.risk

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.FuturesOverlayExitReason
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class TradeFailureMemoryEvaluatorTest {
    @Test
    fun `trend down regime invalidation close becomes failed long thesis`() {
        val memory =
            TradeFailureMemoryEvaluator.classify(
                lifecycleClose(
                    timestamp = "2026-06-18T10:00:00Z",
                    marketRegime = MarketRegime.TREND_DOWN,
                ),
            )

        assertThat(memory?.type).isEqualTo(TradeFailureType.FAILED_LONG_THESIS)
        assertThat(memory?.closedAt).isEqualTo(Instant.parse("2026-06-18T10:00:00Z"))
        assertThat(memory?.exitRegime).isEqualTo(MarketRegime.TREND_DOWN)
        assertThat(memory?.exitReason).isEqualTo(FuturesOverlayExitReason.REGIME_INVALIDATION.name)
    }

    @Test
    fun `trend up regime invalidation close becomes failed short thesis`() {
        val memory =
            TradeFailureMemoryEvaluator.classify(
                lifecycleClose(
                    timestamp = "2026-06-18T10:00:00Z",
                    marketRegime = MarketRegime.TREND_UP,
                ),
            )

        assertThat(memory?.type).isEqualTo(TradeFailureType.FAILED_SHORT_THESIS)
        assertThat(memory?.closedAt).isEqualTo(Instant.parse("2026-06-18T10:00:00Z"))
        assertThat(memory?.exitRegime).isEqualTo(MarketRegime.TREND_UP)
    }

    @Test
    fun `close without executed quantity does not create memory`() {
        val memory =
            TradeFailureMemoryEvaluator.classify(
                lifecycleClose(
                    marketRegime = MarketRegime.TREND_DOWN,
                    executedQty = 0.0,
                ),
            )

        assertThat(memory).isNull()
    }

    @Test
    fun `non regime invalidation close does not create memory`() {
        val memory =
            TradeFailureMemoryEvaluator.classify(
                lifecycleClose(
                    marketRegime = MarketRegime.TREND_DOWN,
                    exitReason = FuturesOverlayExitReason.MAX_LOSS_CAP,
                ),
            )

        assertThat(memory).isNull()
    }

    @Test
    fun `range regime invalidation close does not create v1 memory`() {
        val memory =
            TradeFailureMemoryEvaluator.classify(
                lifecycleClose(
                    marketRegime = MarketRegime.RANGE,
                ),
            )

        assertThat(memory).isNull()
    }

    @Test
    fun `latest returns most recent classified memory`() {
        val memory =
            TradeFailureMemoryEvaluator.latest(
                listOf(
                    lifecycleClose(
                        timestamp = "2026-06-18T10:00:00Z",
                        marketRegime = MarketRegime.TREND_DOWN,
                    ),
                    lifecycleClose(
                        timestamp = "2026-06-18T10:05:00Z",
                        marketRegime = MarketRegime.TREND_UP,
                    ),
                ),
            )

        assertThat(memory?.type).isEqualTo(TradeFailureType.FAILED_SHORT_THESIS)
        assertThat(memory?.closedAt).isEqualTo(Instant.parse("2026-06-18T10:05:00Z"))
    }

    private fun lifecycleClose(
        timestamp: String = "2026-06-18T10:00:00Z",
        marketRegime: MarketRegime,
        exitReason: FuturesOverlayExitReason = FuturesOverlayExitReason.REGIME_INVALIDATION,
        executedQty: Double = 0.0031,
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
            tradeSignal = TradeSignal.HOLD.name,
            futuresLifecycleExitReason = exitReason.name,
            futuresLifecycleCloseExecutedQty = executedQty,
            riskApproved = false,
            riskReason = "No trade signal generated",
            eurBalance = 1000.0,
            btcBalance = 0.0,
            portfolioValue = 1000.0,
            pnl = 0.0,
        )
}
