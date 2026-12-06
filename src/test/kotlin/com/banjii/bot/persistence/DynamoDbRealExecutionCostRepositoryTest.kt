package com.banjii.bot.persistence

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.ScanRequest
import software.amazon.awssdk.services.dynamodb.model.ScanResponse

class DynamoDbRealExecutionCostRepositoryTest {
    @Test
    fun `findByOrderId returns a record that is not on the first scanned page`() {
        val client =
            PagedScanClient(
                pages =
                    listOf(
                        ScanResponse.builder()
                            .items(emptyList())
                            .lastEvaluatedKey(mapOf("recordId" to stringValue("rec-page-1")))
                            .build(),
                        ScanResponse.builder()
                            .items(listOf(costItem(orderId = "order-42")))
                            .build(),
                    ),
            )
        val repository = DynamoDbRealExecutionCostRepository(dynamoDbClient = client)

        val found = repository.findByOrderId("order-42")

        assertThat(found).isNotNull
        assertThat(found?.orderId).isEqualTo("order-42")
        assertThat(client.requests).hasSize(2)
    }

    @Test
    fun `findByOrderId never caps the items DynamoDB evaluates`() {
        // Regression guard: a Limit is applied before filterExpression, so limiting the scan makes
        // the lookup report "not found" for any record that is not the first item examined. That
        // silently disabled the idempotency guard and produced duplicate cost records.
        val client = PagedScanClient(pages = listOf(ScanResponse.builder().items(emptyList()).build()))

        DynamoDbRealExecutionCostRepository(dynamoDbClient = client).findByOrderId("order-42")

        assertThat(client.requests.map { it.limit() }).isNotEmpty.containsOnlyNulls()
    }

    @Test
    fun `findByOrderId returns null and stops once the scan is exhausted`() {
        val client =
            PagedScanClient(
                pages =
                    listOf(
                        ScanResponse.builder()
                            .items(emptyList())
                            .lastEvaluatedKey(mapOf("recordId" to stringValue("rec-page-1")))
                            .build(),
                        ScanResponse.builder().items(emptyList()).build(),
                    ),
            )
        val repository = DynamoDbRealExecutionCostRepository(dynamoDbClient = client)

        assertThat(repository.findByOrderId("order-missing")).isNull()
        assertThat(client.requests).hasSize(2)
    }

    @Test
    fun `findByOrderId returns null when the scan fails`() {
        val repository = DynamoDbRealExecutionCostRepository(dynamoDbClient = FailingScanClient())

        assertThat(repository.findByOrderId("order-42")).isNull()
    }

    private class PagedScanClient(private val pages: List<ScanResponse>) : DynamoDbClient {
        val requests = mutableListOf<ScanRequest>()

        override fun scan(scanRequest: ScanRequest): ScanResponse {
            requests += scanRequest
            return pages[requests.size - 1]
        }

        override fun serviceName(): String = "dynamodb"

        override fun close() = Unit
    }

    private class FailingScanClient : DynamoDbClient {
        override fun scan(scanRequest: ScanRequest): ScanResponse = throw IllegalStateException("scan unavailable")

        override fun serviceName(): String = "dynamodb"

        override fun close() = Unit
    }

    private companion object {
        fun stringValue(value: String): AttributeValue = AttributeValue.builder().s(value).build()

        fun numberValue(value: Double): AttributeValue = AttributeValue.builder().n(value.toString()).build()

        fun costItem(orderId: String): Map<String, AttributeValue> =
            mapOf(
                "recordId" to stringValue("rec-1"),
                "intentId" to stringValue("XRPEUR#2026-08-05T10:21:50Z#SELL"),
                "orderId" to stringValue(orderId),
                "symbol" to stringValue("XRPEUR"),
                "executionMode" to stringValue("FUTURES_LIVE"),
                "lifecycleStage" to stringValue("LIFECYCLE_CLOSE"),
                "side" to stringValue("SELL"),
                "referencePrice" to numberValue(1.0611),
                "averageFillPrice" to numberValue(1.0611),
                "filledQuantity" to numberValue(37.0),
                "feeAmount" to numberValue(0.0118),
                "slippageBps" to numberValue(0.0),
                "effectiveFeePercent" to numberValue(0.03),
                "allInCostPercent" to numberValue(0.03),
                "capturedAt" to stringValue("2026-08-05T10:21:52Z"),
                "sourceDecisionTimestamp" to stringValue("2026-08-05T07:16:52Z"),
            )
    }
}
