package com.banjii.bot.persistence

import com.banjii.bot.model.FuturesFundingRateSnapshotRecord
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest

class DynamoDbFuturesFundingRateSnapshotRepository(
    private val dynamoDbClient: DynamoDbClient = DynamoDbClient.create(),
    private val tableName: String = "paper-bot-futures-funding-rate-snapshots",
) : FuturesFundingRateSnapshotRepository {
    override fun save(record: FuturesFundingRateSnapshotRecord) {
        runCatching {
            dynamoDbClient.putItem(
                PutItemRequest.builder()
                    .tableName(tableName)
                    .item(record.toItem())
                    .conditionExpression("attribute_not_exists(#snapshotId)")
                    .expressionAttributeNames(mapOf("#snapshotId" to "snapshotId"))
                    .build(),
            )
        }.onFailure { error ->
            if (error !is ConditionalCheckFailedException) {
                throw error
            }
        }
    }

    private fun FuturesFundingRateSnapshotRecord.toItem(): Map<String, AttributeValue> =
        mapOf(
            "snapshotId" to stringValue(snapshotId),
            "symbol" to stringValue(symbol),
            "productId" to stringValue(productId),
            "executionMode" to stringValue(executionMode.name),
            "fundingRatePercentPerHour" to numberValue(fundingRatePercentPerHour),
            "rawFundingRate" to stringValue(rawFundingRate),
            "capturedAt" to stringValue(capturedAt),
        ) +
            fundingTime
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("fundingTime" to stringValue(it)) }
                .orEmpty() +
            fundingInterval
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("fundingInterval" to stringValue(it)) }
                .orEmpty() +
            openInterest
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("openInterest" to stringValue(it)) }
                .orEmpty() +
            indexPrice
                ?.let { mapOf("indexPrice" to numberValue(it)) }
                .orEmpty() +
            markPrice
                ?.let { mapOf("markPrice" to numberValue(it)) }
                .orEmpty()

    private fun stringValue(value: String): AttributeValue = AttributeValue.builder().s(value).build()

    private fun numberValue(value: Double): AttributeValue = AttributeValue.builder().n(value.toString()).build()
}
