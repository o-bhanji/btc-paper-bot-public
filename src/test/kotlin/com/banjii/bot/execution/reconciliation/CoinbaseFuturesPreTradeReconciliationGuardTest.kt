package com.banjii.bot.execution.reconciliation

import com.banjii.bot.execution.futures.FuturesLiveExecutionService
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import com.banjii.bot.persistence.OrderIntentRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class CoinbaseFuturesPreTradeReconciliationGuardTest {
    @Test
    fun `fails when expected baseline is missing`() {
        val guard =
            CoinbaseFuturesPreTradeReconciliationGuard(
                orderIntentRepository = InMemoryOrderIntentRepositoryForCoinbaseGuard(emptyList()),
                futuresExecutionService =
                    FakeCoinbaseFuturesExecutionService(
                        totalWalletBalance = 100.0,
                        availableBalance = 100.0,
                        positionAmt = 0.5,
                    ),
                initialEurBalance = null,
                initialBtcBalance = null,
            )

        val outcome = guard.check("BTC-USD")

        assertThat(outcome.passed).isFalse()
    }

    @Test
    fun `passes when snapshot matches expected baseline`() {
        val guard =
            CoinbaseFuturesPreTradeReconciliationGuard(
                orderIntentRepository = InMemoryOrderIntentRepositoryForCoinbaseGuard(emptyList()),
                futuresExecutionService =
                    FakeCoinbaseFuturesExecutionService(
                        totalWalletBalance = 250.0,
                        availableBalance = 250.0,
                        positionAmt = 0.01,
                    ),
                initialEurBalance = 250.0,
                initialBtcBalance = 0.01,
                baselineCapturedAt = Instant.parse("2026-05-10T20:48:59.373894Z"),
            )

        val outcome = guard.check("BTC-USD")

        assertThat(outcome.passed).isTrue()
    }

    @Test
    fun `fails when replayed expected balances drift beyond thresholds`() {
        val intents =
            listOf(
                intent(
                    side = OrderSide.BUY,
                    estimatedNotionalEur = 25.0,
                    estimatedQuantityBtc = 0.0004,
                    updatedAt = "2026-05-10T21:00:00Z",
                ),
            )
        val guard =
            CoinbaseFuturesPreTradeReconciliationGuard(
                orderIntentRepository = InMemoryOrderIntentRepositoryForCoinbaseGuard(intents),
                futuresExecutionService =
                    FakeCoinbaseFuturesExecutionService(
                        totalWalletBalance = 250.0,
                        availableBalance = 250.0,
                        positionAmt = 0.01,
                    ),
                initialEurBalance = 250.0,
                initialBtcBalance = 0.01,
                baselineCapturedAt = Instant.parse("2026-05-10T20:48:59.373894Z"),
            )

        val outcome = guard.check("BTC-USD")

        assertThat(outcome.passed).isFalse()
        assertThat(outcome.reason).contains("drift exceeded threshold")
    }

    @Test
    fun `uses total wallet balance for quote reconciliation`() {
        val guard =
            CoinbaseFuturesPreTradeReconciliationGuard(
                orderIntentRepository = InMemoryOrderIntentRepositoryForCoinbaseGuard(emptyList()),
                futuresExecutionService =
                    FakeCoinbaseFuturesExecutionService(
                        totalWalletBalance = 398.93,
                        availableBalance = 384.21,
                        positionAmt = 0.0,
                    ),
                initialEurBalance = 398.93,
                initialBtcBalance = 0.0,
                baselineCapturedAt = Instant.parse("2026-05-10T20:48:59.373894Z"),
            )

        val outcome = guard.check("BTC-USD")

        assertThat(outcome.passed).isTrue()
    }

    @Test
    fun `labels eth base exposure in drift diagnostics`() {
        val guard =
            CoinbaseFuturesPreTradeReconciliationGuard(
                orderIntentRepository = InMemoryOrderIntentRepositoryForCoinbaseGuard(emptyList()),
                futuresExecutionService =
                    FakeCoinbaseFuturesExecutionService(
                        symbol = "ETH-PERP-INTX",
                        totalWalletBalance = 250.0,
                        availableBalance = 250.0,
                        positionAmt = 0.5,
                    ),
                initialEurBalance = 250.0,
                initialBtcBalance = 0.0,
                baselineCapturedAt = Instant.parse("2026-05-10T20:48:59.373894Z"),
            )

        val outcome = guard.check("ETH-PERP-INTX")

        assertThat(outcome.passed).isFalse()
        assertThat(outcome.reason).contains("expectedETH=0.0")
        assertThat(outcome.reason).contains("actualETH=0.5")
    }

    private fun intent(
        side: OrderSide,
        estimatedNotionalEur: Double,
        estimatedQuantityBtc: Double,
        updatedAt: String,
    ): OrderIntent =
        OrderIntent(
            intentId = "intent-$updatedAt-$side",
            sourceDecisionTimestamp = updatedAt,
            symbol = "BTC-USD",
            strategyVersion = "FUTURES_LIVE",
            experimentName = null,
            executionMode = ExecutionMode.FUTURES_LIVE,
            side = side,
            estimatedPrice = 68000.0,
            requestedTradeAllocationPercent = 5.0,
            estimatedNotionalEur = estimatedNotionalEur,
            estimatedQuantityBtc = estimatedQuantityBtc,
            riskApproved = true,
            strategyReason = "test",
            riskReason = "test",
            status = OrderIntentStatus.FILLED,
            statusReason = "filled",
            createdAt = updatedAt,
            updatedAt = updatedAt,
        )
}

private class FakeCoinbaseFuturesExecutionService(
    private val symbol: String = "BTC-USD",
    private val totalWalletBalance: Double,
    private val availableBalance: Double,
    private val positionAmt: Double,
) : FuturesLiveExecutionService {
    override fun fetchAccountSnapshot(): FuturesLiveExecutionService.AccountSnapshot =
        FuturesLiveExecutionService.AccountSnapshot(
            totalWalletBalance = totalWalletBalance,
            availableBalance = availableBalance,
            positions =
                listOf(
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = symbol,
                        positionAmt = positionAmt,
                        entryPrice = 68000.0,
                        unrealizedPnl = 0.0,
                        leverage = 2,
                    ),
                ),
        )

    override fun applySignal(request: FuturesLiveExecutionService.Request) = error("Not needed in this test")
}

private class InMemoryOrderIntentRepositoryForCoinbaseGuard(
    private val intents: List<OrderIntent>,
) : OrderIntentRepository {
    override fun save(intent: OrderIntent) = Unit

    override fun findByIntentId(intentId: String): OrderIntent? = intents.firstOrNull { it.intentId == intentId }

    override fun findAll(symbol: String): List<OrderIntent> = intents.filter { it.symbol == symbol }
}
