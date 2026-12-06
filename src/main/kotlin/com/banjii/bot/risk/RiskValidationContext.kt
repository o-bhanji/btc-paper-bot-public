package com.banjii.bot.risk

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.TradeSignal
import java.time.Instant

data class RiskValidationContext(
    val signal: TradeSignal,
    val regime: MarketRegime,
    val rangeBias: RangeBias? = null,
    val indicators: MarketIndicators,
    val portfolio: PaperPortfolio,
    val latestPrice: Double,
    val latestApprovedBuy: DecisionRecord? = null,
    val latestApprovedTrendUpBuy: DecisionRecord? = null,
    val latestApprovedTrendEpisodeBuy: DecisionRecord? = null,
    val latestApprovedTrendCampaignBuy: DecisionRecord? = null,
    val latestApprovedSell: DecisionRecord? = null,
    val tradeFailureMemory: TradeFailureMemory? = null,
    val trendUpStreak: Int = 0,
    val currentTimestamp: Instant = Instant.now(),
)
