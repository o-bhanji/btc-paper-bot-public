package com.banjii.bot.persistence

import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest
import software.amazon.awssdk.services.dynamodb.model.QueryRequest

class DynamoDbOrderIntentRepository(
    private val dynamoDbClient: DynamoDbClient = DynamoDbClient.create(),
    private val tableName: String = "paper-bot-order-intents",
    private val symbolIndexName: String = "symbol-createdAt-index",
) : OrderIntentRepository {
    override fun save(intent: OrderIntent) {
        dynamoDbClient.putItem(
            PutItemRequest.builder()
                .tableName(tableName)
                .item(intent.toItem())
                .build(),
        )
    }

    override fun findByIntentId(intentId: String): OrderIntent? {
        val response =
            dynamoDbClient.getItem(
                GetItemRequest.builder()
                    .tableName(tableName)
                    .key(mapOf("intentId" to stringValue(intentId)))
                    .build(),
            )

        return response.item()
            .takeIf { it.isNotEmpty() }
            ?.toOrderIntent()
    }

    override fun findAll(symbol: String): List<OrderIntent> {
        val items = mutableListOf<Map<String, AttributeValue>>()
        var exclusiveStartKey: Map<String, AttributeValue>? = null

        do {
            val request =
                QueryRequest.builder()
                    .tableName(tableName)
                    .indexName(symbolIndexName)
                    .keyConditionExpression("#symbol = :symbol")
                    .expressionAttributeNames(mapOf("#symbol" to "symbol"))
                    .expressionAttributeValues(mapOf(":symbol" to stringValue(symbol)))
                    .scanIndexForward(true)
                    .exclusiveStartKey(exclusiveStartKey)
                    .build()

            val response = dynamoDbClient.query(request)
            items += response.items()
            exclusiveStartKey = response.lastEvaluatedKey()
        } while (!exclusiveStartKey.isNullOrEmpty())

        return items.map { it.toOrderIntent() }
    }

    private fun OrderIntent.toItem(): Map<String, AttributeValue> =
        mapOf(
            "intentId" to stringValue(intentId),
            "sourceDecisionTimestamp" to stringValue(sourceDecisionTimestamp),
            "symbol" to stringValue(symbol),
            "strategyVersion" to stringValue(strategyVersion),
            "executionMode" to stringValue(executionMode.name),
            "side" to stringValue(side.name),
            "estimatedPrice" to numberValue(estimatedPrice),
            "requestedTradeAllocationPercent" to numberValue(requestedTradeAllocationPercent),
            "estimatedNotionalEur" to numberValue(estimatedNotionalEur),
            "estimatedQuantityBtc" to numberValue(estimatedQuantityBtc),
            "riskApproved" to boolValue(riskApproved),
            "strategyReason" to stringValue(strategyReason),
            "riskReason" to stringValue(riskReason),
            "status" to stringValue(status.name),
            "statusReason" to stringValue(statusReason),
            "createdAt" to stringValue(createdAt),
            "updatedAt" to stringValue(updatedAt),
        ) +
            experimentName
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("experimentName" to stringValue(it)) }
                .orEmpty() +
            entryRegime
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("entryRegime" to stringValue(it)) }
                .orEmpty() +
            entryRangeBias
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("entryRangeBias" to stringValue(it)) }
                .orEmpty() +
            entryRangeNeutralContext
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("entryRangeNeutralContext" to stringValue(it)) }
                .orEmpty() +
            initialStopLossPercent
                ?.let { mapOf("initialStopLossPercent" to numberValue(it)) }
                .orEmpty() +
            initialStopReason
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("initialStopReason" to stringValue(it)) }
                .orEmpty() +
            venueOrderId
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("venueOrderId" to stringValue(it)) }
                .orEmpty() +
            restingExpiresAt
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("restingExpiresAt" to stringValue(it)) }
                .orEmpty() +
            attachedStopPrice
                ?.takeIf { it > 0.0 }
                ?.let { mapOf("attachedStopPrice" to numberValue(it)) }
                .orEmpty()

    private fun Map<String, AttributeValue>.toOrderIntent(): OrderIntent =
        OrderIntent(
            intentId = string("intentId"),
            sourceDecisionTimestamp = string("sourceDecisionTimestamp"),
            symbol = string("symbol"),
            strategyVersion = optionalString("strategyVersion"),
            experimentName = optionalString("experimentName").ifBlank { null },
            executionMode = enumValue("executionMode", ExecutionMode.PAPER),
            side = enumValue("side", OrderSide.BUY),
            estimatedPrice = number("estimatedPrice"),
            requestedTradeAllocationPercent = number("requestedTradeAllocationPercent"),
            estimatedNotionalEur = number("estimatedNotionalEur"),
            estimatedQuantityBtc = number("estimatedQuantityBtc"),
            riskApproved = bool("riskApproved"),
            strategyReason = optionalString("strategyReason"),
            riskReason = optionalString("riskReason"),
            status = enumValue("status", OrderIntentStatus.CREATED),
            statusReason = optionalString("statusReason"),
            createdAt = string("createdAt"),
            updatedAt = string("updatedAt"),
            entryRegime = optionalString("entryRegime").ifBlank { null },
            entryRangeBias = optionalString("entryRangeBias").ifBlank { null },
            entryRangeNeutralContext = optionalString("entryRangeNeutralContext").ifBlank { null },
            initialStopLossPercent = optionalNumber("initialStopLossPercent"),
            initialStopReason = optionalString("initialStopReason").ifBlank { null },
            venueOrderId = optionalString("venueOrderId").ifBlank { null },
            restingExpiresAt = optionalString("restingExpiresAt").ifBlank { null },
            attachedStopPrice = optionalNumber("attachedStopPrice"),
        )

    private fun <T : Enum<T>> Map<String, AttributeValue>.enumValue(
        field: String,
        fallback: T,
    ): T {
        val rawValue = optionalString(field)
        if (rawValue.isBlank()) return fallback
        @Suppress("UNCHECKED_CAST")
        return runCatching {
            java.lang.Enum.valueOf(fallback::class.java as Class<T>, rawValue)
        }.getOrDefault(fallback)
    }

    private fun Map<String, AttributeValue>.string(name: String): String = getValue(name).s()

    private fun Map<String, AttributeValue>.optionalString(name: String): String = this[name]?.s().orEmpty()

    private fun Map<String, AttributeValue>.number(name: String): Double = getValue(name).n().toDouble()

    private fun Map<String, AttributeValue>.optionalNumber(name: String): Double? = this[name]?.n()?.toDoubleOrNull()

    private fun Map<String, AttributeValue>.bool(name: String): Boolean = getValue(name).bool()

    private fun stringValue(value: String): AttributeValue = AttributeValue.builder().s(value).build()

    private fun numberValue(value: Double): AttributeValue = AttributeValue.builder().n(value.toString()).build()

    private fun boolValue(value: Boolean): AttributeValue = AttributeValue.builder().bool(value).build()
}
