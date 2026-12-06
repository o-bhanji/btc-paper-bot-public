package com.banjii.bot.config

data class FuturesInitialStopConfig(
    val enabled: Boolean = false,
    val rangeNeutralLowerEdgeBuyStopLossPercent: Double = 0.8,
    val rangeDriftReversalStopLossPercent: Double = 0.75,
    val rangeDriftContinuationStopLossPercent: Double = 0.9,
    val ethBullishDriftBuyWeakFollowThroughProbationStopLossPercent: Double = 0.6,
    /**
     * Applies [rangeDriftContinuationStopLossPercent] to bullish-drift buys, the mirror of the
     * bearish-drift sell that already gets it. Off means those entries keep falling through to the
     * default stop. Temporary: delete once the branch is unconditional.
     */
    val bullishDriftBuyContinuationEnabled: Boolean = false,
)
