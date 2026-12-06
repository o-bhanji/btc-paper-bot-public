package com.banjii.bot.persistence

import com.banjii.bot.model.EntryConfidenceShadowEvent
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest

class DynamoDbEntryConfidenceShadowEventRepository(
    private val dynamoDbClient: DynamoDbClient = DynamoDbClient.create(),
    private val tableName: String = "paper-bot-entry-confidence-shadow-events",
) : EntryConfidenceShadowEventRepository {
    override fun save(event: EntryConfidenceShadowEvent) {
        dynamoDbClient.putItem(
            PutItemRequest.builder()
                .tableName(tableName)
                .item(event.toItem())
                .build(),
        )
    }

    private fun EntryConfidenceShadowEvent.toItem(): Map<String, AttributeValue> =
        mapOf(
            "eventId" to stringValue(eventId),
            "trackId" to stringValue(trackId),
            "timestamp" to stringValue(timestamp),
            "symbol" to stringValue(symbol),
            "executionMode" to stringValue(executionMode.name),
            "strategyVersion" to stringValue(strategyVersion),
            "signal" to stringValue(signal.name),
            "price" to numberValue(price),
            "regime" to stringValue(regime.name),
            "score" to numberValue(score),
            "band" to stringValue(band),
            "suggestedLeverage" to numberValue(suggestedLeverage),
            "actualLeverage" to numberValue(actualLeverage),
            "regimeScore" to numberValue(regimeScore),
            "volatilityScore" to numberValue(volatilityScore),
            "rangeLocationScore" to numberValue(rangeLocationScore),
            "smaDistanceScore" to numberValue(smaDistanceScore),
            "reasons" to listValue(reasons),
            "riskApproved" to boolValue(riskApproved),
            "riskReason" to stringValue(riskReason),
            "trendStabilityScore" to numberValue(trendStabilityScore),
            "trendStabilityMinScore" to numberValue(trendStabilityMinScore),
            "executionIntent" to stringValue(executionIntent.name),
            "executionApproval" to stringValue(executionApproval.name),
            // Attribute name kept for continuity with historical rows; see the model KDoc.
            "orderSubmitted" to boolValue(entryApprovedForSubmission),
            "expiresAt" to numberValue(expiresAt),
        ) +
            toV1Attributes() +
            toV2Attributes() +
            toV3Attributes() +
            toBuyTrendStabilityShadowAttributes() +
            optionalAttribute("futuresOrderSubmitted", futuresOrderSubmitted?.let { boolValue(it) }) +
            optionalAttribute("smaDistanceSignedPercent", smaDistanceSignedPercent?.let { numberValue(it) }) +
            optionalAttribute("smaDistanceSideAwareScore", smaDistanceSideAwareScore?.let { numberValue(it) }) +
            optionalAttribute(
                "trendContextPriorDriftPercent",
                trendContextPriorDriftPercent?.let { numberValue(it) },
            ) +
            optionalAttribute(
                "trendContextShortDriftPercent",
                trendContextShortDriftPercent?.let { numberValue(it) },
            ) +
            optionalAttribute(
                "trendContextSmaDistancePercent",
                trendContextSmaDistancePercent?.let { numberValue(it) },
            ) +
            optionalAttribute(
                "trendContextPullbackDepthPercent",
                trendContextPullbackDepthPercent?.let { numberValue(it) },
            ) +
            optionalAttribute(
                "trendContextAgeCandles",
                trendContextAgeCandles?.let { numberValue(it.toLong()) },
            ) +
            optionalAttribute(
                "trendContextLongDriftPercent",
                trendContextLongDriftPercent?.let { numberValue(it) },
            ) +
            optionalAttribute(
                "trendContextRangeWidthPercent",
                trendContextRangeWidthPercent?.let { numberValue(it) },
            ) +
            optionalAttribute(
                "trendContextCandleCount",
                trendContextCandleCount?.let { numberValue(it.toLong()) },
            ) +
            toRangeNeutralContextAttributes() +
            experimentName
                ?.takeIf { it.isNotBlank() }
                ?.let { mapOf("experimentName" to stringValue(it)) }
                .orEmpty()

    private fun EntryConfidenceShadowEvent.toV1Attributes(): Map<String, AttributeValue> =
        optionalAttribute("v1Score", v1Score?.let { numberValue(it) }) +
            optionalAttribute("v1Band", v1Band?.takeIf { it.isNotBlank() }?.let { stringValue(it) }) +
            optionalAttribute("v1SuggestedLeverage", v1SuggestedLeverage?.let { numberValue(it) }) +
            optionalAttribute("v1RegimeScore", v1RegimeScore?.let { numberValue(it) }) +
            optionalAttribute("v1VolatilityScore", v1VolatilityScore?.let { numberValue(it) }) +
            optionalAttribute("v1RangeLocationScore", v1RangeLocationScore?.let { numberValue(it) }) +
            optionalAttribute("v1SmaDistanceScore", v1SmaDistanceScore?.let { numberValue(it) }) +
            optionalAttribute("v1Reasons", v1Reasons.takeIf { it.isNotEmpty() }?.let { listValue(it) }) +
            optionalAttribute("v1BandDisagreesWithV0", v1BandDisagreesWithV0?.let { boolValue(it) }) +
            optionalAttribute("v1DowngradedV0Strong", v1DowngradedV0Strong?.let { boolValue(it) })

    private fun EntryConfidenceShadowEvent.toV2Attributes(): Map<String, AttributeValue> =
        optionalAttribute("v2Score", v2Score?.let { numberValue(it) }) +
            optionalAttribute("v2Band", v2Band?.takeIf { it.isNotBlank() }?.let { stringValue(it) }) +
            optionalAttribute("v2SuggestedLeverage", v2SuggestedLeverage?.let { numberValue(it) }) +
            optionalAttribute("v2RegimeScore", v2RegimeScore?.let { numberValue(it) }) +
            optionalAttribute("v2VolatilityScore", v2VolatilityScore?.let { numberValue(it) }) +
            optionalAttribute("v2RangeLocationScore", v2RangeLocationScore?.let { numberValue(it) }) +
            optionalAttribute("v2SmaDistanceScore", v2SmaDistanceScore?.let { numberValue(it) }) +
            optionalAttribute("v2Reasons", v2Reasons.takeIf { it.isNotEmpty() }?.let { listValue(it) }) +
            optionalAttribute("v2BandDisagreesWithV1", v2BandDisagreesWithV1?.let { boolValue(it) }) +
            optionalAttribute("v2DowngradedV1Strong", v2DowngradedV1Strong?.let { boolValue(it) }) +
            optionalAttribute("v2RangeBias", v2RangeBias?.takeIf { it.isNotBlank() }?.let { stringValue(it) }) +
            optionalAttribute("v2PriorDriftPercent", v2PriorDriftPercent?.let { numberValue(it) }) +
            optionalAttribute("v2ShortDriftPercent", v2ShortDriftPercent?.let { numberValue(it) })

    private fun EntryConfidenceShadowEvent.toBuyTrendStabilityShadowAttributes(): Map<String, AttributeValue> =
        optionalAttribute(
            "buyTrendStabilityShadowMinScore",
            buyTrendStabilityShadowMinScore?.let { numberValue(it) },
        ) +
            optionalAttribute(
                "buyTrendStabilityShadowWouldPass",
                buyTrendStabilityShadowWouldPass?.let { boolValue(it) },
            ) +
            optionalAttribute(
                "buyTrendStabilityShadowAddedApprovalCandidate",
                buyTrendStabilityShadowAddedApprovalCandidate?.let { boolValue(it) },
            )

    private fun stringValue(value: String): AttributeValue = AttributeValue.builder().s(value).build()

    private fun numberValue(value: Double): AttributeValue = AttributeValue.builder().n(value.toString()).build()

    private fun numberValue(value: Long): AttributeValue = AttributeValue.builder().n(value.toString()).build()

    private fun boolValue(value: Boolean): AttributeValue = AttributeValue.builder().bool(value).build()

    private fun listValue(values: List<String>): AttributeValue =
        AttributeValue.builder()
            .l(values.map { stringValue(it) })
            .build()
}

private fun optionalAttribute(
    key: String,
    value: AttributeValue?,
): Map<String, AttributeValue> = value?.let { mapOf(key to it) }.orEmpty()

private fun EntryConfidenceShadowEvent.toRangeNeutralContextAttributes(): Map<String, AttributeValue> =
    rangeOptionalAttribute(
        "rangeNeutralContext",
        rangeNeutralContext?.takeIf { it.isNotBlank() }?.let { rangeStringValue(it) },
    ) +
        rangeOptionalAttribute("rangeNeutralDriftPercent", rangeNeutralDriftPercent?.let { rangeNumberValue(it) }) +
        rangeOptionalAttribute(
            "rangeNeutralRedCandleCount",
            rangeNeutralRedCandleCount?.let { rangeNumberValue(it.toLong()) },
        ) +
        rangeOptionalAttribute(
            "rangeNeutralGreenCandleCount",
            rangeNeutralGreenCandleCount?.let { rangeNumberValue(it.toLong()) },
        ) +
        rangeOptionalAttribute("rangeNeutralUpperWickPercent", rangeNeutralUpperWickPercent?.let { rangeNumberValue(it) }) +
        rangeOptionalAttribute("rangeNeutralLowerWickPercent", rangeNeutralLowerWickPercent?.let { rangeNumberValue(it) }) +
        rangeOptionalAttribute(
            "rangeNeutralVolumeExpansionRatio",
            rangeNeutralVolumeExpansionRatio?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "rangeNeutralDistanceToRecentLowPercent",
            rangeNeutralDistanceToRecentLowPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "rangeNeutralDistanceToRecentHighPercent",
            rangeNeutralDistanceToRecentHighPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "rangeNeutralRangePositionPercent",
            rangeNeutralRangePositionPercent?.let { rangeNumberValue(it) },
        )

private fun EntryConfidenceShadowEvent.toV3Attributes(): Map<String, AttributeValue> =
    rangeOptionalAttribute("v3Score", v3Score?.let { rangeNumberValue(it) }) +
        rangeOptionalAttribute("v3Band", v3Band?.takeIf { it.isNotBlank() }?.let { rangeStringValue(it) }) +
        rangeOptionalAttribute("v3Verdict", v3Verdict?.takeIf { it.isNotBlank() }?.let { rangeStringValue(it) }) +
        rangeOptionalAttribute("v3SuggestedLeverage", v3SuggestedLeverage?.let { rangeNumberValue(it) }) +
        rangeOptionalAttribute("v3ContextClarityScore", v3ContextClarityScore?.let { rangeNumberValue(it) }) +
        rangeOptionalAttribute("v3FollowThroughScore", v3FollowThroughScore?.let { rangeNumberValue(it) }) +
        rangeOptionalAttribute("v3VolatilityScore", v3VolatilityScore?.let { rangeNumberValue(it) }) +
        rangeOptionalAttribute("v3StretchRiskScore", v3StretchRiskScore?.let { rangeNumberValue(it) }) +
        rangeOptionalAttribute("v3Reasons", v3Reasons.takeIf { it.isNotEmpty() }?.let { rangeListValue(it) }) +
        rangeOptionalAttribute("v3BandDisagreesWithV2", v3BandDisagreesWithV2?.let { rangeBoolValue(it) }) +
        rangeOptionalAttribute("v3DowngradedV2Strong", v3DowngradedV2Strong?.let { rangeBoolValue(it) }) +
        toV3SellLooserAttributes()

private fun EntryConfidenceShadowEvent.toV3SellLooserAttributes(): Map<String, AttributeValue> =
    rangeOptionalAttribute("v3SellLooserScore", v3SellLooserScore?.let { rangeNumberValue(it) }) +
        rangeOptionalAttribute(
            "v3SellLooserBand",
            v3SellLooserBand?.takeIf { it.isNotBlank() }?.let { rangeStringValue(it) },
        ) +
        rangeOptionalAttribute(
            "v3SellLooserVerdict",
            v3SellLooserVerdict?.takeIf { it.isNotBlank() }?.let { rangeStringValue(it) },
        ) +
        rangeOptionalAttribute(
            "v3SellLooserReasons",
            v3SellLooserReasons.takeIf { it.isNotEmpty() }?.let { rangeListValue(it) },
        ) +
        rangeOptionalAttribute(
            "entryArchetypePolicyId",
            entryArchetypePolicyId?.takeIf { it.isNotBlank() }?.let { rangeStringValue(it) },
        ) +
        rangeOptionalAttribute(
            "entryArchetypePolicyMode",
            entryArchetypePolicyMode?.takeIf { it.isNotBlank() }?.let { rangeStringValue(it) },
        ) +
        rangeOptionalAttribute(
            "entryArchetypePolicyDecision",
            entryArchetypePolicyDecision?.takeIf { it.isNotBlank() }?.let { rangeStringValue(it) },
        ) +
        rangeOptionalAttribute(
            "entryArchetypePolicyReasons",
            entryArchetypePolicyReasons.takeIf { it.isNotEmpty() }?.let { rangeListValue(it) },
        ) +
        toRangeBearishDriftBuyConfirmationAttributes()

private fun EntryConfidenceShadowEvent.toRangeBearishDriftBuyConfirmationAttributes(): Map<String, AttributeValue> =
    rangeOptionalAttribute(
        "rangeBearishDriftBuyConfirmationEligible",
        rangeBearishDriftBuyConfirmationEligible?.let { rangeBoolValue(it) },
    ) +
        rangeOptionalAttribute(
            "rangeBearishDriftBuyConfirmed",
            rangeBearishDriftBuyConfirmed?.let { rangeBoolValue(it) },
        ) +
        rangeOptionalAttribute(
            "rangeBearishDriftBuyConfirmationReasons",
            rangeBearishDriftBuyConfirmationReasons.takeIf { it.isNotEmpty() }?.let { rangeListValue(it) },
        ) +
        rangeOptionalAttribute(
            "rangeBearishDriftBuyDistanceToRecentLowPercent",
            rangeBearishDriftBuyDistanceToRecentLowPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "rangeBearishDriftBuyShortDriftPercent",
            rangeBearishDriftBuyShortDriftPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "rangeNeutralLowerEdgeBuyConfirmationEligible",
            rangeNeutralLowerEdgeBuyConfirmationEligible?.let { rangeBoolValue(it) },
        ) +
        rangeOptionalAttribute(
            "rangeNeutralLowerEdgeBuyConfirmed",
            rangeNeutralLowerEdgeBuyConfirmed?.let { rangeBoolValue(it) },
        ) +
        rangeOptionalAttribute(
            "rangeNeutralLowerEdgeBuyConfirmationReasons",
            rangeNeutralLowerEdgeBuyConfirmationReasons.takeIf { it.isNotEmpty() }?.let { rangeListValue(it) },
        ) +
        rangeOptionalAttribute(
            "rangeNeutralLowerEdgeBuyDistanceToRecentLowPercent",
            rangeNeutralLowerEdgeBuyDistanceToRecentLowPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "rangeNeutralLowerEdgeBuyShortDriftPercent",
            rangeNeutralLowerEdgeBuyShortDriftPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "rangeNeutralLowerEdgeBuyDriftPercent",
            rangeNeutralLowerEdgeBuyDriftPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "rangeNeutralLowerEdgeBuyRangePositionPercent",
            rangeNeutralLowerEdgeBuyRangePositionPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "missedRangeExpansionOpportunityEligible",
            missedRangeExpansionOpportunityEligible?.let { rangeBoolValue(it) },
        ) +
        rangeOptionalAttribute(
            "missedRangeExpansionOpportunityConfirmed",
            missedRangeExpansionOpportunityConfirmed?.let { rangeBoolValue(it) },
        ) +
        rangeOptionalAttribute(
            "missedRangeExpansionOpportunityPersistentConfirmed",
            missedRangeExpansionOpportunityPersistentConfirmed?.let { rangeBoolValue(it) },
        ) +
        rangeOptionalAttribute(
            "missedRangeExpansionOpportunityReasons",
            missedRangeExpansionOpportunityReasons.takeIf { it.isNotEmpty() }?.let { rangeListValue(it) },
        ) +
        rangeOptionalAttribute(
            "missedRangeExpansionOpportunityBreakoutDistancePercent",
            missedRangeExpansionOpportunityBreakoutDistancePercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "missedRangeExpansionOpportunityShortDriftPercent",
            missedRangeExpansionOpportunityShortDriftPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "missedRangeExpansionOpportunityRangeDriftPercent",
            missedRangeExpansionOpportunityRangeDriftPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "missedRangeExpansionOpportunityVolumeExpansionRatio",
            missedRangeExpansionOpportunityVolumeExpansionRatio?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "missedRangeExpansionOpportunityRangePositionPercent",
            missedRangeExpansionOpportunityRangePositionPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "longReclaimExpansionOpportunityEligible",
            longReclaimExpansionOpportunityEligible?.let { rangeBoolValue(it) },
        ) +
        rangeOptionalAttribute(
            "longReclaimExpansionOpportunityConfirmed",
            longReclaimExpansionOpportunityConfirmed?.let { rangeBoolValue(it) },
        ) +
        rangeOptionalAttribute(
            "longReclaimExpansionOpportunityPersistentConfirmed",
            longReclaimExpansionOpportunityPersistentConfirmed?.let { rangeBoolValue(it) },
        ) +
        rangeOptionalAttribute(
            "longReclaimExpansionOpportunityReasons",
            longReclaimExpansionOpportunityReasons.takeIf { it.isNotEmpty() }?.let { rangeListValue(it) },
        ) +
        rangeOptionalAttribute(
            "longReclaimExpansionOpportunityDistanceFromRecentLowPercent",
            longReclaimExpansionOpportunityDistanceFromRecentLowPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "longReclaimExpansionOpportunityShortDriftPercent",
            longReclaimExpansionOpportunityShortDriftPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "longReclaimExpansionOpportunityRangeDriftPercent",
            longReclaimExpansionOpportunityRangeDriftPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "longReclaimExpansionOpportunityVolumeExpansionRatio",
            longReclaimExpansionOpportunityVolumeExpansionRatio?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "longReclaimExpansionOpportunityRangePositionPercent",
            longReclaimExpansionOpportunityRangePositionPercent?.let { rangeNumberValue(it) },
        ) +
        rangeOptionalAttribute(
            "longReclaimExpansionOpportunityGreenCandleCount",
            longReclaimExpansionOpportunityGreenCandleCount?.toLong()?.let { rangeNumberValue(it) },
        )

private fun rangeStringValue(value: String): AttributeValue = AttributeValue.builder().s(value).build()

private fun rangeNumberValue(value: Double): AttributeValue = AttributeValue.builder().n(value.toString()).build()

private fun rangeNumberValue(value: Long): AttributeValue = AttributeValue.builder().n(value.toString()).build()

private fun rangeBoolValue(value: Boolean): AttributeValue = AttributeValue.builder().bool(value).build()

private fun rangeListValue(values: List<String>): AttributeValue =
    AttributeValue.builder()
        .l(values.map { rangeStringValue(it) })
        .build()

private fun rangeOptionalAttribute(
    key: String,
    value: AttributeValue?,
): Map<String, AttributeValue> = value?.let { mapOf(key to it) }.orEmpty()
