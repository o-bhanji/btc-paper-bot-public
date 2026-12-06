package com.banjii.bot.bot.track

import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.EntryConfidenceShadowEvent
import com.banjii.bot.model.FuturesExecutionApproval
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.EntryConfidenceShadowEventRepository
import com.banjii.bot.persistence.NoOpEntryConfidenceShadowEventRepository
import com.banjii.bot.research.RangeNeutralContextTelemetry
import com.banjii.bot.research.RangeNeutralContextTelemetryCalculator
import com.banjii.bot.research.TrendContextTelemetry
import com.banjii.bot.research.TrendContextTelemetryCalculator
import java.time.Duration
import java.util.UUID

class EntryConfidenceShadowRecorder(
    private val repository: EntryConfidenceShadowEventRepository = NoOpEntryConfidenceShadowEventRepository(),
    private val ttl: Duration = DEFAULT_TTL,
) {
    data class RecordRequest(
        val executeRequest: TrackTradeExecutor.ExecuteRequest,
        val signal: TradeSignal,
        val outcome: EntryConfidenceEvaluator.Outcome,
        val v1Outcome: EntryConfidenceV1Evaluator.Outcome?,
        val v2Outcome: EntryConfidenceV2Evaluator.Outcome?,
        val v3Outcome: EntryConfidenceV3Evaluator.Outcome?,
        val v3SellLooserOutcome: EntryConfidenceV3Evaluator.Outcome?,
        val entryArchetypePolicy: EntryArchetypePolicyEvaluator.Outcome?,
        val rangeBearishDriftBuyConfirmation: RangeBearishDriftBuyConfirmationEvaluator.Outcome?,
        val rangeNeutralLowerEdgeBuyConfirmation: RangeNeutralLowerEdgeBuyConfirmationEvaluator.Outcome?,
        val missedRangeExpansionOpportunity: MissedRangeExpansionOpportunityEvaluator.Outcome? = null,
        val longReclaimExpansionOpportunity: LongReclaimExpansionOpportunityEvaluator.Outcome? = null,
        val riskDecision: RiskDecision,
        val trendStabilityScore: Double,
        val executionIntent: FuturesExecutionIntent,
        val executionApproval: FuturesExecutionApproval,
        val entryApprovedForSubmission: Boolean,
        val futuresOrderSubmitted: Boolean?,
    )

    fun record(request: RecordRequest) {
        if (!request.executeRequest.request.config.entryConfidenceShadowPersistEnabled) return

        val trackRequest = request.executeRequest.request
        val buyThresholdShadow = request.buyThresholdShadow(trackRequest.config.trendStabilityMinScore)
        val trendContext = trackRequest.trendContextTelemetry()
        val rangeNeutralContext = request.rangeNeutralContextTelemetry()
        val event =
            EntryConfidenceShadowEvent(
                eventId = UUID.randomUUID().toString(),
                trackId = trackRequest.track.portfolioId,
                timestamp = trackRequest.currentTimestamp.toString(),
                symbol = trackRequest.config.symbol,
                executionMode = trackRequest.executionMode,
                strategyVersion = trackRequest.config.strategyVersion,
                experimentName = trackRequest.config.experimentName,
                signal = request.signal,
                price = trackRequest.latestPrice,
                regime = trackRequest.marketRegime,
                score = request.outcome.score,
                band = request.outcome.band.name,
                suggestedLeverage = request.outcome.suggestedLeverage,
                actualLeverage = trackRequest.config.futuresMaxLeverage,
                regimeScore = request.outcome.components.regimeScore,
                volatilityScore = request.outcome.components.volatilityScore,
                rangeLocationScore = request.outcome.components.rangeLocationScore,
                smaDistanceScore = request.outcome.components.smaDistanceScore,
                smaDistanceSignedPercent = request.outcome.components.smaDistanceSignedPercent,
                smaDistanceSideAwareScore = request.outcome.components.smaDistanceSideAwareScore,
                reasons = request.outcome.reasons.map { it.name },
                v1Score = request.v1Outcome?.score,
                v1Band = request.v1Outcome?.band?.name,
                v1SuggestedLeverage = request.v1Outcome?.suggestedLeverage,
                v1RegimeScore = request.v1Outcome?.components?.regimeScore,
                v1VolatilityScore = request.v1Outcome?.components?.volatilityScore,
                v1RangeLocationScore = request.v1Outcome?.components?.rangeLocationScore,
                v1SmaDistanceScore = request.v1Outcome?.components?.smaDistanceScore,
                v1Reasons = request.v1Outcome?.reasons.orEmpty(),
                v1BandDisagreesWithV0 = request.v1Outcome?.bandDisagreesWithV0,
                v1DowngradedV0Strong = request.v1Outcome?.v0StrongDowngraded,
                v2Score = request.v2Outcome?.score,
                v2Band = request.v2Outcome?.band?.name,
                v2SuggestedLeverage = request.v2Outcome?.suggestedLeverage,
                v2RegimeScore = request.v2Outcome?.components?.regimeScore,
                v2VolatilityScore = request.v2Outcome?.components?.volatilityScore,
                v2RangeLocationScore = request.v2Outcome?.components?.rangeLocationScore,
                v2SmaDistanceScore = request.v2Outcome?.components?.smaDistanceScore,
                v2Reasons = request.v2Outcome?.reasons.orEmpty(),
                v2BandDisagreesWithV1 = request.v2Outcome?.bandDisagreesWithV1,
                v2DowngradedV1Strong = request.v2Outcome?.v1StrongDowngraded,
                v2RangeBias = trackRequest.rangeBias?.name,
                v2PriorDriftPercent = trendContext.priorDriftPercent,
                v2ShortDriftPercent = trendContext.shortDriftPercent,
                v3Score = request.v3Outcome?.score,
                v3Band = request.v3Outcome?.band?.name,
                v3Verdict = request.v3Outcome?.verdict?.name,
                v3SuggestedLeverage = request.v3Outcome?.suggestedLeverage,
                v3ContextClarityScore = request.v3Outcome?.components?.contextClarityScore,
                v3FollowThroughScore = request.v3Outcome?.components?.followThroughScore,
                v3VolatilityScore = request.v3Outcome?.components?.volatilityScore,
                v3StretchRiskScore = request.v3Outcome?.components?.stretchRiskScore,
                v3Reasons = request.v3Outcome?.reasons.orEmpty(),
                v3BandDisagreesWithV2 = request.v3Outcome?.bandDisagreesWithV2,
                v3DowngradedV2Strong = request.v3Outcome?.v2StrongDowngraded,
                v3SellLooserScore = request.v3SellLooserOutcome?.score,
                v3SellLooserBand = request.v3SellLooserOutcome?.band?.name,
                v3SellLooserVerdict = request.v3SellLooserOutcome?.verdict?.name,
                v3SellLooserReasons = request.v3SellLooserOutcome?.reasons.orEmpty(),
                entryArchetypePolicyId = request.entryArchetypePolicy?.policyId?.name,
                entryArchetypePolicyMode = request.entryArchetypePolicy?.mode?.name,
                entryArchetypePolicyDecision = request.entryArchetypePolicy?.decision?.name,
                entryArchetypePolicyReasons = request.entryArchetypePolicy?.reasons?.map { it.name }.orEmpty(),
                rangeBearishDriftBuyConfirmationEligible = request.rangeBearishDriftBuyConfirmation?.eligible,
                rangeBearishDriftBuyConfirmed = request.rangeBearishDriftBuyConfirmation?.confirmed,
                rangeBearishDriftBuyConfirmationReasons =
                    request.rangeBearishDriftBuyConfirmation?.reasons.orEmpty(),
                rangeBearishDriftBuyDistanceToRecentLowPercent =
                    request.rangeBearishDriftBuyConfirmation?.distanceToRecentLowPercent,
                rangeBearishDriftBuyShortDriftPercent =
                    request.rangeBearishDriftBuyConfirmation?.shortDriftPercent,
                rangeNeutralLowerEdgeBuyConfirmationEligible =
                    request.rangeNeutralLowerEdgeBuyConfirmation?.eligible,
                rangeNeutralLowerEdgeBuyConfirmed =
                    request.rangeNeutralLowerEdgeBuyConfirmation?.confirmed,
                rangeNeutralLowerEdgeBuyConfirmationReasons =
                    request.rangeNeutralLowerEdgeBuyConfirmation?.reasons.orEmpty(),
                rangeNeutralLowerEdgeBuyDistanceToRecentLowPercent =
                    request.rangeNeutralLowerEdgeBuyConfirmation?.distanceToRecentLowPercent,
                rangeNeutralLowerEdgeBuyShortDriftPercent =
                    request.rangeNeutralLowerEdgeBuyConfirmation?.shortDriftPercent,
                rangeNeutralLowerEdgeBuyDriftPercent =
                    request.rangeNeutralLowerEdgeBuyConfirmation?.rangeNeutralDriftPercent,
                rangeNeutralLowerEdgeBuyRangePositionPercent =
                    request.rangeNeutralLowerEdgeBuyConfirmation?.rangePositionPercent,
                missedRangeExpansionOpportunityEligible = request.missedRangeExpansionOpportunity?.eligible,
                missedRangeExpansionOpportunityConfirmed = request.missedRangeExpansionOpportunity?.confirmed,
                missedRangeExpansionOpportunityPersistentConfirmed =
                    request.missedRangeExpansionOpportunity?.persistentConfirmed,
                missedRangeExpansionOpportunityReasons = request.missedRangeExpansionOpportunity?.reasons.orEmpty(),
                missedRangeExpansionOpportunityBreakoutDistancePercent =
                    request.missedRangeExpansionOpportunity?.breakoutDistancePercent,
                missedRangeExpansionOpportunityShortDriftPercent =
                    request.missedRangeExpansionOpportunity?.shortDriftPercent,
                missedRangeExpansionOpportunityRangeDriftPercent =
                    request.missedRangeExpansionOpportunity?.rangeDriftPercent,
                missedRangeExpansionOpportunityVolumeExpansionRatio =
                    request.missedRangeExpansionOpportunity?.volumeExpansionRatio,
                missedRangeExpansionOpportunityRangePositionPercent =
                    request.missedRangeExpansionOpportunity?.rangePositionPercent,
                longReclaimExpansionOpportunityEligible = request.longReclaimExpansionOpportunity?.eligible,
                longReclaimExpansionOpportunityConfirmed = request.longReclaimExpansionOpportunity?.confirmed,
                longReclaimExpansionOpportunityPersistentConfirmed =
                    request.longReclaimExpansionOpportunity?.persistentConfirmed,
                longReclaimExpansionOpportunityReasons = request.longReclaimExpansionOpportunity?.reasons.orEmpty(),
                longReclaimExpansionOpportunityDistanceFromRecentLowPercent =
                    request.longReclaimExpansionOpportunity?.distanceFromRecentLowPercent,
                longReclaimExpansionOpportunityShortDriftPercent =
                    request.longReclaimExpansionOpportunity?.shortDriftPercent,
                longReclaimExpansionOpportunityRangeDriftPercent =
                    request.longReclaimExpansionOpportunity?.rangeDriftPercent,
                longReclaimExpansionOpportunityVolumeExpansionRatio =
                    request.longReclaimExpansionOpportunity?.volumeExpansionRatio,
                longReclaimExpansionOpportunityRangePositionPercent =
                    request.longReclaimExpansionOpportunity?.rangePositionPercent,
                longReclaimExpansionOpportunityGreenCandleCount =
                    request.longReclaimExpansionOpportunity?.greenCandleCount,
                riskApproved = request.riskDecision.approved,
                riskReason = request.riskDecision.reason,
                trendStabilityScore = request.trendStabilityScore,
                trendStabilityMinScore = trackRequest.config.trendStabilityMinScore,
                trendContextPriorDriftPercent = trendContext.priorDriftPercent,
                trendContextShortDriftPercent = trendContext.shortDriftPercent,
                trendContextSmaDistancePercent = trendContext.smaDistancePercent,
                trendContextPullbackDepthPercent = trendContext.pullbackDepthPercent,
                trendContextAgeCandles = trendContext.trendAgeCandles,
                trendContextLongDriftPercent = trendContext.longDriftPercent,
                trendContextRangeWidthPercent = trendContext.rangeWidthPercent,
                trendContextCandleCount = trendContext.candleCount,
                rangeNeutralContext = rangeNeutralContext?.context?.name,
                rangeNeutralDriftPercent = rangeNeutralContext?.driftPercent,
                rangeNeutralRedCandleCount = rangeNeutralContext?.redCandleCount,
                rangeNeutralGreenCandleCount = rangeNeutralContext?.greenCandleCount,
                rangeNeutralUpperWickPercent = rangeNeutralContext?.upperWickPercent,
                rangeNeutralLowerWickPercent = rangeNeutralContext?.lowerWickPercent,
                rangeNeutralVolumeExpansionRatio = rangeNeutralContext?.volumeExpansionRatio,
                rangeNeutralDistanceToRecentLowPercent = rangeNeutralContext?.distanceToRecentLowPercent,
                rangeNeutralDistanceToRecentHighPercent = rangeNeutralContext?.distanceToRecentHighPercent,
                rangeNeutralRangePositionPercent = rangeNeutralContext?.rangePositionPercent,
                buyTrendStabilityShadowMinScore = buyThresholdShadow?.minScore,
                buyTrendStabilityShadowWouldPass = buyThresholdShadow?.wouldPass,
                buyTrendStabilityShadowAddedApprovalCandidate = buyThresholdShadow?.addedApprovalCandidate,
                executionIntent = request.executionIntent,
                executionApproval = request.executionApproval,
                entryApprovedForSubmission = request.entryApprovedForSubmission,
                futuresOrderSubmitted = request.futuresOrderSubmitted,
                expiresAt = trackRequest.currentTimestamp.plus(ttl).epochSecond,
            )

        runCatching {
            repository.save(event)
        }.onFailure { error ->
            BotLogger.error("ENTRY_CONFIDENCE shadow persist failed: ${error.message ?: error::class.simpleName}")
        }
    }

    private fun RecordRequest.buyThresholdShadow(actualMinScore: Double): BuyTrendStabilityThresholdShadow? {
        if (signal != TradeSignal.WOULD_BUY) return null
        val wouldPass = trendStabilityScore >= BUY_SHADOW_TREND_STABILITY_MIN_SCORE
        val blockedByCurrentThreshold =
            !riskDecision.approved &&
                trendStabilityScore < actualMinScore &&
                riskDecision.reason.contains(TREND_STABILITY_GUARD_REASON, ignoreCase = true)
        return BuyTrendStabilityThresholdShadow(
            minScore = BUY_SHADOW_TREND_STABILITY_MIN_SCORE,
            wouldPass = wouldPass,
            addedApprovalCandidate =
                wouldPass &&
                    blockedByCurrentThreshold &&
                    actualMinScore > BUY_SHADOW_TREND_STABILITY_MIN_SCORE,
        )
    }

    private fun TrackExecutionRequest.trendContextTelemetry(): TrendContextTelemetry =
        TrendContextTelemetryCalculator.calculate(
            candles = candles,
            indicators = indicators,
            regime = marketRegime,
            latestPrice = latestPrice,
            interval = config.interval,
        )

    private fun RecordRequest.rangeNeutralContextTelemetry(): RangeNeutralContextTelemetry? {
        val trackRequest = executeRequest.request
        return RangeNeutralContextTelemetryCalculator.calculate(
            RangeNeutralContextTelemetryCalculator.Input(
                signal = signal,
                regime = trackRequest.marketRegime,
                rangeBias = trackRequest.rangeBias,
                candles = trackRequest.candles,
                indicators = trackRequest.indicators,
                latestPrice = trackRequest.latestPrice,
                rangePositionPercent = executeRequest.strategyDecision.rangePositionPercent,
            ),
        )
    }

    private data class BuyTrendStabilityThresholdShadow(
        val minScore: Double,
        val wouldPass: Boolean,
        val addedApprovalCandidate: Boolean,
    )

    private companion object {
        val DEFAULT_TTL: Duration = Duration.ofDays(90)
        const val BUY_SHADOW_TREND_STABILITY_MIN_SCORE = 65.0
        const val TREND_STABILITY_GUARD_REASON = "Trend stability guard"
    }
}
