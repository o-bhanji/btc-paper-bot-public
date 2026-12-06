package com.banjii.bot.persistence

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest
import software.amazon.awssdk.services.dynamodb.model.QueryRequest
import java.time.Instant

class DynamoDbDecisionRepository(
    private val dynamoDbClient: DynamoDbClient = DynamoDbClient.create(),
    private val tableName: String = "paper-bot-decisions",
    private val defaultSymbol: String = "BTCEUR",
) : DecisionRepository {
    override fun save(record: DecisionRecord) {
        dynamoDbClient.putItem(
            PutItemRequest.builder()
                .tableName(tableName)
                .item(record.toItem())
                .build(),
        )
    }

    override fun findAll(): List<DecisionRecord> {
        return findAll(defaultSymbol)
    }

    override fun findAll(symbol: String): List<DecisionRecord> {
        val items = mutableListOf<Map<String, AttributeValue>>()
        var exclusiveStartKey: Map<String, AttributeValue>? = null

        do {
            val requestBuilder =
                QueryRequest.builder()
                    .tableName(tableName)
                    .keyConditionExpression("#symbol = :symbol")
                    .expressionAttributeNames(mapOf("#symbol" to "symbol"))
                    .expressionAttributeValues(mapOf(":symbol" to stringValue(symbol)))
                    .scanIndexForward(true)
            if (!exclusiveStartKey.isNullOrEmpty()) {
                requestBuilder.exclusiveStartKey(exclusiveStartKey)
            }

            val response = dynamoDbClient.query(requestBuilder.build())
            items += response.items()
            exclusiveStartKey = response.lastEvaluatedKey()
        } while (!exclusiveStartKey.isNullOrEmpty())

        return items
            .map { it.toDecisionRecord() }
            .sortedBy { Instant.parse(it.timestamp) }
    }

    override fun findRecent(
        symbol: String,
        limit: Int,
    ): List<DecisionRecord> {
        require(limit > 0) { "Decision history recent limit must be positive." }
        val response =
            dynamoDbClient.query(
                QueryRequest.builder()
                    .tableName(tableName)
                    .keyConditionExpression("#symbol = :symbol")
                    .expressionAttributeNames(mapOf("#symbol" to "symbol"))
                    .expressionAttributeValues(mapOf(":symbol" to stringValue(symbol)))
                    .scanIndexForward(false)
                    .limit(limit)
                    .build(),
            )

        return response.items()
            .map { it.toDecisionRecord() }
            .sortedBy { Instant.parse(it.timestamp) }
    }

    override fun findLatestApprovedBuy(symbol: String): DecisionRecord? =
        findLatestApprovedSignal(symbol = symbol, signal = TradeSignal.WOULD_BUY)

    override fun findLatestApprovedTrendUpBuy(symbol: String): DecisionRecord? {
        val response =
            dynamoDbClient.query(
                QueryRequest.builder()
                    .tableName(tableName)
                    .keyConditionExpression("#symbol = :symbol")
                    .expressionAttributeNames(mapOf("#symbol" to "symbol"))
                    .expressionAttributeValues(mapOf(":symbol" to stringValue(symbol)))
                    .scanIndexForward(false)
                    .limit(100)
                    .build(),
            )

        return response.items()
            .map { it.toDecisionRecord() }
            .firstOrNull {
                it.marketRegime == MarketRegime.TREND_UP.name &&
                    it.tradeSignal == TradeSignal.WOULD_BUY.name &&
                    it.riskApproved
            }
    }

    override fun findLatestApprovedSell(symbol: String): DecisionRecord? =
        findLatestApprovedSignal(symbol = symbol, signal = TradeSignal.WOULD_SELL)

    private fun findLatestApprovedSignal(
        symbol: String,
        signal: TradeSignal,
    ): DecisionRecord? {
        val response =
            dynamoDbClient.query(
                QueryRequest.builder()
                    .tableName(tableName)
                    .keyConditionExpression("#symbol = :symbol")
                    .expressionAttributeNames(mapOf("#symbol" to "symbol"))
                    .expressionAttributeValues(mapOf(":symbol" to stringValue(symbol)))
                    .scanIndexForward(false)
                    .limit(100)
                    .build(),
            )

        return response.items()
            .map { it.toDecisionRecord() }
            .firstOrNull {
                it.tradeSignal == signal.name &&
                    it.riskApproved
            }
    }

    private fun DecisionRecord.toItem(): Map<String, AttributeValue> =
        mapOf(
            "symbol" to stringValue(symbol),
            "timestamp" to stringValue(timestamp),
            "latestPrice" to numberValue(latestPrice),
            "sma20" to numberValue(sma20),
            "volatilityPercent" to numberValue(volatilityPercent),
            "recentHigh" to numberValue(recentHigh),
            "recentLow" to numberValue(recentLow),
            "marketRegime" to stringValue(marketRegime),
            "tradeSignal" to stringValue(tradeSignal),
            "strategyVersion" to stringValue(strategyVersion),
            "executionMode" to stringValue(executionMode),
            "decisionSource" to stringValue(decisionSource),
            "strategyReason" to stringValue(strategyReason),
            "futuresLifecycleExitReason" to stringValue(futuresLifecycleExitReason.orEmpty()),
            "futuresLifecycleCloseRequestedQty" to numberValue(futuresLifecycleCloseRequestedQty ?: 0.0),
            "futuresLifecycleCloseExecutedQty" to numberValue(futuresLifecycleCloseExecutedQty ?: 0.0),
            "futuresLifecycleCloseOnlyUsed" to boolValue(futuresLifecycleCloseOnlyUsed),
            "futuresLifecyclePreventedFlip" to boolValue(futuresLifecyclePreventedFlip),
            "futuresLifecycleResultingPositionAfterClose" to numberValue(futuresLifecycleResultingPositionAfterClose ?: 0.0),
            "lowerZone" to numberValue(lowerZone),
            "upperZone" to numberValue(upperZone),
            "rangePositionPercent" to numberValue(rangePositionPercent),
            "riskApproved" to boolValue(riskApproved),
            "riskReason" to stringValue(riskReason),
            "eurBalance" to numberValue(eurBalance),
            "btcBalance" to numberValue(btcBalance),
            "portfolioValue" to numberValue(portfolioValue),
            "btcExposurePercent" to numberValue(btcExposurePercent),
            "pnl" to numberValue(pnl),
            "estimatedFeeEur" to numberValue(estimatedFeeEur),
            "estimatedSlippageCostEur" to numberValue(estimatedSlippageCostEur),
            "totalEstimatedCostEur" to numberValue(totalEstimatedCostEur),
            "effectiveTradeAllocationPercent" to numberValue(effectiveTradeAllocationPercent),
        ) +
            rangeBias
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("rangeBias" to stringValue(it)) }
                .orEmpty() +
            experimentName
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("experimentName" to stringValue(it)) }
                .orEmpty()

    private fun Map<String, AttributeValue>.toDecisionRecord(): DecisionRecord =
        DecisionRecord(
            timestamp = string("timestamp"),
            symbol = string("symbol"),
            latestPrice = number("latestPrice"),
            sma20 = number("sma20"),
            volatilityPercent = number("volatilityPercent"),
            recentHigh = number("recentHigh"),
            recentLow = number("recentLow"),
            marketRegime = string("marketRegime"),
            rangeBias = optionalString("rangeBias").ifBlank { null },
            tradeSignal = string("tradeSignal"),
            strategyVersion = optionalString("strategyVersion").ifBlank { LEGACY_STRATEGY_VERSION },
            experimentName = optionalString("experimentName").ifBlank { null },
            executionMode = optionalString("executionMode").ifBlank { "PAPER" },
            decisionSource = optionalString("decisionSource").ifBlank { "STRATEGY" },
            strategyReason = optionalString("strategyReason"),
            futuresLifecycleExitReason = optionalString("futuresLifecycleExitReason").ifBlank { null },
            futuresLifecycleCloseRequestedQty = optionalNumber("futuresLifecycleCloseRequestedQty").takeIf { it != 0.0 },
            futuresLifecycleCloseExecutedQty = optionalNumber("futuresLifecycleCloseExecutedQty").takeIf { it != 0.0 },
            futuresLifecycleCloseOnlyUsed = optionalBool("futuresLifecycleCloseOnlyUsed"),
            futuresLifecyclePreventedFlip = optionalBool("futuresLifecyclePreventedFlip"),
            futuresLifecycleResultingPositionAfterClose =
                optionalNumber(
                    "futuresLifecycleResultingPositionAfterClose",
                ).takeIf { it != 0.0 },
            lowerZone = optionalNumber("lowerZone"),
            upperZone = optionalNumber("upperZone"),
            rangePositionPercent = optionalNumber("rangePositionPercent"),
            riskApproved = bool("riskApproved"),
            riskReason = string("riskReason"),
            eurBalance = number("eurBalance"),
            btcBalance = number("btcBalance"),
            portfolioValue = number("portfolioValue"),
            btcExposurePercent = optionalNumber("btcExposurePercent"),
            pnl = number("pnl"),
            estimatedFeeEur = optionalNumber("estimatedFeeEur"),
            estimatedSlippageCostEur = optionalNumber("estimatedSlippageCostEur"),
            totalEstimatedCostEur = optionalNumber("totalEstimatedCostEur"),
            effectiveTradeAllocationPercent = optionalNumber("effectiveTradeAllocationPercent"),
        )

    private fun Map<String, AttributeValue>.string(name: String): String = getValue(name).s()

    private fun Map<String, AttributeValue>.optionalString(name: String): String = this[name]?.s().orEmpty()

    private fun Map<String, AttributeValue>.number(name: String): Double = getValue(name).n().toDouble()

    private fun Map<String, AttributeValue>.optionalNumber(name: String): Double = this[name]?.n()?.toDouble() ?: 0.0

    private fun Map<String, AttributeValue>.bool(name: String): Boolean = getValue(name).bool()

    private fun Map<String, AttributeValue>.optionalBool(name: String): Boolean = this[name]?.bool() ?: false

    private fun stringValue(value: String): AttributeValue = AttributeValue.builder().s(value).build()

    private fun numberValue(value: Double): AttributeValue = AttributeValue.builder().n(value.toString()).build()

    private fun boolValue(value: Boolean): AttributeValue = AttributeValue.builder().bool(value).build()

    private companion object {
        const val LEGACY_STRATEGY_VERSION = "legacy"
    }
}
