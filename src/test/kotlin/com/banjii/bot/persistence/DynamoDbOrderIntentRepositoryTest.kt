package com.banjii.bot.persistence

import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest
import software.amazon.awssdk.services.dynamodb.model.PutItemResponse

/**
 * The attached stop has to survive the write and come back, because every failure downstream of it
 * is silent.
 *
 * A passive entry records the stop when it rests and reads it back on a later invocation to hand the
 * position guardian something to trail. If the field were written but not read — the easy mistake,
 * since the two mappings sit forty lines apart — the stop would always return null, the handoff
 * would always be refused, and the only symptom would be a log line saying the guardian was not
 * given a stop. Which is indistinguishable from the bug this was written to fix.
 */
class DynamoDbOrderIntentRepositoryTest {
    @Test
    fun `the attached stop survives a save and load`() {
        val client = CapturingClient()
        val repository = DynamoDbOrderIntentRepository(dynamoDbClient = client, tableName = TABLE)

        repository.save(intent(attachedStopPrice = 2020.00))
        val loaded = repository.findByIntentId(INTENT_ID)

        assertThat(client.saved).containsKey("attachedStopPrice")
        assertThat(loaded?.attachedStopPrice).isEqualTo(2020.00)
    }

    /** Every intent written before this field existed, and every market entry, has no stop. */
    @Test
    fun `an item without the field reads back as no stop rather than zero`() {
        val client = CapturingClient()
        val repository = DynamoDbOrderIntentRepository(dynamoDbClient = client, tableName = TABLE)

        repository.save(intent(attachedStopPrice = null))
        val loaded = repository.findByIntentId(INTENT_ID)

        assertThat(client.saved).doesNotContainKey("attachedStopPrice")
        assertThat(loaded?.attachedStopPrice).isNull()
    }

    /** A zero stop is a failed calculation, not a stop at zero; writing it would be a trap. */
    @Test
    fun `a non-positive stop is not written`() {
        val client = CapturingClient()

        DynamoDbOrderIntentRepository(dynamoDbClient = client, tableName = TABLE)
            .save(intent(attachedStopPrice = 0.0))

        assertThat(client.saved).doesNotContainKey("attachedStopPrice")
    }

    @Test
    fun `the resting fields survive alongside it`() {
        val client = CapturingClient()
        val repository = DynamoDbOrderIntentRepository(dynamoDbClient = client, tableName = TABLE)

        repository.save(intent(attachedStopPrice = 2020.00))
        val loaded = repository.findByIntentId(INTENT_ID)

        assertThat(loaded?.venueOrderId).isEqualTo(ORDER_ID)
        assertThat(loaded?.restingExpiresAt).isEqualTo("2025-01-01T00:30:00Z")
        assertThat(loaded?.status).isEqualTo(OrderIntentStatus.RESTING)
    }

    /** Writes the item to memory and serves it straight back, so the two mappings meet. */
    private class CapturingClient : DynamoDbClient {
        var saved: Map<String, AttributeValue> = emptyMap()
            private set

        override fun putItem(request: PutItemRequest): PutItemResponse {
            saved = request.item()
            return PutItemResponse.builder().build()
        }

        override fun getItem(request: GetItemRequest): GetItemResponse = GetItemResponse.builder().item(saved).build()

        override fun serviceName(): String = "dynamodb"

        override fun close() = Unit
    }

    private fun intent(attachedStopPrice: Double?) =
        OrderIntent(
            intentId = INTENT_ID,
            sourceDecisionTimestamp = "2025-01-01T00:00:00Z",
            symbol = "ETHEUR",
            strategyVersion = "C02",
            experimentName = "eth-perp-readiness-v1",
            executionMode = ExecutionMode.FUTURES_LIVE,
            side = OrderSide.SELL,
            estimatedPrice = 1999.00,
            requestedTradeAllocationPercent = 20.0,
            estimatedNotionalEur = 1000.0,
            estimatedQuantityBtc = 0.5000,
            riskApproved = true,
            strategyReason = "test",
            riskReason = "test",
            status = OrderIntentStatus.RESTING,
            statusReason = "test",
            createdAt = "2025-01-01T00:00:00Z",
            updatedAt = "2025-01-01T00:00:00Z",
            venueOrderId = ORDER_ID,
            restingExpiresAt = "2025-01-01T00:30:00Z",
            attachedStopPrice = attachedStopPrice,
        )

    private companion object {
        const val TABLE = "paper-bot-order-intents"
        const val INTENT_ID = "ETHEUR#2025-01-01T00:00:00Z#SELL"
        const val ORDER_ID = "00000000-0000-4000-8000-000000000001"
    }
}
