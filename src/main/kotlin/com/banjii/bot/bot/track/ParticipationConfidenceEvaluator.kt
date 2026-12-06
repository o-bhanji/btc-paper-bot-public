package com.banjii.bot.bot.track

import com.banjii.bot.config.AppConfig
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.persistence.FuturesLifecycleState

object ParticipationConfidenceEvaluator {
    enum class Band {
        STRONG,
        NEUTRAL,
        WEAK,
        COLLAPSE,
    }

    enum class ReasonCode {
        REGIME_ALIGNED_TREND,
        REGIME_RANGE_NEUTRAL,
        REGIME_HIGH_VOL_DEFENSIVE,
        REGIME_OPPOSITE_TREND,
        VOLATILITY_CLEAN,
        VOLATILITY_ELEVATED,
        VOLATILITY_STRESSED,
        PROTECTION_BOTH_PROGRESS_FLAGS,
        PROTECTION_SINGLE_PROGRESS_FLAG,
        PROTECTION_NOT_PROGRESSED,
        PROTECTION_STATE_MISSING,
        GIVEBACK_MINIMAL,
        GIVEBACK_ELEVATED,
        GIVEBACK_SEVERE,
        GIVEBACK_UNAVAILABLE,
    }

    data class Components(
        val regimeAlignmentScore: Double,
        val volatilityScore: Double,
        val protectionScore: Double,
        val givebackScore: Double,
    )

    data class Outcome(
        val score: Double,
        val band: Band,
        val components: Components,
        val reasons: List<ReasonCode>,
        val summary: String,
    )

    data class Input(
        val positionAmt: Double,
        val marketRegime: MarketRegime,
        val indicators: MarketIndicators,
        val latestPrice: Double,
        val lifecycleState: FuturesLifecycleState?,
        val config: AppConfig,
    )

    fun evaluate(input: Input): Outcome {
        val regimeAlignmentScore = regimeAlignmentScore(input.positionAmt, input.marketRegime)
        val volatilityScore = volatilityScore(input.indicators.volatilityPercent, input.config.volatilityThresholdPercent)
        val protectionScore = protectionScore(input.lifecycleState)
        val givebackScore = givebackScore(input.positionAmt, input.latestPrice, input.lifecycleState)
        val score =
            (regimeAlignmentScore * REGIME_ALIGNMENT_WEIGHT) +
                (volatilityScore * VOLATILITY_WEIGHT) +
                (protectionScore * PROTECTION_WEIGHT) +
                (givebackScore * GIVEBACK_WEIGHT)
        val normalizedScore = score.coerceIn(0.0, 100.0)
        val band =
            when {
                normalizedScore >= input.config.participationConfidenceStrongScore -> Band.STRONG
                normalizedScore <= input.config.participationConfidenceSoftCollapseScore -> Band.COLLAPSE
                normalizedScore < WEAK_UPPER_BOUND -> Band.WEAK
                else -> Band.NEUTRAL
            }
        val components =
            Components(
                regimeAlignmentScore = regimeAlignmentScore,
                volatilityScore = volatilityScore,
                protectionScore = protectionScore,
                givebackScore = givebackScore,
            )
        val reasons = deriveReasons(input, components)
        val summary =
            "score=${"%.1f".format(normalizedScore)}, band=${band.name}, " +
                "regime=${"%.1f".format(regimeAlignmentScore)}, " +
                "vol=${"%.1f".format(volatilityScore)}, " +
                "protection=${"%.1f".format(protectionScore)}, " +
                "giveback=${"%.1f".format(givebackScore)}, " +
                "reasons=${reasons.joinToString(",")}"
        return Outcome(score = normalizedScore, band = band, components = components, reasons = reasons, summary = summary)
    }

    private fun regimeAlignmentScore(
        positionAmt: Double,
        marketRegime: MarketRegime,
    ): Double {
        if (positionAmt > 0.0) {
            return when (marketRegime) {
                MarketRegime.TREND_UP -> 100.0
                MarketRegime.RANGE -> 58.0
                MarketRegime.HIGH_VOLATILITY -> 40.0
                MarketRegime.TREND_DOWN -> 20.0
            }
        }
        return when (marketRegime) {
            MarketRegime.TREND_DOWN -> 100.0
            MarketRegime.RANGE -> 58.0
            MarketRegime.HIGH_VOLATILITY -> 40.0
            MarketRegime.TREND_UP -> 20.0
        }
    }

    private fun volatilityScore(
        volatilityPercent: Double,
        thresholdPercent: Double,
    ): Double {
        if (thresholdPercent <= 0.0) return 50.0
        val pressureRatio = (volatilityPercent / thresholdPercent).coerceAtLeast(0.0)
        return when {
            pressureRatio <= 1.0 -> 100.0
            pressureRatio >= 2.0 -> 20.0
            else -> 100.0 - ((pressureRatio - 1.0) * 80.0)
        }
    }

    private fun protectionScore(state: FuturesLifecycleState?): Double {
        if (state == null) return 40.0
        val lifecycleMilestone = state.partialTpTaken || state.runnerProtectionActivated
        return when {
            lifecycleMilestone && state.stopMovedToProfitLock -> 75.0
            lifecycleMilestone || state.stopMovedToProfitLock -> 65.0
            else -> 45.0
        }
    }

    private fun givebackScore(
        positionAmt: Double,
        latestPrice: Double,
        state: FuturesLifecycleState?,
    ): Double {
        val bestFavorablePrice = state?.bestFavorablePrice ?: return 50.0
        if (positionAmt == 0.0 || latestPrice <= 0.0 || bestFavorablePrice <= 0.0) return 50.0
        val adverseGivebackPercent =
            when {
                positionAmt > 0.0 && latestPrice < bestFavorablePrice ->
                    ((bestFavorablePrice - latestPrice) / bestFavorablePrice) * 100.0
                positionAmt < 0.0 && latestPrice > bestFavorablePrice ->
                    ((latestPrice - bestFavorablePrice) / bestFavorablePrice) * 100.0
                else -> 0.0
            }
        return when {
            adverseGivebackPercent <= GIVEBACK_FLOOR_PCT -> 100.0
            adverseGivebackPercent >= GIVEBACK_CEIL_PCT -> 20.0
            else ->
                100.0 -
                    (((adverseGivebackPercent - GIVEBACK_FLOOR_PCT) / (GIVEBACK_CEIL_PCT - GIVEBACK_FLOOR_PCT)) * 80.0)
        }
    }

    private fun deriveReasons(
        input: Input,
        components: Components,
    ): List<ReasonCode> {
        val regimeReason =
            if (isAlignedTrend(input.positionAmt, input.marketRegime)) {
                ReasonCode.REGIME_ALIGNED_TREND
            } else {
                when (input.marketRegime) {
                    MarketRegime.RANGE -> ReasonCode.REGIME_RANGE_NEUTRAL
                    MarketRegime.HIGH_VOLATILITY -> ReasonCode.REGIME_HIGH_VOL_DEFENSIVE
                    MarketRegime.TREND_UP, MarketRegime.TREND_DOWN -> ReasonCode.REGIME_OPPOSITE_TREND
                }
            }
        val volatilityReason =
            when {
                components.volatilityScore >= 90.0 -> ReasonCode.VOLATILITY_CLEAN
                components.volatilityScore >= 50.0 -> ReasonCode.VOLATILITY_ELEVATED
                else -> ReasonCode.VOLATILITY_STRESSED
            }
        val protectionReason =
            when {
                input.lifecycleState == null -> ReasonCode.PROTECTION_STATE_MISSING
                hasLifecycleMilestone(input.lifecycleState) && input.lifecycleState.stopMovedToProfitLock ->
                    ReasonCode.PROTECTION_BOTH_PROGRESS_FLAGS
                hasLifecycleMilestone(input.lifecycleState) || input.lifecycleState.stopMovedToProfitLock ->
                    ReasonCode.PROTECTION_SINGLE_PROGRESS_FLAG
                else -> ReasonCode.PROTECTION_NOT_PROGRESSED
            }
        val givebackReason =
            when {
                input.lifecycleState?.bestFavorablePrice == null || input.latestPrice <= 0.0 -> ReasonCode.GIVEBACK_UNAVAILABLE
                components.givebackScore >= 90.0 -> ReasonCode.GIVEBACK_MINIMAL
                components.givebackScore >= 50.0 -> ReasonCode.GIVEBACK_ELEVATED
                else -> ReasonCode.GIVEBACK_SEVERE
            }
        return listOf(regimeReason, volatilityReason, protectionReason, givebackReason)
    }

    private fun isAlignedTrend(
        positionAmt: Double,
        marketRegime: MarketRegime,
    ): Boolean =
        (positionAmt > 0.0 && marketRegime == MarketRegime.TREND_UP) ||
            (positionAmt < 0.0 && marketRegime == MarketRegime.TREND_DOWN)

    private fun hasLifecycleMilestone(state: FuturesLifecycleState): Boolean {
        return state.partialTpTaken || state.runnerProtectionActivated
    }

    private const val REGIME_ALIGNMENT_WEIGHT = 0.45
    private const val VOLATILITY_WEIGHT = 0.25
    private const val PROTECTION_WEIGHT = 0.10
    private const val GIVEBACK_WEIGHT = 0.20
    private const val WEAK_UPPER_BOUND = 65.0
    private const val GIVEBACK_FLOOR_PCT = 0.2
    private const val GIVEBACK_CEIL_PCT = 1.2
}
