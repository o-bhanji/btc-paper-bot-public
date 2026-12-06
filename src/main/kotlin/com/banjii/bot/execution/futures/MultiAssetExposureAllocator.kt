package com.banjii.bot.execution.futures

import com.banjii.bot.config.FuturesMultiAssetExposureAllocatorConfig
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.TradeSignal
import kotlin.math.abs
import kotlin.math.min

internal class MultiAssetExposureAllocator(
    private val config: FuturesMultiAssetExposureAllocatorConfig = FuturesMultiAssetExposureAllocatorConfig(),
) {
    private val assetMultipliers = parseDoubleMap(config.assetMultipliers)
    private val targetAllocationPercents = parseDoubleMap(config.targetAllocationPercents)
    private val compactPolicySizing = parsePolicySizingMap(config.policySizing)
    private val policyMultipliers =
        parseDoubleMap(config.policyMultipliers) +
            compactPolicySizing.mapValues { (_, policySizing) -> policySizing.multiplier }
    private val policyMaxLeverage =
        parseDoubleMap(config.policyMaxLeverage) +
            compactPolicySizing.mapValues { (_, policySizing) -> policySizing.maxLeverage }
    private val edgeSizingRules = parseEdgeSizingRules(config.edgeSizing)

    data class Input(
        val symbol: String,
        val signal: TradeSignal,
        val entryRegime: String?,
        val entryRangeBias: String?,
        val entryArchetypePolicyId: String?,
        val entryConfidenceV3Verdict: String?,
        val entryTrendStabilityScore: Double?,
        val requestedAllocationPercent: Double,
        val requestedMaxLeverage: Double,
        val portfolioValue: Double,
        val maxNotionalEuro: Double,
        val accountSnapshot: FuturesLiveExecutionService.AccountSnapshot,
    )

    data class Decision(
        val approved: Boolean,
        val requestedAllocationPercent: Double,
        val targetAllocationPercent: Double?,
        val baseAllocationPercent: Double,
        val adjustedAllocationPercent: Double,
        val assetMultiplier: Double,
        val policyMultiplier: Double,
        val sameDirectionMultiplier: Double,
        val requestedMaxLeverage: Double,
        val adjustedMaxLeverage: Double,
        val policyLeverageCap: Double?,
        val edgeSizingKey: String?,
        val edgeTargetNotional: Double?,
        val adjustedMaxNotionalEuro: Double,
        val totalExposurePercent: Double,
        val sameDirectionExposurePercent: Double,
        val estimatedRequestedNotional: Double,
        val estimatedAdjustedNotional: Double,
        val reasons: List<String>,
    ) {
        val summary: String
            get() =
                "approved=$approved, requestedAllocation=${"%.2f".format(requestedAllocationPercent)}%, " +
                    "targetAllocation=${targetAllocationPercent?.let { "%.2f".format(it) } ?: "n/a"}%, " +
                    "baseAllocation=${"%.2f".format(baseAllocationPercent)}%, " +
                    "adjustedAllocation=${"%.2f".format(adjustedAllocationPercent)}%, " +
                    "assetMultiplier=${"%.2f".format(assetMultiplier)}, " +
                    "policyMultiplier=${"%.2f".format(policyMultiplier)}, " +
                    "sameDirectionMultiplier=${"%.2f".format(sameDirectionMultiplier)}, " +
                    "requestedMaxLeverage=${"%.2f".format(requestedMaxLeverage)}, " +
                    "adjustedMaxLeverage=${"%.2f".format(adjustedMaxLeverage)}, " +
                    "policyLeverageCap=${policyLeverageCap?.let { "%.2f".format(it) } ?: "n/a"}, " +
                    "edgeSizing=${edgeSizingKey ?: "n/a"}, " +
                    "edgeTargetNotional=${edgeTargetNotional?.let { "%.2f".format(it) } ?: "n/a"}, " +
                    "adjustedMaxNotional=${"%.2f".format(adjustedMaxNotionalEuro)}, " +
                    "sameDirectionExposure=${"%.2f".format(sameDirectionExposurePercent)}%, " +
                    "totalExposure=${"%.2f".format(totalExposurePercent)}%, " +
                    "requestedNotional=${"%.2f".format(estimatedRequestedNotional)}, " +
                    "adjustedNotional=${"%.2f".format(estimatedAdjustedNotional)}, " +
                    "reasons=${reasons.joinToString("|")}"
    }

    fun evaluate(input: Input): Decision {
        val requestedNotional = estimatedNotional(input.requestedAllocationPercent, input)
        if (!config.enabled) return disabledDecision(input, requestedNotional)

        if (input.accountSnapshot.totalWalletBalance <= 0.0 || input.portfolioValue <= 0.0) {
            return rejected(input, requestedNotional, Reason.INVALID_PORTFOLIO_VALUE.name)
        }

        val totalExposure = totalExposurePercent(input.accountSnapshot)
        val sameDirectionExposure = sameDirectionExposurePercent(input.accountSnapshot, input.signal)
        if (totalExposure >= config.maxTotalExposurePercent) {
            return rejected(input, requestedNotional, Reason.TOTAL_EXPOSURE_CAP_REACHED.name, totalExposure, sameDirectionExposure)
        }
        if (sameDirectionExposure >= config.maxSameDirectionExposurePercent) {
            return rejected(
                input = input,
                requestedNotional = requestedNotional,
                reason = Reason.SAME_DIRECTION_EXPOSURE_CAP_REACHED.name,
                totalExposurePercent = totalExposure,
                sameDirectionExposurePercent = sameDirectionExposure,
            )
        }

        return approvedDecision(input, requestedNotional, totalExposure, sameDirectionExposure)
    }

    private fun approvedDecision(
        input: Input,
        requestedNotional: Double,
        totalExposure: Double,
        sameDirectionExposure: Double,
    ): Decision {
        val targetAllocation = valueForSymbol(input.symbol, targetAllocationPercents)
        val edgeSizing = edgeSizingRules.firstOrNull { it.matches(input) }
        val policyKey = input.entryArchetypePolicyId?.normalizedKey()
        val sizing =
            resolveApprovedSizing(
                input = input,
                targetAllocation = targetAllocation,
                edgeSizing = edgeSizing,
                policyKey = policyKey,
                sameDirectionExposure = sameDirectionExposure,
            )
        val adjustedNotional = estimatedNotional(sizing.adjustedAllocation, input, sizing.adjustedMaxNotionalEuro)
        val reasons = AllocationSizingResolver.reasons(input, targetAllocation, edgeSizing, sizing)

        // Backstop above the deliberate FMAA_EDGE override of FUT_MAX_NOTIONAL. Rejects rather than
        // clamps: a rule asking for an unintended size is a mistake, and quietly trading a capped
        // version of it hides the mistake. See plans/absolute-notional-backstop-v1.md.
        val breachesAbsoluteCap =
            config.absoluteMaxNotionalEuro > 0.0 && adjustedNotional > config.absoluteMaxNotionalEuro
        val rejectionReason =
            when {
                sizing.adjustedAllocation <= 0.0 || adjustedNotional <= 0.0 -> Reason.NON_POSITIVE_ADJUSTED_SIZE
                breachesAbsoluteCap -> {
                    BotLogger.error(
                        "Multi-asset allocator rejected entry: symbol=${input.symbol}, " +
                            "signal=${input.signal.name}, " +
                            "adjustedNotional=${"%.2f".format(adjustedNotional)} exceeds absolute cap " +
                            "${"%.2f".format(config.absoluteMaxNotionalEuro)}, " +
                            "edgeSizing=${edgeSizing?.key ?: "n/a"}, " +
                            "edgeTargetNotional=${edgeSizing?.targetNotional?.let { "%.2f".format(it) } ?: "n/a"}",
                    )
                    Reason.ABSOLUTE_NOTIONAL_CAP_EXCEEDED
                }
                else -> null
            }

        if (rejectionReason != null) {
            return rejected(input, requestedNotional, rejectionReason.name, totalExposure, sameDirectionExposure)
        }

        return Decision(
            approved = true,
            requestedAllocationPercent = input.requestedAllocationPercent,
            targetAllocationPercent = targetAllocation,
            baseAllocationPercent = sizing.baseAllocation,
            adjustedAllocationPercent = sizing.adjustedAllocation,
            assetMultiplier = sizing.assetMultiplier,
            policyMultiplier = sizing.policyMultiplier,
            sameDirectionMultiplier = sizing.sameDirectionMultiplier,
            requestedMaxLeverage = input.requestedMaxLeverage,
            adjustedMaxLeverage = sizing.adjustedMaxLeverage,
            policyLeverageCap = sizing.policyLeverageCap,
            edgeSizingKey = edgeSizing?.key,
            edgeTargetNotional = edgeSizing?.targetNotional,
            adjustedMaxNotionalEuro = sizing.adjustedMaxNotionalEuro,
            totalExposurePercent = totalExposure,
            sameDirectionExposurePercent = sameDirectionExposure,
            estimatedRequestedNotional = requestedNotional,
            estimatedAdjustedNotional = adjustedNotional,
            reasons = reasons,
        )
    }

    private fun resolveApprovedSizing(
        input: Input,
        targetAllocation: Double?,
        edgeSizing: EdgeSizing?,
        policyKey: String?,
        sameDirectionExposure: Double,
    ): ApprovedSizing {
        val edgeTargetAllocation = edgeSizing?.let { (it.targetNotional / input.portfolioValue) * PERCENT_BASE }
        val baseAllocation = edgeTargetAllocation ?: targetAllocation ?: input.requestedAllocationPercent
        val assetMultiplier =
            AllocationSizingResolver.assetMultiplier(
                symbol = input.symbol,
                targetAllocation = targetAllocation,
                edgeSizing = edgeSizing,
                assetMultipliers = assetMultipliers,
            )
        val policyMultiplier = AllocationSizingResolver.policyMultiplier(edgeSizing, policyKey, policyMultipliers)
        val policyLeverageCap = AllocationSizingResolver.policyLeverageCap(edgeSizing, policyKey, policyMaxLeverage)
        val adjustedMaxLeverage =
            AllocationSizingResolver.maxLeverage(
                edgeSizing = edgeSizing,
                policyLeverageCap = policyLeverageCap,
                requestedMaxLeverage = input.requestedMaxLeverage,
            )
        val adjustedMaxNotionalEuro = edgeSizing?.targetNotional ?: input.maxNotionalEuro
        val sameDirectionMultiplier =
            AllocationSizingResolver.sameDirectionMultiplier(
                sameDirectionExposure = sameDirectionExposure,
                sameDirectionExposureMultiplier = config.sameDirectionExposureMultiplier,
            )
        return ApprovedSizing(
            baseAllocation = baseAllocation,
            assetMultiplier = assetMultiplier,
            policyMultiplier = policyMultiplier,
            sameDirectionMultiplier = sameDirectionMultiplier,
            adjustedMaxLeverage = adjustedMaxLeverage,
            policyLeverageCap = policyLeverageCap,
            adjustedMaxNotionalEuro = adjustedMaxNotionalEuro,
        )
    }

    private fun disabledDecision(
        input: Input,
        requestedNotional: Double,
    ): Decision =
        Decision(
            approved = true,
            requestedAllocationPercent = input.requestedAllocationPercent,
            targetAllocationPercent = null,
            baseAllocationPercent = input.requestedAllocationPercent,
            adjustedAllocationPercent = input.requestedAllocationPercent,
            assetMultiplier = 1.0,
            policyMultiplier = 1.0,
            sameDirectionMultiplier = 1.0,
            requestedMaxLeverage = input.requestedMaxLeverage,
            adjustedMaxLeverage = input.requestedMaxLeverage,
            policyLeverageCap = null,
            edgeSizingKey = null,
            edgeTargetNotional = null,
            adjustedMaxNotionalEuro = input.maxNotionalEuro,
            totalExposurePercent = totalExposurePercent(input.accountSnapshot),
            sameDirectionExposurePercent = sameDirectionExposurePercent(input.accountSnapshot, input.signal),
            estimatedRequestedNotional = requestedNotional,
            estimatedAdjustedNotional = requestedNotional,
            reasons = listOf(Reason.DISABLED.name),
        )

    private fun rejected(
        input: Input,
        requestedNotional: Double,
        reason: String,
        totalExposurePercent: Double = totalExposurePercent(input.accountSnapshot),
        sameDirectionExposurePercent: Double = sameDirectionExposurePercent(input.accountSnapshot, input.signal),
    ): Decision =
        Decision(
            approved = false,
            requestedAllocationPercent = input.requestedAllocationPercent,
            targetAllocationPercent = valueForSymbol(input.symbol, targetAllocationPercents),
            baseAllocationPercent = 0.0,
            adjustedAllocationPercent = 0.0,
            assetMultiplier = valueForSymbol(input.symbol, assetMultipliers) ?: 1.0,
            policyMultiplier = input.entryArchetypePolicyId?.normalizedKey()?.let { policyMultipliers[it] } ?: 1.0,
            sameDirectionMultiplier = 0.0,
            requestedMaxLeverage = input.requestedMaxLeverage,
            adjustedMaxLeverage =
                input.entryArchetypePolicyId
                    ?.normalizedKey()
                    ?.let { policyMaxLeverage[it] }
                    ?.let { min(input.requestedMaxLeverage, it) }
                    ?: input.requestedMaxLeverage,
            policyLeverageCap = input.entryArchetypePolicyId?.normalizedKey()?.let { policyMaxLeverage[it] },
            edgeSizingKey = null,
            edgeTargetNotional = null,
            adjustedMaxNotionalEuro = input.maxNotionalEuro,
            totalExposurePercent = totalExposurePercent,
            sameDirectionExposurePercent = sameDirectionExposurePercent,
            estimatedRequestedNotional = requestedNotional,
            estimatedAdjustedNotional = 0.0,
            reasons = listOf(reason),
        )

    private fun estimatedNotional(
        allocationPercent: Double,
        input: Input,
        maxNotionalEuro: Double = input.maxNotionalEuro,
    ): Double =
        min(
            input.portfolioValue * (allocationPercent / PERCENT_BASE),
            maxNotionalEuro,
        )

    private fun totalExposurePercent(snapshot: FuturesLiveExecutionService.AccountSnapshot): Double =
        exposurePercent(snapshot, snapshot.positions)

    private fun sameDirectionExposurePercent(
        snapshot: FuturesLiveExecutionService.AccountSnapshot,
        signal: TradeSignal,
    ): Double =
        exposurePercent(
            snapshot,
            snapshot.positions.filter { it.isSameDirection(signal) },
        )

    private fun exposurePercent(
        snapshot: FuturesLiveExecutionService.AccountSnapshot,
        positions: List<FuturesLiveExecutionService.PositionSnapshot>,
    ): Double {
        if (snapshot.totalWalletBalance <= 0.0) return 0.0
        val notional = positions.sumOf { abs(it.positionAmt) * it.entryPrice.coerceAtLeast(0.0) }
        return (notional / snapshot.totalWalletBalance) * PERCENT_BASE
    }

    private fun FuturesLiveExecutionService.PositionSnapshot.isSameDirection(signal: TradeSignal): Boolean =
        (positionAmt > 0.0 && signal == TradeSignal.WOULD_BUY) ||
            (positionAmt < 0.0 && signal == TradeSignal.WOULD_SELL)
}

private const val PERCENT_BASE = 100.0
private const val EXPOSURE_EPSILON = 1e-9

private fun parseDoubleMap(value: String): Map<String, Double> =
    value
        .split(",")
        .mapNotNull { token ->
            val parts = token.split(":")
            if (parts.size != 2) return@mapNotNull null
            val parsedValue = parts[1].trim().toDoubleOrNull() ?: return@mapNotNull null
            parts[0].trim().normalizedKey() to parsedValue.coerceAtLeast(0.0)
        }.toMap()

private fun parsePolicySizingMap(value: String): Map<String, PolicySizing> =
    value
        .split(",")
        .mapNotNull { token ->
            val parts = token.split(":")
            if (parts.size != 3) return@mapNotNull null
            val multiplier = parts[1].trim().toDoubleOrNull() ?: return@mapNotNull null
            val maxLeverage = parts[2].trim().toDoubleOrNull() ?: return@mapNotNull null
            parts[0].trim().normalizedPolicySizingKey() to
                PolicySizing(
                    multiplier = multiplier.coerceAtLeast(0.0),
                    maxLeverage = maxLeverage.coerceAtLeast(0.0),
                )
        }.toMap()

private fun parseEdgeSizingRules(value: String): List<EdgeSizing> =
    value
        .split(",")
        .mapNotNull { token ->
            val parts = token.split(":")
            if (parts.size != EDGE_SIZING_PARTS) return@mapNotNull null
            val minTrendStability = parts[4].trim().toDoubleOrNull() ?: return@mapNotNull null
            val maxTrendStability = parts[5].trim().toDoubleOrNull() ?: return@mapNotNull null
            val targetNotional = parts[7].trim().toDoubleOrNull() ?: return@mapNotNull null
            val maxLeverageRaw = parts[8].trim()
            val maxLeverage =
                when (maxLeverageRaw.uppercase()) {
                    "H" -> 1.5
                    else -> maxLeverageRaw.toDoubleOrNull() ?: return@mapNotNull null
                }
            EdgeSizing(
                key = token.trim(),
                asset = parts[0].trim().normalizedKey().normalizedBaseAssetKey(),
                signal = parts[1].trim().normalizedSignalKey(),
                regime = parts[2].trim().normalizedRegimeKey(),
                rangeBias = parts[3].trim().normalizedRangeBiasKey(),
                minTrendStability = minTrendStability,
                maxTrendStability = maxTrendStability,
                v3Verdict = parts[6].trim().normalizedV3VerdictKey(),
                targetNotional = targetNotional.coerceAtLeast(0.0),
                maxLeverage = maxLeverage.coerceAtLeast(0.0),
            )
        }

private object AllocationSizingResolver {
    fun reasons(
        input: MultiAssetExposureAllocator.Input,
        targetAllocation: Double?,
        edgeSizing: EdgeSizing?,
        sizing: ApprovedSizing,
    ): List<String> =
        listOfNotNull(
            Reason.APPROVED.name,
            Reason.EDGE_SLICE_SIZING_APPLIED.name.takeIf { edgeSizing != null },
            Reason.ASSET_TARGET_ALLOCATION_APPLIED.name.takeIf { targetAllocation != null },
            Reason.ASSET_MULTIPLIER_APPLIED.name.takeIf { sizing.assetMultiplier < 1.0 },
            Reason.POLICY_MULTIPLIER_APPLIED.name.takeIf { sizing.policyMultiplier < 1.0 },
            Reason.POLICY_LEVERAGE_CAP_APPLIED.name.takeIf {
                sizing.policyLeverageCap != null && sizing.adjustedMaxLeverage < input.requestedMaxLeverage
            },
            Reason.SAME_DIRECTION_EXPOSURE_REDUCED.name.takeIf { sizing.sameDirectionMultiplier < 1.0 },
        )

    fun assetMultiplier(
        symbol: String,
        targetAllocation: Double?,
        edgeSizing: EdgeSizing?,
        assetMultipliers: Map<String, Double>,
    ): Double =
        if (edgeSizing == null && targetAllocation == null) {
            valueForSymbol(symbol, assetMultipliers) ?: 1.0
        } else {
            1.0
        }

    fun policyMultiplier(
        edgeSizing: EdgeSizing?,
        policyKey: String?,
        policyMultipliers: Map<String, Double>,
    ): Double =
        if (edgeSizing == null) {
            policyKey?.let { policyMultipliers[it] } ?: 1.0
        } else {
            1.0
        }

    fun policyLeverageCap(
        edgeSizing: EdgeSizing?,
        policyKey: String?,
        policyMaxLeverage: Map<String, Double>,
    ): Double? =
        if (edgeSizing == null) {
            policyKey?.let { policyMaxLeverage[it] }
        } else {
            null
        }

    fun maxLeverage(
        edgeSizing: EdgeSizing?,
        policyLeverageCap: Double?,
        requestedMaxLeverage: Double,
    ): Double =
        edgeSizing?.maxLeverage
            ?: policyLeverageCap?.let { min(requestedMaxLeverage, it) }
            ?: requestedMaxLeverage

    fun sameDirectionMultiplier(
        sameDirectionExposure: Double,
        sameDirectionExposureMultiplier: Double,
    ): Double =
        if (sameDirectionExposure > EXPOSURE_EPSILON) {
            sameDirectionExposureMultiplier
        } else {
            1.0
        }
}

private fun valueForSymbol(
    symbol: String,
    values: Map<String, Double>,
): Double? {
    val normalizedSymbol = symbol.normalizedKey()
    val baseAsset = normalizedSymbol.normalizedBaseAssetKey()
    return values[normalizedSymbol] ?: values[baseAsset]
}

private fun String.normalizedKey(): String =
    uppercase()
        .replace("-", "")
        .replace("_", "")
        .replace("/", "")
        .replace(" ", "")

private fun String.normalizedPolicySizingKey(): String =
    when (val key = normalizedKey()) {
        "E" -> "ETHRBDBUYEARLYSTABILIZATIONREVERSAL"
        "ETHRBDESR" -> "ETHRBDBUYEARLYSTABILIZATIONREVERSAL"
        else -> key
    }

private fun String.normalizedBaseAssetKey(): String =
    when (val key = normalizedKey()) {
        "B" -> "BTC"
        "E" -> "ETH"
        "S" -> "SOL"
        "X" -> "XRP"
        else ->
            when {
                key.startsWith("BTC") -> "BTC"
                key.startsWith("ETH") -> "ETH"
                key.startsWith("SOL") -> "SOL"
                key.startsWith("XRP") -> "XRP"
                else -> key
            }
    }

private fun String.normalizedSignalKey(): String =
    when (val key = normalizedKey()) {
        "S", "SELL", "SHORT", "WOULDSELL" -> "WOULDSELL"
        "B", "BUY", "LONG", "WOULDBUY" -> "WOULDBUY"
        else -> key
    }

private fun String.normalizedRegimeKey(): String =
    when (val key = normalizedKey()) {
        "R" -> "RANGE"
        else -> key
    }

private fun String.normalizedRangeBiasKey(): String =
    when (val key = normalizedKey()) {
        "B", "RBD", "BEARISHDRIFT", "RANGEBEARISHDRIFT" -> "RANGEBEARISHDRIFT"
        "RANGEBOUNCE", "RB" -> "RANGEBOUNCE"
        "BUD", "RANGEBULLISHDRIFT", "BULLISHDRIFT" -> "RANGEBULLISHDRIFT"
        else -> key
    }

private fun String.normalizedV3VerdictKey(): String =
    when (val key = normalizedKey()) {
        "T", "TC" -> "TRADECLEAN"
        "N", "NWFT" -> "NOTRADEWEAKFOLLOWTHROUGH"
        else -> key
    }

private enum class Reason {
    DISABLED,
    APPROVED,
    ASSET_TARGET_ALLOCATION_APPLIED,
    ASSET_MULTIPLIER_APPLIED,
    POLICY_MULTIPLIER_APPLIED,
    POLICY_LEVERAGE_CAP_APPLIED,
    EDGE_SLICE_SIZING_APPLIED,
    SAME_DIRECTION_EXPOSURE_REDUCED,
    SAME_DIRECTION_EXPOSURE_CAP_REACHED,
    TOTAL_EXPOSURE_CAP_REACHED,
    INVALID_PORTFOLIO_VALUE,
    NON_POSITIVE_ADJUSTED_SIZE,
    ABSOLUTE_NOTIONAL_CAP_EXCEEDED,
}

private data class PolicySizing(
    val multiplier: Double,
    val maxLeverage: Double,
)

private data class ApprovedSizing(
    val baseAllocation: Double,
    val assetMultiplier: Double,
    val policyMultiplier: Double,
    val sameDirectionMultiplier: Double,
    val adjustedMaxLeverage: Double,
    val policyLeverageCap: Double?,
    val adjustedMaxNotionalEuro: Double,
) {
    val adjustedAllocation: Double
        get() = baseAllocation * assetMultiplier * policyMultiplier * sameDirectionMultiplier
}

private data class EdgeSizing(
    val key: String,
    val asset: String,
    val signal: String,
    val regime: String,
    val rangeBias: String,
    val minTrendStability: Double,
    val maxTrendStability: Double,
    val v3Verdict: String,
    val targetNotional: Double,
    val maxLeverage: Double,
) {
    fun matches(input: MultiAssetExposureAllocator.Input): Boolean {
        val trendStability = input.entryTrendStabilityScore ?: return false
        return input.symbol.normalizedKey().normalizedBaseAssetKey() == asset &&
            input.signal.name.normalizedSignalKey() == signal &&
            input.entryRegime?.normalizedRegimeKey() == regime &&
            input.entryRangeBias?.normalizedRangeBiasKey() == rangeBias &&
            input.entryConfidenceV3Verdict?.normalizedV3VerdictKey() == v3Verdict &&
            trendStability >= minTrendStability &&
            trendStability < maxTrendStability
    }
}

private const val EDGE_SIZING_PARTS = 9
