package com.banjii.bot.persistence

import com.banjii.bot.model.PositionOutcome
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest
import software.amazon.awssdk.services.dynamodb.model.ScanRequest

class DynamoDbPositionOutcomeRepository(
    private val dynamoDbClient: DynamoDbClient = DynamoDbClient.create(),
    private val tableName: String = "paper-bot-position-outcomes",
) : PositionOutcomeRepository {
    /**
     * Write-once, enforced by the venue-side condition rather than by a read-then-write.
     *
     * The guardian keeps evaluating a position after it has gone flat, and each later tick holds a
     * poorer version of the truth: the peak has been recomputed against a closed position and the
     * stop may be gone. An unconditional put would let the last, worst observation win. A
     * conditional one keeps the first, which is the only one taken while the facts were still there.
     *
     * A rejected overwrite is the mechanism working, so it is swallowed silently rather than logged
     * as a failure — it happens on every tick after the first.
     */
    override fun save(outcome: PositionOutcome) {
        try {
            dynamoDbClient.putItem(
                PutItemRequest.builder()
                    .tableName(tableName)
                    .item(outcome.toItem())
                    .conditionExpression("attribute_not_exists(outcomeId)")
                    .build(),
            )
        } catch (_: ConditionalCheckFailedException) {
            // Already recorded. The first write holds the observation worth keeping.
        }
    }

    override fun findAll(): List<PositionOutcome> {
        val items = mutableListOf<Map<String, AttributeValue>>()
        var exclusiveStartKey: Map<String, AttributeValue>? = null
        do {
            val response =
                dynamoDbClient.scan(
                    ScanRequest.builder()
                        .tableName(tableName)
                        .apply { if (!exclusiveStartKey.isNullOrEmpty()) exclusiveStartKey(exclusiveStartKey) }
                        .build(),
                )
            items += response.items()
            exclusiveStartKey = response.lastEvaluatedKey()
        } while (!exclusiveStartKey.isNullOrEmpty())

        return items.map { it.toPositionOutcome() }.sortedBy { it.closedAt }
    }

    private fun PositionOutcome.toItem(): Map<String, AttributeValue> =
        mapOf(
            "outcomeId" to stringValue(outcomeId),
            "trackId" to stringValue(trackId),
            "symbol" to stringValue(symbol),
            "side" to stringValue(side),
            "entryPrice" to numberValue(entryPrice),
            "quantity" to numberValue(quantity),
            "stopUpdateCount" to numberValue(stopUpdateCount.toDouble()),
            "openedAt" to stringValue(openedAt),
            "closedAt" to stringValue(closedAt),
            "source" to stringValue(source),
        ) +
            optionalNumber("bestFavorablePrice", bestFavorablePrice) +
            optionalNumber("finalStopPrice", finalStopPrice) +
            optionalNumber("lastObservedPrice", lastObservedPrice)

    private fun Map<String, AttributeValue>.toPositionOutcome(): PositionOutcome =
        PositionOutcome(
            outcomeId = string("outcomeId"),
            trackId = string("trackId"),
            symbol = string("symbol"),
            side = string("side"),
            entryPrice = number("entryPrice"),
            quantity = number("quantity"),
            bestFavorablePrice = optionalNumber("bestFavorablePrice"),
            finalStopPrice = optionalNumber("finalStopPrice"),
            lastObservedPrice = optionalNumber("lastObservedPrice"),
            stopUpdateCount = number("stopUpdateCount").toInt(),
            openedAt = string("openedAt"),
            closedAt = string("closedAt"),
            // Rows written before the field existed came from the guardian itself.
            source = string("source").ifBlank { PositionOutcome.SOURCE_GUARDIAN },
        )

    /** An absent price is genuinely unknown; storing it as zero would read back as a real value. */
    private fun optionalNumber(
        field: String,
        value: Double?,
    ): Map<String, AttributeValue> =
        value
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?.let { mapOf(field to numberValue(it)) }
            .orEmpty()

    private fun Map<String, AttributeValue>.string(field: String): String = this[field]?.s().orEmpty()

    private fun Map<String, AttributeValue>.number(field: String): Double = this[field]?.n()?.toDoubleOrNull() ?: 0.0

    private fun Map<String, AttributeValue>.optionalNumber(field: String): Double? = this[field]?.n()?.toDoubleOrNull()

    private fun stringValue(value: String): AttributeValue = AttributeValue.builder().s(value).build()

    private fun numberValue(value: Double): AttributeValue = AttributeValue.builder().n(value.toString()).build()
}
