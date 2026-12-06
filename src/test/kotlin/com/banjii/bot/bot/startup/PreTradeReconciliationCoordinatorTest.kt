package com.banjii.bot.bot.startup

import com.banjii.bot.config.AppConfig
import com.banjii.bot.execution.futures.FuturesLiveExecutionService
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.ReconciliationBaseline
import com.banjii.bot.persistence.ReconciliationBaselineRepository
import com.banjii.bot.portfolio.PaperTradeResult
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PreTradeReconciliationCoordinatorTest {
    @Test
    fun `refreshes baseline and passes on retry`() {
        val baselineRepo = InMemoryBaselineRepo()
        baselineRepo.save(
            ReconciliationBaseline(
                executionMode = ExecutionMode.FUTURES_LIVE,
                symbol = "BTC-PERP-INTX",
                eurBalance = 398.56,
                btcBalance = 0.0,
                capturedAt = java.time.Instant.parse("2026-06-01T00:00:00Z"),
            ),
        )
        val futuresService =
            FakeFuturesService(
                snapshot =
                    FuturesLiveExecutionService.AccountSnapshot(
                        totalWalletBalance = 399.0557,
                        availableBalance = 326.43,
                        positions =
                            listOf(
                                FuturesLiveExecutionService.PositionSnapshot(
                                    symbol = "BTC-PERP-INTX",
                                    positionAmt = -0.0011,
                                    entryPrice = 73248.0,
                                    unrealizedPnl = 0.0,
                                    leverage = 1,
                                ),
                            ),
                    ),
            )

        PreTradeReconciliationCoordinator.run(
            request =
                PreTradeReconciliationCoordinator.Request(
                    executionMode = ExecutionMode.FUTURES_LIVE,
                    executionConfig = baseConfig().executionConfig().copy(tradingEnabled = true, killSwitchEnabled = false),
                    config =
                        baseConfig().copy(
                            executionMode = "FUTURES_LIVE",
                            tradingEnabled = true,
                            killSwitchEnabled = false,
                            futuresLiveProvider = "COINBASE_PERP_INTX",
                            futuresProductId = "BTC-PERP-INTX",
                            coinbaseFuturesReconciliationRequired = true,
                            coinbaseFuturesMaxEurDrift = 5.0,
                            coinbaseFuturesMaxBtcDrift = 0.0001,
                        ),
                    symbolConfig = baseConfig().symbolConfig(),
                    orderIntentRepository = EmptyOrderIntentRepo(),
                    reconciliationBaselineRepository = baselineRepo,
                    futuresLiveExecutionService = futuresService,
                ),
        )

        val refreshed = baselineRepo.load(ExecutionMode.FUTURES_LIVE, "BTC-PERP-INTX")
        assertThat(refreshed).isNotNull
        assertThat(refreshed!!.btcBalance).isEqualTo(-0.0011)
        assertThat(refreshed.eurBalance).isEqualTo(399.0557)
    }

    private class EmptyOrderIntentRepo : OrderIntentRepository {
        override fun save(intent: OrderIntent) = Unit

        override fun findByIntentId(intentId: String): OrderIntent? = null

        override fun findAll(symbol: String): List<OrderIntent> = emptyList()
    }

    private class InMemoryBaselineRepo : ReconciliationBaselineRepository {
        private val store = mutableMapOf<Pair<ExecutionMode, String>, ReconciliationBaseline>()

        override fun load(
            executionMode: ExecutionMode,
            symbol: String,
        ): ReconciliationBaseline? = store[executionMode to symbol]

        override fun save(baseline: ReconciliationBaseline) {
            store[baseline.executionMode to baseline.symbol] = baseline
        }
    }

    private class FakeFuturesService(
        private val snapshot: FuturesLiveExecutionService.AccountSnapshot,
    ) : FuturesLiveExecutionService {
        override fun fetchAccountSnapshot(): FuturesLiveExecutionService.AccountSnapshot = snapshot

        override fun applySignal(request: FuturesLiveExecutionService.Request): PaperTradeResult = error("not needed")
    }

    private fun baseConfig() =
        AppConfig(
            symbol = "BTCEUR",
            interval = "1m",
            candleLimit = 200,
            volatilityThresholdPercent = 2.0,
            tradeAllocationPercent = 5.0,
            initialEurBalance = 400.0,
        )
}
