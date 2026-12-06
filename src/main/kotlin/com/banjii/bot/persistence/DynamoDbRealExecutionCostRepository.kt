package com.banjii.bot.persistence

import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.OrderSide
import com.banjii.bot.model.RealExecutionCostRecord
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest
import software.amazon.awssdk.services.dynamodb.model.ScanRequest
import software.amazon.awssdk.services.dynamodb.model.ScanResponse

class DynamoDbRealExecutionCostRepository(
    private val dynamoDbClient: DynamoDbClient = DynamoDbClient.create(),
    private val tableName: String = "paper-bot-real-execution-costs",
) : RealExecutionCostRepository {
    override fun save(record: RealExecutionCostRecord) {
        runCatching {
            dynamoDbClient.putItem(
                PutItemRequest.builder()
                    .tableName(tableName)
                    .item(record.toItem())
                    .conditionExpression("attribute_not_exists(#recordId)")
                    .expressionAttributeNames(mapOf("#recordId" to "recordId"))
                    .build(),
            )
        }.onFailure { error ->
            if (error !is ConditionalCheckFailedException) {
                throw error
            }
        }
    }

    override fun findByOrderId(orderId: String): RealExecutionCostRecord? {
        // Scan must be paginated: DynamoDB's Limit caps the items *evaluated* before
        // filterExpression is applied, not the matches returned. A limit of 1 therefore examines a
        // single arbitrary item and reports "not found" for everything else, which silently
        // disables this lookup as an idempotency guard.
        var exclusiveStartKey: Map<String, AttributeValue>? = null
        do {
            val response =
                scanByOrderId(orderId = orderId, exclusiveStartKey = exclusiveStartKey)
                    ?: return null
            response.items().firstOrNull()?.let { return it.toRealExecutionCostRecord() }
            exclusiveStartKey = response.lastEvaluatedKey()
        } while (!exclusiveStartKey.isNullOrEmpty())

        return null
    }

    private fun scanByOrderId(
        orderId: String,
        exclusiveStartKey: Map<String, AttributeValue>?,
    ): ScanResponse? =
        runCatching {
            dynamoDbClient.scan(
                ScanRequest.builder()
                    .tableName(tableName)
                    .filterExpression("#orderId = :orderId")
                    .expressionAttributeNames(mapOf("#orderId" to "orderId"))
                    .expressionAttributeValues(mapOf(":orderId" to stringValue(orderId)))
                    .exclusiveStartKey(exclusiveStartKey)
                    .build(),
            )
        }.getOrElse { error ->
            BotLogger.error(
                "DynamoDB real-cost lookup failed for orderId=$orderId: ${error.message ?: "unknown"}",
            )
            null
        }

    override fun findByIntentId(intentId: String): RealExecutionCostRecord? {
        val records = mutableListOf<RealExecutionCostRecord>()
        var exclusiveStartKey: Map<String, AttributeValue>? = null
        do {
            val response =
                scanByIntentId(intentId = intentId, exclusiveStartKey = exclusiveStartKey)
                    ?: return null
            records += response.items().map { it.toRealExecutionCostRecord() }
            exclusiveStartKey = response.lastEvaluatedKey()
        } while (!exclusiveStartKey.isNullOrEmpty())

        return records.maxByOrNull { it.capturedAt }
    }

    private fun scanByIntentId(
        intentId: String,
        exclusiveStartKey: Map<String, AttributeValue>?,
    ): ScanResponse? =
        runCatching {
            dynamoDbClient.scan(
                ScanRequest.builder()
                    .tableName(tableName)
                    .filterExpression("#intentId = :intentId")
                    .expressionAttributeNames(mapOf("#intentId" to "intentId"))
                    .expressionAttributeValues(mapOf(":intentId" to stringValue(intentId)))
                    .exclusiveStartKey(exclusiveStartKey)
                    .build(),
            )
        }.getOrElse { error ->
            BotLogger.error(
                "DynamoDB real-cost lookup failed for intentId=$intentId: ${error.message ?: "unknown"}",
            )
            null
        }

    private fun RealExecutionCostRecord.toItem(): Map<String, AttributeValue> =
        mapOf(
            "recordId" to stringValue(recordId),
            "intentId" to stringValue(intentId),
            "orderId" to stringValue(orderId),
            "symbol" to stringValue(symbol),
            "executionMode" to stringValue(executionMode.name),
            "lifecycleStage" to stringValue(lifecycleStage),
            "side" to stringValue(side.name),
            "referencePrice" to numberValue(referencePrice),
            "averageFillPrice" to numberValue(averageFillPrice),
            "filledQuantity" to numberValue(filledQuantity),
            "feeAmount" to numberValue(feeAmount),
            "slippageBps" to numberValue(slippageBps),
            "effectiveFeePercent" to numberValue(effectiveFeePercent),
            "allInCostPercent" to numberValue(allInCostPercent),
            "capturedAt" to stringValue(capturedAt),
            "sourceDecisionTimestamp" to stringValue(sourceDecisionTimestamp),
        ) +
            feeCurrency
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("feeCurrency" to stringValue(it)) }
                .orEmpty()

    private fun stringValue(value: String): AttributeValue = AttributeValue.builder().s(value).build()

    private fun numberValue(value: Double): AttributeValue = AttributeValue.builder().n(value.toString()).build()

    private fun Map<String, AttributeValue>.toRealExecutionCostRecord(): RealExecutionCostRecord =
        RealExecutionCostRecord(
            recordId = getValue("recordId").s(),
            intentId = getValue("intentId").s(),
            orderId = getValue("orderId").s(),
            symbol = getValue("symbol").s(),
            executionMode = enumValue("executionMode", ExecutionMode.FUTURES_LIVE),
            lifecycleStage = getValue("lifecycleStage").s(),
            side = enumValue("side", OrderSide.BUY),
            referencePrice = getValue("referencePrice").n().toDouble(),
            averageFillPrice = getValue("averageFillPrice").n().toDouble(),
            filledQuantity = getValue("filledQuantity").n().toDouble(),
            feeAmount = getValue("feeAmount").n().toDouble(),
            feeCurrency = this["feeCurrency"]?.s(),
            slippageBps = getValue("slippageBps").n().toDouble(),
            effectiveFeePercent = getValue("effectiveFeePercent").n().toDouble(),
            allInCostPercent = getValue("allInCostPercent").n().toDouble(),
            capturedAt = getValue("capturedAt").s(),
            sourceDecisionTimestamp = getValue("sourceDecisionTimestamp").s(),
        )

    private fun <T : Enum<T>> Map<String, AttributeValue>.enumValue(
        field: String,
        fallback: T,
    ): T {
        val raw = this[field]?.s() ?: return fallback
        @Suppress("UNCHECKED_CAST")
        return runCatching {
            java.lang.Enum.valueOf(fallback::class.java as Class<T>, raw)
        }.getOrDefault(fallback)
    }
}
