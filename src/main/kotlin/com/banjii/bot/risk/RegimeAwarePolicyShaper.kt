package com.banjii.bot.risk

import kotlin.math.max
import kotlin.math.min

class RegimeAwarePolicyShaper {
    fun shape(
        context: PolicyContext,
        config: RegimeAwarePolicyConfig,
        previousState: PolicyState,
    ): Triple<PolicyAdjustments, PolicyTrace, PolicyState> {
        val volatilityPressure = scaled01(context.volatilityPercent, config.volatilityPressureAtPercent)
        val trendInstabilityPressure =
            scaled01(
                value = max(0, config.trendInstabilityAtStreak - context.trendUpStreak).toDouble(),
                fullPressureAt = config.trendInstabilityAtStreak.toDouble(),
            )
        val smaDislocationPressure = scaled01(context.sma20PremiumPercent, config.smaDislocationAtPercent)
        val downsidePressure =
            scaled01(
                context.recentRejectedSellCount.toDouble(),
                config.downsidePressureAtRejectedSells.toDouble(),
            )

        val rawPressure =
            clamp01(
                (volatilityPressure * config.volatilityWeight) +
                    (trendInstabilityPressure * config.trendInstabilityWeight) +
                    (smaDislocationPressure * config.smaDislocationWeight) +
                    (downsidePressure * config.downsideWeight),
            )

        val usedFastAttack = rawPressure >= previousState.effectivePressure
        val effectivePressure =
            if (usedFastAttack) {
                rawPressure
            } else {
                max(rawPressure, previousState.effectivePressure - config.pressureDecayPerCycle)
            }

        val adjustments =
            PolicyAdjustments(
                exposureCapMultiplier = 1.0 - (config.maxExposureCapTightening * effectivePressure),
                sellCooldownMultiplier = 1.0 + (config.maxSellCooldownIncrease * effectivePressure),
                buyCooldownMultiplier = 1.0 + (config.maxBuyCooldownIncrease * effectivePressure),
                trendStabilityMinScoreOffset = config.maxTrendStabilityScoreIncrease * effectivePressure,
            )

        val trace =
            PolicyTrace(
                volatilityPressure = volatilityPressure,
                trendInstabilityPressure = trendInstabilityPressure,
                smaDislocationPressure = smaDislocationPressure,
                downsidePressure = downsidePressure,
                rawPressure = rawPressure,
                effectivePressure = effectivePressure,
                usedFastAttack = usedFastAttack,
            )

        return Triple(adjustments, trace, PolicyState(effectivePressure))
    }

    private fun scaled01(
        value: Double,
        fullPressureAt: Double,
    ): Double = clamp01(if (fullPressureAt <= 0.0) 0.0 else value / fullPressureAt)

    private fun clamp01(value: Double): Double = min(1.0, max(0.0, value))
}
