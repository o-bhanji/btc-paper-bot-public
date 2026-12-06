package com.banjii.bot.config

data class ReportingConfig(
    val canaryMonitoringWindowHours: Long = 24L,
    val canaryMaxExpectedDailyTrades: Int = 8,
    val canaryMaxExpectedExposurePercent: Double = 75.0,
)
