package com.banjii.bot.persistence

import com.banjii.bot.model.EquitySnapshot
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest
import software.amazon.awssdk.services.dynamodb.model.ScanRequest

class DynamoDbEquitySnapshotRepository(
    private val dynamoDbClient: DynamoDbClient = DynamoDbClient.create(),
    private val tableName: String = "paper-bot-equity-snapshots",
) : EquitySnapshotRepository {
    /**
     * Unconditional put, keyed by `EQUITY#<portfolio>#<date>`, so repeated writes on the same day
     * overwrite rather than accumulate.
     *
     * Deliberately *not* write-once — unlike the funding-rate table, which refuses to overwrite. The
     * last snapshot of a day is the most useful one: it is most likely to be taken while the account
     * is flat, and a flat snapshot is the cleanest comparison point between days.
     */
    override fun save(snapshot: EquitySnapshot) {
        dynamoDbClient.putItem(
            PutItemRequest.builder()
                .tableName(tableName)
                .item(snapshot.toItem())
                .build(),
        )
    }

    override fun findAll(portfolio: String): List<EquitySnapshot> {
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

        return items
            .map { it.toEquitySnapshot() }
            .filter { it.portfolio == portfolio }
            .sortedBy { it.date }
    }

    private fun EquitySnapshot.toItem(): Map<String, AttributeValue> =
        mapOf(
            "snapshotId" to stringValue(snapshotId),
            "portfolio" to stringValue(portfolio),
            "date" to stringValue(date),
            "capturedAt" to stringValue(capturedAt),
            "totalBalance" to numberValue(totalBalance),
            "unrealizedPnl" to numberValue(unrealizedPnl),
            "openPositions" to numberValue(openPositions.toDouble()),
        )

    private fun Map<String, AttributeValue>.toEquitySnapshot(): EquitySnapshot =
        EquitySnapshot(
            snapshotId = string("snapshotId"),
            portfolio = string("portfolio"),
            date = string("date"),
            capturedAt = string("capturedAt"),
            totalBalance = number("totalBalance"),
            unrealizedPnl = number("unrealizedPnl"),
            openPositions = number("openPositions").toInt(),
        )

    private fun Map<String, AttributeValue>.string(field: String): String = this[field]?.s().orEmpty()

    private fun Map<String, AttributeValue>.number(field: String): Double = this[field]?.n()?.toDoubleOrNull() ?: 0.0

    private fun stringValue(value: String): AttributeValue = AttributeValue.builder().s(value).build()

    private fun numberValue(value: Double): AttributeValue = AttributeValue.builder().n(value.toString()).build()
}
