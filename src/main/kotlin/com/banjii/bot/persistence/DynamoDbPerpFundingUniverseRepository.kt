package com.banjii.bot.persistence

import com.banjii.bot.research.PerpFundingObservation
import com.banjii.bot.research.PerpFundingUniverseRepository
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest

/**
 * Appends perpetual funding observations to their own table.
 *
 * Deliberately separate from [DynamoDbFuturesFundingRateSnapshotRepository]: that table is written by
 * the trading Lambdas and read by live code paths, and putting research writes into it would place
 * this collector inside the trading path — the thing the plan exists to avoid.
 *
 * Keyed by hour bucket and product, so a retried invocation inside the same hour is a no-op and the
 * whole cross-section for an hour is one query rather than a table scan.
 */
class DynamoDbPerpFundingUniverseRepository(
    private val dynamoDbClient: DynamoDbClient = DynamoDbClient.create(),
    private val tableName: String = DEFAULT_TABLE_NAME,
) : PerpFundingUniverseRepository {
    override fun save(observation: PerpFundingObservation) {
        runCatching {
            dynamoDbClient.putItem(
                PutItemRequest.builder()
                    .tableName(tableName)
                    .item(observation.toItem())
                    .conditionExpression("attribute_not_exists(#hourBucket)")
                    .expressionAttributeNames(mapOf("#hourBucket" to "hourBucket"))
                    .build(),
            )
        }.onFailure { error ->
            if (error !is ConditionalCheckFailedException) {
                throw error
            }
        }
    }

    private fun PerpFundingObservation.toItem(): Map<String, AttributeValue> =
        buildMap {
            put("hourBucket", AttributeValue.builder().s(hourBucket).build())
            put("productId", AttributeValue.builder().s(productId).build())
            put("capturedAt", AttributeValue.builder().s(capturedAt).build())
            put(
                "fundingRatePercentPerHour",
                AttributeValue.builder().n(fundingRatePercentPerHour.toString()).build(),
            )
            put("rawFundingRate", AttributeValue.builder().s(rawFundingRate).build())
            fundingTime?.takeIf { it.isNotBlank() }?.let { put("fundingTime", AttributeValue.builder().s(it).build()) }
            openInterest?.takeIf { it.isNotBlank() }?.let { put("openInterest", AttributeValue.builder().s(it).build()) }
            markPrice?.let { put("markPrice", AttributeValue.builder().n(it.toString()).build()) }
            indexPrice?.let { put("indexPrice", AttributeValue.builder().n(it.toString()).build()) }
        }

    private companion object {
        const val DEFAULT_TABLE_NAME = "paper-bot-perp-funding-universe"
    }
}
