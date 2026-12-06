package com.banjii.bot.bot.track

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.OrderIntentRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class TrackRecordSelectorsTest {
    @Test
    fun `cooldown records are scoped to symbol in dry run mode`() {
        val btcDecision = decisionRecord(symbol = "BTCEUR")
        val ethDecision = decisionRecord(symbol = "ETHEUR")

        val records =
            TrackRecordSelectors.cooldownRecords(
                records = listOf(ethDecision, btcDecision),
                executionMode = ExecutionMode.DRY_RUN,
                symbol = "BTCEUR",
                orderIntentRepository = InMemoryOrderIntentRepository(),
            )

        assertThat(records).containsExactly(btcDecision)
    }

    @Test
    fun `live cooldown records ignore matching timestamps from other symbols`() {
        val timestamp = "2026-06-27T10:15:30Z"
        val btcDecision = decisionRecord(symbol = "BTCEUR", timestamp = timestamp)
        val ethDecision = decisionRecord(symbol = "ETHEUR", timestamp = timestamp)
        val repository =
            InMemoryOrderIntentRepository(
                orderIntent(
                    symbol = "BTCEUR",
                    sourceDecisionTimestamp = timestamp,
                    status = OrderIntentStatus.FILLED,
                ),
            )

        val records =
            TrackRecordSelectors.cooldownRecords(
                records = listOf(ethDecision, btcDecision),
                executionMode = ExecutionMode.FUTURES_LIVE,
                symbol = "BTCEUR",
                orderIntentRepository = repository,
            )

        assertThat(records).containsExactly(btcDecision)
    }

    private fun decisionRecord(
        symbol: String,
        timestamp: String = "2026-06-27T10:15:30Z",
    ) = DecisionRecord(
        timestamp = timestamp,
        symbol = symbol,
        latestPrice = 77_000.0,
        sma20 = 76_900.0,
        volatilityPercent = 1.0,
        recentHigh = 77_500.0,
        recentLow = 76_500.0,
        marketRegime = MarketRegime.RANGE.name,
        tradeSignal = TradeSignal.WOULD_BUY.name,
        strategyVersion = "C02",
        experimentName = "exp",
        executionMode = ExecutionMode.FUTURES_LIVE.name,
        decisionSource = "STRATEGY",
        strategyReason = "test",
        riskApproved = true,
        riskReason = "approved",
        eurBalance = 1_000.0,
        btcBalance = 0.0,
        portfolioValue = 1_000.0,
        pnl = 0.0,
    )

    private fun orderIntent(
        symbol: String,
        sourceDecisionTimestamp: String,
        status: OrderIntentStatus,
    ) = OrderIntent(
        intentId = "$symbol#$sourceDecisionTimestamp#BUY",
        sourceDecisionTimestamp = sourceDecisionTimestamp,
        symbol = symbol,
        strategyVersion = "C02",
        experimentName = "exp",
        executionMode = ExecutionMode.FUTURES_LIVE,
        side = OrderSide.BUY,
        estimatedPrice = 77_000.0,
        requestedTradeAllocationPercent = 20.0,
        estimatedNotionalEur = 200.0,
        estimatedQuantityBtc = 0.0026,
        riskApproved = true,
        strategyReason = "test",
        riskReason = "approved",
        status = status,
        statusReason = "test",
        createdAt = sourceDecisionTimestamp,
        updatedAt = sourceDecisionTimestamp,
    )

    private class InMemoryOrderIntentRepository(
        private vararg val intents: OrderIntent,
    ) : OrderIntentRepository {
        override fun save(intent: OrderIntent) = Unit

        override fun findByIntentId(intentId: String): OrderIntent? {
            return intents.firstOrNull { it.intentId == intentId }
        }

        override fun findAll(symbol: String): List<OrderIntent> {
            return intents.filter { it.symbol == symbol }
        }
    }
}
