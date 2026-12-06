package com.banjii.bot.persistence

import com.banjii.bot.model.ExecutionMode
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest
import java.time.Instant

class DynamoDbReconciliationBaselineRepository(
    private val dynamoDbClient: DynamoDbClient = DynamoDbClient.create(),
    private val tableName: String = "paper-bot-reconciliation-baselines",
) : ReconciliationBaselineRepository {
    override fun load(
        executionMode: ExecutionMode,
        symbol: String,
    ): ReconciliationBaseline? {
        val key = baselineId(executionMode, symbol)
        val response =
            dynamoDbClient.getItem(
                GetItemRequest.builder()
                    .tableName(tableName)
                    .key(mapOf("baselineId" to stringValue(key)))
                    .build(),
            )
        if (!response.hasItem() || response.item().isEmpty()) {
            return null
        }
        return response.item().toBaseline()
    }

    override fun save(baseline: ReconciliationBaseline) {
        dynamoDbClient.putItem(
            PutItemRequest.builder()
                .tableName(tableName)
                .item(baseline.toItem())
                .build(),
        )
    }

    private fun baselineId(
        mode: ExecutionMode,
        symbol: String,
    ): String = "${mode.name}:$symbol"

    private fun ReconciliationBaseline.toItem(): Map<String, AttributeValue> =
        mapOf(
            "baselineId" to stringValue(baselineId(executionMode, symbol)),
            "executionMode" to stringValue(executionMode.name),
            "symbol" to stringValue(symbol),
            "eurBalance" to numberValue(eurBalance),
            "btcBalance" to numberValue(btcBalance),
            "capturedAt" to stringValue(capturedAt.toString()),
        )

    private fun Map<String, AttributeValue>.toBaseline(): ReconciliationBaseline =
        ReconciliationBaseline(
            executionMode = ExecutionMode.valueOf(getValue("executionMode").s()),
            symbol = getValue("symbol").s(),
            eurBalance = getValue("eurBalance").n().toDouble(),
            btcBalance = getValue("btcBalance").n().toDouble(),
            capturedAt = Instant.parse(getValue("capturedAt").s()),
        )

    private fun stringValue(value: String): AttributeValue = AttributeValue.builder().s(value).build()

    private fun numberValue(value: Double): AttributeValue = AttributeValue.builder().n(value.toString()).build()
}
