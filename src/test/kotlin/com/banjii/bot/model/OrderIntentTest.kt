package com.banjii.bot.model

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class OrderIntentTest {
    @Test
    fun `paper buy intent is skipped and estimated from eur balance`() {
        val intent =
            OrderIntent.fromApprovedDecision(
                decision =
                    decision(
                        signal = TradeSignal.WOULD_BUY,
                        eurBalance = 500.0,
                        btcBalance = 0.01,
                        latestPrice = 68_000.0,
                        allocationPercent = 20.0,
                    ),
                executionMode = ExecutionMode.PAPER,
            )

        requireNotNull(intent)
        assertThat(intent.side).isEqualTo(OrderSide.BUY)
        assertThat(intent.executionMode).isEqualTo(ExecutionMode.PAPER)
        assertThat(intent.status).isEqualTo(OrderIntentStatus.SKIPPED)
        assertThat(intent.statusReason).isEqualTo("Paper mode only")
        assertThat(intent.estimatedNotionalEur).isEqualTo(100.0)
        assertThat(intent.estimatedQuantityBtc).isEqualTo(100.0 / 68_000.0)
    }

    @Test
    fun `sell intent is estimated from btc position value`() {
        val intent =
            OrderIntent.fromApprovedDecision(
                decision =
                    decision(
                        signal = TradeSignal.WOULD_SELL,
                        eurBalance = 500.0,
                        btcBalance = 0.02,
                        latestPrice = 70_000.0,
                        allocationPercent = 25.0,
                    ),
                executionMode = ExecutionMode.DRY_RUN,
            )

        requireNotNull(intent)
        assertThat(intent.side).isEqualTo(OrderSide.SELL)
        assertThat(intent.status).isEqualTo(OrderIntentStatus.CREATED)
        assertThat(intent.statusReason).isEqualTo("Ready for dry-run execution")
        assertThat(intent.estimatedNotionalEur).isEqualTo(350.0)
        assertThat(intent.estimatedQuantityBtc).isEqualTo(0.005)
    }

    @Test
    fun `rejected trade decision does not create intent`() {
        val intent =
            OrderIntent.fromApprovedDecision(
                decision =
                    decision(
                        signal = TradeSignal.WOULD_BUY,
                        riskApproved = false,
                    ),
                executionMode = ExecutionMode.PAPER,
            )

        assertThat(intent).isNull()
    }

    @Test
    fun `hold decision does not create intent`() {
        val intent =
            OrderIntent.fromApprovedDecision(
                decision = decision(signal = TradeSignal.HOLD),
                executionMode = ExecutionMode.PAPER,
            )

        assertThat(intent).isNull()
    }

    private fun decision(
        signal: TradeSignal,
        riskApproved: Boolean = true,
        eurBalance: Double = 500.0,
        btcBalance: Double = 0.01,
        latestPrice: Double = 68_000.0,
        allocationPercent: Double = 20.0,
    ): DecisionRecord =
        DecisionRecord(
            timestamp = "2026-05-09T12:00:00Z",
            symbol = "BTCEUR",
            latestPrice = latestPrice,
            sma20 = latestPrice,
            volatilityPercent = 1.0,
            recentHigh = latestPrice,
            recentLow = latestPrice,
            marketRegime = MarketRegime.RANGE.name,
            tradeSignal = signal.name,
            strategyVersion = "C02",
            experimentName = "trend-campaign-c02",
            strategyReason = "test strategy reason",
            riskApproved = riskApproved,
            riskReason = "test risk reason",
            eurBalance = eurBalance,
            btcBalance = btcBalance,
            portfolioValue = eurBalance + (btcBalance * latestPrice),
            btcExposurePercent = 50.0,
            pnl = 0.0,
            effectiveTradeAllocationPercent = allocationPercent,
        )
}
