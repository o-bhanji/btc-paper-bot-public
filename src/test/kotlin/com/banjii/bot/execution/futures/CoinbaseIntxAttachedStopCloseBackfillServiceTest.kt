package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseHistoricalOrderSummary
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.RealExecutionCostRecord
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.persistence.RealExecutionCostRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class CoinbaseIntxAttachedStopCloseBackfillServiceTest {
    private val openedAt = Instant.parse("2026-07-21T23:36:54Z")
    private val now = Instant.parse("2026-07-22T00:21:34Z")

    @Test
    fun `backfills matching opposite-side filled order for flat short position`() {
        val repository = InMemoryRealExecutionCostRepository()
        var capturedIntent: OrderIntent? = null
        var capturedStage: FuturesExecutionIntent? = null
        var capturedOrderId: String? = null
        val service =
            CoinbaseIntxAttachedStopCloseBackfillService(
                productId = "ETH-PERP-INTX",
                capture = { intent, stage, orderId ->
                    capturedIntent = intent
                    capturedStage = stage
                    capturedOrderId = orderId
                    CoinbaseIntxRealExecutionCostCaptureService.CaptureOutcome.CAPTURED
                },
                realExecutionCostRepository = repository,
                filledOrdersProvider = {
                    listOf(
                        filledOrder(orderId = "entry-order", side = "SELL", createdTime = "2026-07-21T23:36:55Z"),
                        filledOrder(
                            orderId = "close-order",
                            side = "BUY",
                            createdTime = "2026-07-21T23:36:55Z",
                            lastFillTime = "2026-07-22T00:21:10Z",
                        ),
                    )
                },
            )

        val captured = service.backfillFlatClose(state = shortState(), now = now)

        assertThat(captured).isTrue()
        assertThat(capturedOrderId).isEqualTo("close-order")
        assertThat(capturedStage).isEqualTo(FuturesExecutionIntent.STOP_UPDATE)
        assertThat(capturedIntent?.side?.name).isEqualTo("BUY")
        assertThat(capturedIntent?.strategyReason).contains("attached stop close backfill")
        assertThat(capturedIntent?.estimatedPrice).isEqualTo(1940.51)
    }

    @Test
    fun `does not backfill when filled order quantity does not match state`() {
        val repository = InMemoryRealExecutionCostRepository()
        var captureCalled = false
        val service =
            CoinbaseIntxAttachedStopCloseBackfillService(
                productId = "ETH-PERP-INTX",
                capture = { _, _, _ ->
                    captureCalled = true
                    CoinbaseIntxRealExecutionCostCaptureService.CaptureOutcome.CAPTURED
                },
                realExecutionCostRepository = repository,
                filledOrdersProvider = {
                    listOf(
                        filledOrder(
                            orderId = "wrong-size-close",
                            side = "BUY",
                            filledSize = "0.0500",
                            createdTime = "2026-07-22T00:21:10Z",
                        ),
                    )
                },
            )

        val captured = service.backfillFlatClose(state = shortState(), now = now)

        assertThat(captured).isFalse()
        assertThat(captureCalled).isFalse()
    }

    private fun shortState(): PositionGuardianState =
        PositionGuardianState(
            guardianId = "guardian-eth",
            trackId = "ETHEUR#FUTURES_LIVE",
            symbol = "ETHEUR",
            side = "SHORT",
            entryPrice = 1922.57,
            quantity = 0.103,
            openedAt = openedAt,
            sourceOrderId = "entry-order",
            currentStopPrice = 1940.51,
            lastSubmittedStopPrice = 1940.51,
            updatedAt = openedAt,
        )

    private fun filledOrder(
        orderId: String,
        side: String,
        filledSize: String = "0.103",
        createdTime: String,
        lastFillTime: String? = createdTime,
    ): CoinbaseHistoricalOrderSummary =
        CoinbaseHistoricalOrderSummary(
            orderId = orderId,
            productId = "ETH-PERP-INTX",
            side = side,
            status = "FILLED",
            createdTime = createdTime,
            lastFillTime = lastFillTime,
            filledSize = filledSize,
            averageFilledPrice = "1940.51",
            orderType = "BRACKET",
        )

    private class InMemoryRealExecutionCostRepository : RealExecutionCostRepository {
        private val records = mutableListOf<RealExecutionCostRecord>()

        override fun save(record: RealExecutionCostRecord) {
            records += record
        }

        override fun findByOrderId(orderId: String): RealExecutionCostRecord? {
            return records.lastOrNull { it.orderId == orderId }
        }

        override fun findByIntentId(intentId: String): RealExecutionCostRecord? {
            return records.lastOrNull { it.intentId == intentId }
        }
    }
}
