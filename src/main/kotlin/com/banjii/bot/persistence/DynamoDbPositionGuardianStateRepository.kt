package com.banjii.bot.persistence

import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest
import software.amazon.awssdk.services.dynamodb.model.ScanRequest
import java.time.Instant

class DynamoDbPositionGuardianStateRepository(
    private val dynamoDbClient: DynamoDbClient = DynamoDbClient.create(),
    private val tableName: String = "paper-bot-position-guardian-state",
) : PositionGuardianStateRepository {
    override fun load(
        trackId: String,
        symbol: String,
    ): PositionGuardianState? {
        val response =
            dynamoDbClient.getItem(
                GetItemRequest.builder()
                    .tableName(tableName)
                    .key(mapOf("stateId" to stringValue(stateId(trackId, symbol))))
                    .build(),
            )
        if (!response.hasItem() || response.item().isEmpty()) return null
        return response.item().toState()
    }

    override fun loadActive(): List<PositionGuardianState> {
        val response =
            dynamoDbClient.scan(
                ScanRequest.builder()
                    .tableName(tableName)
                    .filterExpression("#status IN (:active, :errorCooldown, :stale)")
                    .expressionAttributeNames(mapOf("#status" to "status"))
                    .expressionAttributeValues(
                        mapOf(
                            ":active" to stringValue(PositionGuardianStatus.ACTIVE.name),
                            ":errorCooldown" to stringValue(PositionGuardianStatus.ERROR_COOLDOWN.name),
                            ":stale" to stringValue(PositionGuardianStatus.STALE.name),
                        ),
                    )
                    .build(),
            )
        return response.items().map { it.toState() }
    }

    override fun save(state: PositionGuardianState) {
        dynamoDbClient.putItem(
            PutItemRequest.builder()
                .tableName(tableName)
                .item(state.toItem())
                .build(),
        )
    }

    override fun delete(
        trackId: String,
        symbol: String,
    ) {
        dynamoDbClient.deleteItem(
            DeleteItemRequest.builder()
                .tableName(tableName)
                .key(mapOf("stateId" to stringValue(stateId(trackId, symbol))))
                .build(),
        )
    }

    private fun stateId(
        trackId: String,
        symbol: String,
    ): String = "$trackId:$symbol"

    private fun PositionGuardianState.toItem(): Map<String, AttributeValue> =
        mapOf(
            "stateId" to stringValue(stateId(trackId, symbol)),
            "guardianId" to stringValue(guardianId),
            "trackId" to stringValue(trackId),
            "symbol" to stringValue(symbol),
            "side" to stringValue(side),
            "entryPrice" to numberValue(entryPrice),
            "quantity" to numberValue(quantity),
            "openedAt" to stringValue(openedAt.toString()),
            "sourceOrderId" to stringValue(sourceOrderId.orEmpty()),
            "currentStopPrice" to numberValue(currentStopPrice ?: 0.0),
            "lastSubmittedStopPrice" to numberValue(lastSubmittedStopPrice ?: 0.0),
            "lastExchangeStopOrderId" to stringValue(lastExchangeStopOrderId.orEmpty()),
            "bestFavorablePrice" to numberValue(bestFavorablePrice ?: 0.0),
            "updateCount" to numberValue(updateCount.toDouble()),
            "status" to stringValue(status.name),
            "errorCooldownUntil" to stringValue(errorCooldownUntil?.toString().orEmpty()),
            "lastCheckedAt" to stringValue(lastCheckedAt?.toString().orEmpty()),
            "updatedAt" to stringValue(updatedAt.toString()),
        )

    private fun Map<String, AttributeValue>.toState(): PositionGuardianState =
        PositionGuardianState(
            guardianId = getValue("guardianId").s(),
            trackId = getValue("trackId").s(),
            symbol = getValue("symbol").s(),
            side = getValue("side").s(),
            entryPrice = getValue("entryPrice").n().toDouble(),
            quantity = getValue("quantity").n().toDouble(),
            openedAt = Instant.parse(getValue("openedAt").s()),
            sourceOrderId = optionalString("sourceOrderId").ifBlank { null },
            currentStopPrice = optionalNumber("currentStopPrice").takeIf { it > 0.0 },
            lastSubmittedStopPrice = optionalNumber("lastSubmittedStopPrice").takeIf { it > 0.0 },
            lastExchangeStopOrderId = optionalString("lastExchangeStopOrderId").ifBlank { null },
            bestFavorablePrice = optionalNumber("bestFavorablePrice").takeIf { it > 0.0 },
            updateCount = optionalNumber("updateCount").toInt(),
            status =
                optionalString("status")
                    .ifBlank { PositionGuardianStatus.ACTIVE.name }
                    .let(PositionGuardianStatus::valueOf),
            errorCooldownUntil = optionalInstant("errorCooldownUntil"),
            lastCheckedAt = optionalInstant("lastCheckedAt"),
            updatedAt = Instant.parse(getValue("updatedAt").s()),
        )

    private fun stringValue(value: String): AttributeValue = AttributeValue.builder().s(value).build()

    private fun numberValue(value: Double): AttributeValue = AttributeValue.builder().n(value.toString()).build()

    private fun Map<String, AttributeValue>.optionalString(key: String): String = this[key]?.s().orEmpty()

    private fun Map<String, AttributeValue>.optionalNumber(key: String): Double = this[key]?.n()?.toDoubleOrNull() ?: 0.0

    private fun Map<String, AttributeValue>.optionalInstant(key: String): Instant? =
        optionalString(key).ifBlank { null }?.let(Instant::parse)
}
