package com.banjii.bot.model

data class FuturesFundingRateSnapshotRecord(
    val snapshotId: String,
    val symbol: String,
    val productId: String,
    val executionMode: ExecutionMode,
    val fundingRatePercentPerHour: Double,
    val rawFundingRate: String,
    val fundingTime: String?,
    val fundingInterval: String?,
    val openInterest: String?,
    val indexPrice: Double?,
    val markPrice: Double?,
    val capturedAt: String,
)
