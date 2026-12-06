package com.banjii.bot.config

import com.banjii.bot.model.RuntimeDefaults

data class StrategyConfig(
    val strategyVersion: String = RuntimeDefaults.STRATEGY_V1_2,
    val experimentName: String? = null,
    val strategyRouterEnabled: Boolean = false,
    val tradeAllocationPercent: Double,
    val trendUpStrategyAllocationPercent: Double,
    val trendUpMaxSmaPremiumPercent: Double,
    val trendUpTargetBtcExposurePercent: Double,
)
