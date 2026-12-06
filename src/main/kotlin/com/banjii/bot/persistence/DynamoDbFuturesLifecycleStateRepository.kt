package com.banjii.bot.persistence

import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest
import software.amazon.awssdk.services.dynamodb.model.ScanRequest
import java.time.Instant

class DynamoDbFuturesLifecycleStateRepository(
    private val dynamoDbClient: DynamoDbClient = DynamoDbClient.create(),
    private val tableName: String = "paper-bot-futures-lifecycle-state",
) : FuturesLifecycleStateRepository {
    override fun load(
        trackId: String,
        symbol: String,
    ): FuturesLifecycleState? {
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

    override fun loadAll(): List<FuturesLifecycleState> {
        val response =
            dynamoDbClient.scan(
                ScanRequest.builder()
                    .tableName(tableName)
                    .build(),
            )
        return response.items().map { it.toState() }
    }

    override fun save(state: FuturesLifecycleState) {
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

    private fun FuturesLifecycleState.toItem(): Map<String, AttributeValue> =
        mapOf(
            "stateId" to stringValue(stateId(trackId, symbol)),
            "trackId" to stringValue(trackId),
            "symbol" to stringValue(symbol),
            "side" to stringValue(side),
            "entryRegime" to stringValue(entryRegime.orEmpty()),
            "entryRangeBias" to stringValue(entryRangeBias.orEmpty()),
            "entryRangeNeutralContext" to stringValue(entryRangeNeutralContext.orEmpty()),
            "entryPrice" to numberValue(entryPrice),
            "quantity" to numberValue(quantity),
            "tp1Reached" to boolValue(tp1Reached),
            "partialTpTaken" to boolValue(partialTpTaken),
            "partialTpSkippedSmallPosition" to boolValue(partialTpSkippedSmallPosition),
            "runnerProtectionActivated" to boolValue(runnerProtectionActivated),
            "stopMovedToProfitLock" to boolValue(stopMovedToProfitLock),
            "preTp1ProfitLockActivated" to boolValue(preTp1ProfitLockActivated),
            "preTp1ProfitLockActivatedAt" to stringValue(preTp1ProfitLockActivatedAt?.toString().orEmpty()),
            "preTp1ProfitLockStopPrice" to numberValue(preTp1ProfitLockStopPrice ?: 0.0),
            "preTp1ProfitLockTriggerPercent" to numberValue(preTp1ProfitLockTriggerPercent ?: 0.0),
            "preTp1ProfitLockStopOffsetPercent" to numberValue(preTp1ProfitLockStopOffsetPercent ?: 0.0),
            "regimeInvalidationPersistenceCount" to numberValue(regimeInvalidationPersistenceCount.toDouble()),
            "qualityInvalidationPersistenceCount" to numberValue(qualityInvalidationPersistenceCount.toDouble()),
            "bestFavorablePrice" to numberValue(bestFavorablePrice ?: 0.0),
            "suggestedStopPrice" to numberValue(suggestedStopPrice ?: 0.0),
            "lastTpSlActionAt" to stringValue(lastTpSlActionAt?.toString().orEmpty()),
            "openedAt" to stringValue(openedAt.toString()),
            "updatedAt" to stringValue(updatedAt.toString()),
        )

    private fun Map<String, AttributeValue>.toState(): FuturesLifecycleState =
        FuturesLifecycleState(
            trackId = getValue("trackId").s(),
            symbol = getValue("symbol").s(),
            side = getValue("side").s(),
            entryRegime = optionalString("entryRegime").ifBlank { null },
            entryRangeBias = optionalString("entryRangeBias").ifBlank { null },
            entryRangeNeutralContext = optionalString("entryRangeNeutralContext").ifBlank { null },
            entryPrice = getValue("entryPrice").n().toDouble(),
            quantity = getValue("quantity").n().toDouble(),
            tp1Reached = optionalBool("tp1Reached"),
            partialTpTaken = optionalBool("partialTpTaken"),
            partialTpSkippedSmallPosition = optionalBool("partialTpSkippedSmallPosition"),
            runnerProtectionActivated = optionalBool("runnerProtectionActivated"),
            stopMovedToProfitLock = optionalBool("stopMovedToProfitLock"),
            preTp1ProfitLockActivated = optionalBool("preTp1ProfitLockActivated"),
            preTp1ProfitLockActivatedAt =
                optionalString("preTp1ProfitLockActivatedAt").ifBlank { null }?.let(Instant::parse),
            preTp1ProfitLockStopPrice = optionalNumber("preTp1ProfitLockStopPrice").takeIf { it > 0.0 },
            preTp1ProfitLockTriggerPercent = optionalNumber("preTp1ProfitLockTriggerPercent").takeIf { it > 0.0 },
            preTp1ProfitLockStopOffsetPercent = this["preTp1ProfitLockStopOffsetPercent"]?.n()?.toDoubleOrNull(),
            regimeInvalidationPersistenceCount = optionalNumber("regimeInvalidationPersistenceCount").toInt(),
            qualityInvalidationPersistenceCount = optionalNumber("qualityInvalidationPersistenceCount").toInt(),
            bestFavorablePrice = optionalNumber("bestFavorablePrice").takeIf { it > 0.0 },
            suggestedStopPrice = optionalNumber("suggestedStopPrice").takeIf { it > 0.0 },
            lastTpSlActionAt = optionalString("lastTpSlActionAt").ifBlank { null }?.let(Instant::parse),
            openedAt = Instant.parse(getValue("openedAt").s()),
            updatedAt = Instant.parse(getValue("updatedAt").s()),
        )

    private fun stringValue(value: String): AttributeValue = AttributeValue.builder().s(value).build()

    private fun numberValue(value: Double): AttributeValue = AttributeValue.builder().n(value.toString()).build()

    private fun boolValue(value: Boolean): AttributeValue = AttributeValue.builder().bool(value).build()

    private fun Map<String, AttributeValue>.optionalString(key: String): String = this[key]?.s().orEmpty()

    private fun Map<String, AttributeValue>.optionalNumber(key: String): Double {
        return this[key]?.n()?.toDoubleOrNull() ?: 0.0
    }

    private fun Map<String, AttributeValue>.optionalBool(key: String): Boolean = this[key]?.bool() ?: false
}
