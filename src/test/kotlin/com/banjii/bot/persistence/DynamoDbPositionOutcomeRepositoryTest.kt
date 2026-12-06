package com.banjii.bot.persistence

import com.banjii.bot.model.PositionOutcome
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest
import software.amazon.awssdk.services.dynamodb.model.PutItemResponse
import software.amazon.awssdk.services.dynamodb.model.ScanRequest
import software.amazon.awssdk.services.dynamodb.model.ScanResponse

/**
 * The first observation is the only good one.
 *
 * The guardian keeps evaluating a position after it has gone flat, and every later tick holds a
 * poorer version of the truth — the peak recomputed against a closed position, the stop possibly
 * cleared. An unconditional write would let the last, worst observation overwrite the first, and the
 * degradation would be invisible: the row would still be there, still look plausible, and quietly
 * understate every giveback.
 */
class DynamoDbPositionOutcomeRepositoryTest {
    @Test
    fun `a first write is stored with its peak and stop`() {
        val client = FakeDynamo()

        DynamoDbPositionOutcomeRepository(dynamoDbClient = client, tableName = TABLE).save(outcome())

        assertThat(client.puts).hasSize(1)
        val item = client.puts.single()
        assertThat(item["bestFavorablePrice"]?.n()?.toDouble()).isEqualTo(1870.0)
        assertThat(item["finalStopPrice"]?.n()?.toDouble()).isEqualTo(1885.37)
        assertThat(item["stopUpdateCount"]?.n()?.toDouble()).isEqualTo(3.0)
    }

    @Test
    fun `the write is conditional, so a later observation cannot replace it`() {
        val client = FakeDynamo()

        DynamoDbPositionOutcomeRepository(dynamoDbClient = client, tableName = TABLE).save(outcome())

        assertThat(client.conditions.single()).isEqualTo("attribute_not_exists(outcomeId)")
    }

    /** Rejection is the mechanism working — it happens on every tick after the first. */
    @Test
    fun `a rejected overwrite is swallowed rather than thrown`() {
        val client = FakeDynamo(rejectPuts = true)

        DynamoDbPositionOutcomeRepository(dynamoDbClient = client, tableName = TABLE).save(outcome())
    }

    /** An absent price is unknown; stored as zero it would read back as a real, wrong value. */
    @Test
    fun `unknown prices are omitted rather than written as zero`() {
        val client = FakeDynamo()

        DynamoDbPositionOutcomeRepository(dynamoDbClient = client, tableName = TABLE)
            .save(outcome(bestFavorablePrice = null, finalStopPrice = 0.0))

        val item = client.puts.single()
        assertThat(item).doesNotContainKey("bestFavorablePrice")
        assertThat(item).doesNotContainKey("finalStopPrice")
    }

    /** A mixed dataset must never read as one; the weaker rows stay labelled. */
    @Test
    fun `the source survives the round trip and defaults to the guardian`() {
        val client = FakeDynamo()
        val repository = DynamoDbPositionOutcomeRepository(dynamoDbClient = client, tableName = TABLE)

        repository.save(outcome().copy(source = PositionOutcome.SOURCE_LOG_BACKFILL))

        assertThat(repository.findAll().single().source).isEqualTo(PositionOutcome.SOURCE_LOG_BACKFILL)
        assertThat(outcome().source).isEqualTo(PositionOutcome.SOURCE_GUARDIAN)
    }

    @Test
    fun `rows come back oldest first, and an omitted price stays null`() {
        val client = FakeDynamo()
        val repository = DynamoDbPositionOutcomeRepository(dynamoDbClient = client, tableName = TABLE)
        repository.save(outcome(outcomeId = "b", closedAt = "2026-08-12T10:00:00Z", bestFavorablePrice = null))
        repository.save(outcome(outcomeId = "a", closedAt = "2026-08-11T10:00:00Z"))

        val loaded = repository.findAll()

        assertThat(loaded.map { it.outcomeId }).containsExactly("a", "b")
        assertThat(loaded.first { it.outcomeId == "b" }.bestFavorablePrice).isNull()
        assertThat(loaded.first { it.outcomeId == "a" }.bestFavorablePrice).isEqualTo(1870.0)
    }

    private class FakeDynamo(private val rejectPuts: Boolean = false) : DynamoDbClient {
        val puts = mutableListOf<Map<String, AttributeValue>>()
        val conditions = mutableListOf<String>()

        override fun putItem(request: PutItemRequest): PutItemResponse {
            if (rejectPuts) throw ConditionalCheckFailedException.builder().message("exists").build()
            puts += request.item()
            request.conditionExpression()?.let { conditions += it }
            return PutItemResponse.builder().build()
        }

        override fun scan(request: ScanRequest): ScanResponse = ScanResponse.builder().items(puts).build()

        override fun serviceName(): String = "dynamodb"

        override fun close() = Unit
    }

    private fun outcome(
        outcomeId: String = "ETHEUR#FUTURES_LIVE#ETHEUR#order-1",
        closedAt: String = "2026-08-12T00:24:33Z",
        bestFavorablePrice: Double? = 1870.0,
        finalStopPrice: Double? = 1885.37,
    ) = PositionOutcome(
        outcomeId = outcomeId,
        trackId = "ETHEUR#FUTURES_LIVE",
        symbol = "ETHEUR",
        side = "SHORT",
        entryPrice = 1886.88,
        quantity = 0.1052,
        bestFavorablePrice = bestFavorablePrice,
        finalStopPrice = finalStopPrice,
        lastObservedPrice = 1884.0,
        stopUpdateCount = 3,
        openedAt = "2026-08-12T00:01:52Z",
        closedAt = closedAt,
    )

    private companion object {
        const val TABLE = "paper-bot-position-outcomes"
    }
}
