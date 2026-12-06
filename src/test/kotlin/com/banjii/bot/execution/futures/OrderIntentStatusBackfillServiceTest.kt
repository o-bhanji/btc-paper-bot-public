package com.banjii.bot.execution.futures

import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import com.banjii.bot.model.RealExecutionCostRecord
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.RealExecutionCostRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class OrderIntentStatusBackfillServiceTest {
    @Test
    fun `run updates non-terminal intent to filled when matched cost has full qty`() {
        val intents = InMemoryOrderIntentRepository()
        val costs = InMemoryRealExecutionCostRepository()
        val intent = sampleIntent(intentId = "i-1", estimatedQuantityBtc = 0.01, status = OrderIntentStatus.SUBMITTED)
        intents.save(intent)
        costs.save(sampleCost(intentId = "i-1", filledQuantity = 0.01))

        val report = OrderIntentStatusBackfillService(intents, costs).run(symbol = "BTCEUR", dryRun = false)

        assertThat(report.updated).isEqualTo(1)
        assertThat(intents.findByIntentId("i-1")?.status).isEqualTo(OrderIntentStatus.FILLED)
    }

    @Test
    fun `run in dry-run mode does not persist status changes`() {
        val intents = InMemoryOrderIntentRepository()
        val costs = InMemoryRealExecutionCostRepository()
        val intent = sampleIntent(intentId = "i-2", estimatedQuantityBtc = 0.02, status = OrderIntentStatus.SUBMITTED)
        intents.save(intent)
        costs.save(sampleCost(intentId = "i-2", filledQuantity = 0.01))

        val report = OrderIntentStatusBackfillService(intents, costs).run(symbol = "BTCEUR", dryRun = true)

        assertThat(report.updated).isEqualTo(1)
        assertThat(intents.findByIntentId("i-2")?.status).isEqualTo(OrderIntentStatus.SUBMITTED)
    }

    private fun sampleIntent(
        intentId: String,
        estimatedQuantityBtc: Double,
        status: OrderIntentStatus,
    ): OrderIntent =
        OrderIntent(
            intentId = intentId,
            sourceDecisionTimestamp = "2026-05-31T00:00:00Z",
            symbol = "BTCEUR",
            strategyVersion = "C02",
            experimentName = null,
            executionMode = ExecutionMode.FUTURES_LIVE,
            side = OrderSide.BUY,
            estimatedPrice = 70000.0,
            requestedTradeAllocationPercent = 10.0,
            estimatedNotionalEur = 700.0,
            estimatedQuantityBtc = estimatedQuantityBtc,
            riskApproved = true,
            strategyReason = "ok",
            riskReason = "ok",
            status = status,
            statusReason = "before",
            createdAt = "2026-05-31T00:00:00Z",
            updatedAt = "2026-05-31T00:00:00Z",
        )

    private fun sampleCost(
        intentId: String,
        filledQuantity: Double,
    ): RealExecutionCostRecord =
        RealExecutionCostRecord(
            recordId = "r-$intentId",
            intentId = intentId,
            orderId = "o-$intentId",
            symbol = "BTCEUR",
            executionMode = ExecutionMode.FUTURES_LIVE,
            lifecycleStage = "NORMAL_ENTRY",
            side = OrderSide.BUY,
            referencePrice = 70000.0,
            averageFillPrice = 70100.0,
            filledQuantity = filledQuantity,
            feeAmount = 0.1,
            feeCurrency = "USD",
            slippageBps = 1.0,
            effectiveFeePercent = 0.01,
            allInCostPercent = 0.02,
            capturedAt = "2026-05-31T00:05:00Z",
            sourceDecisionTimestamp = "2026-05-31T00:00:00Z",
        )

    private class InMemoryOrderIntentRepository : OrderIntentRepository {
        private val intents = linkedMapOf<String, OrderIntent>()

        override fun save(intent: OrderIntent) {
            intents[intent.intentId] = intent
        }

        override fun findByIntentId(intentId: String): OrderIntent? = intents[intentId]

        override fun findAll(symbol: String): List<OrderIntent> = intents.values.filter { it.symbol == symbol }
    }

    private class InMemoryRealExecutionCostRepository : RealExecutionCostRepository {
        private val records = mutableListOf<RealExecutionCostRecord>()

        override fun save(record: RealExecutionCostRecord) {
            records += record
        }

        override fun findByOrderId(orderId: String): RealExecutionCostRecord? = records.lastOrNull { it.orderId == orderId }

        override fun findByIntentId(intentId: String): RealExecutionCostRecord? = records.lastOrNull { it.intentId == intentId }
    }
}
