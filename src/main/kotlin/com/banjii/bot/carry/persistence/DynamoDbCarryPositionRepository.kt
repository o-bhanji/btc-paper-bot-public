package com.banjii.bot.carry.persistence

import com.banjii.bot.carry.CarryIntent
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest
import software.amazon.awssdk.services.dynamodb.model.ScanRequest
import java.time.Instant

/**
 * Position intent in its own table, keyed by asset.
 *
 * Separate from every table the trading bot uses. This package is meant to be liftable into its own
 * repository later, and sharing storage with the live bot would make that a migration rather than a
 * directory move — as well as putting research-grade code next to production trading state.
 *
 * A scan is the right read here: the table holds at most a handful of rows by construction, since
 * positions are deleted on reaching flat rather than accumulating history. Attribution lives in the
 * logs, not in this table.
 */
class DynamoDbCarryPositionRepository(
    private val dynamoDbClient: DynamoDbClient = DynamoDbClient.create(),
    private val tableName: String = DEFAULT_TABLE_NAME,
) : CarryPositionRepository {
    override fun loadAll(): Map<String, CarryPositionRecord> =
        dynamoDbClient.scan(ScanRequest.builder().tableName(tableName).build())
            .items()
            .mapNotNull { it.toRecord() }
            .associateBy { it.asset }

    override fun save(record: CarryPositionRecord) {
        dynamoDbClient.putItem(
            PutItemRequest.builder().tableName(tableName).item(record.toItem()).build(),
        )
    }

    override fun delete(asset: String) {
        dynamoDbClient.deleteItem(
            DeleteItemRequest.builder()
                .tableName(tableName)
                .key(mapOf(ASSET to AttributeValue.builder().s(asset).build()))
                .build(),
        )
    }

    private fun CarryPositionRecord.toItem(): Map<String, AttributeValue> =
        buildMap {
            put(ASSET, AttributeValue.builder().s(asset).build())
            put(INTENT, AttributeValue.builder().s(intent.name).build())
            put(UPDATED_AT, AttributeValue.builder().s(updatedAt.toString()).build())
            transferredUnits?.let { put(TRANSFERRED_UNITS, AttributeValue.builder().n(it.toString()).build()) }
            entrySignalAnnualised?.let { put(ENTRY_SIGNAL, AttributeValue.builder().n(it.toString()).build()) }
            openedAt?.let { put(OPENED_AT, AttributeValue.builder().s(it.toString()).build()) }
        }

    /**
     * A row whose intent cannot be parsed is dropped rather than guessed.
     *
     * Defaulting to any intent would be a decision about a real position made by a parser: guessing
     * `HOLDING` invents a hedge that may not exist, guessing `CLOSING` unwinds something healthy. A
     * dropped row instead surfaces as an unmanaged venue holding during reconciliation, which is the
     * path already built to handle surprises.
     */
    private fun Map<String, AttributeValue>.toRecord(): CarryPositionRecord? {
        val asset = this[ASSET]?.s() ?: return null
        val intent = this[INTENT]?.s()?.let { name -> CarryIntent.entries.firstOrNull { it.name == name } } ?: return null
        val updatedAt = this[UPDATED_AT]?.s()?.let(Instant::parse) ?: return null
        return CarryPositionRecord(
            asset = asset,
            intent = intent,
            transferredUnits = this[TRANSFERRED_UNITS]?.n()?.toDoubleOrNull(),
            entrySignalAnnualised = this[ENTRY_SIGNAL]?.n()?.toDoubleOrNull(),
            openedAt = this[OPENED_AT]?.s()?.let(Instant::parse),
            updatedAt = updatedAt,
        )
    }

    private companion object {
        const val DEFAULT_TABLE_NAME = "paper-bot-carry-positions"
        const val ASSET = "asset"
        const val INTENT = "intent"
        const val TRANSFERRED_UNITS = "transferredUnits"
        const val ENTRY_SIGNAL = "entrySignalAnnualised"
        const val OPENED_AT = "openedAt"
        const val UPDATED_AT = "updatedAt"
    }
}
