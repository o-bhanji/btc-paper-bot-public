package com.banjii.bot.model

import java.time.Instant

enum class FuturesOverlaySide {
    LONG,
    SHORT,
}

enum class FuturesOverlayExitReason {
    REGIME_INVALIDATION,
    DOWNSIDE_PRESSURE,
    TREND_RECOVERY,
    MAX_LOSS_CAP,
    STALE_POSITION,
    THESIS_INVALIDATION,
    QUALITY_INVALIDATION,
}

data class FuturesOverlayPosition(
    val symbol: String,
    val side: FuturesOverlaySide,
    val entryPrice: Double,
    val notionalUsd: Double,
    val leverage: Double,
    val marginUsd: Double,
    val strategyReason: String,
    val regimeAtEntry: MarketRegime,
    val qualityScoreAtEntry: Double?,
    val openedAt: Instant,
)

data class FuturesLifecycleConfig(
    val enabled: Boolean = false,
    val maxLossPercent: Double = 0.0,
    val maxHoldMinutes: Long = 0,
    val longInvalidationOnTrendDown: Boolean = true,
    val shortInvalidationOnTrendUp: Boolean = true,
)
