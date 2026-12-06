package com.banjii.bot.risk

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.ExposureModel
import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.model.RiskDecision
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.strategy.TrendEpisodeReasons
import java.time.Duration
import java.time.Instant
import java.util.Locale

private const val PERCENT_SCALE = 100.0

class RiskEngine(
    private val trendStabilityConfig: TrendStabilityConfig = TrendStabilityConfig(),
    private val trendStabilityScorer: TrendStabilityScorer = TrendStabilityScorer(trendStabilityConfig),
) {
    fun validate(
        context: RiskValidationContext,
        config: RiskEngineConfig = RiskEngineConfig(),
    ): RiskDecision {
        val signal = context.signal
        val currentExposurePercent = btcExposurePercent(context.portfolio)
        val dynamicTargetExposurePercent =
            targetExposurePercent(
                regime = context.regime,
                rangeTargetBtcExposurePercent = config.rangeTargetBtcExposurePercent,
                trendUpTargetBtcExposurePercent = config.trendUpTargetBtcExposurePercent,
                trendDownTargetBtcExposurePercent = config.trendDownTargetBtcExposurePercent,
                highVolatilityTargetBtcExposurePercent = config.highVolatilityTargetBtcExposurePercent,
                fallbackTargetBtcExposurePercent = config.targetBtcExposurePercent,
            )
        val effectiveBuyThresholdPercent =
            if (config.exposureBandModelEnabled) {
                minOf(
                    dynamicTargetExposurePercent + bandBuyOffsetForRegime(config, context.regime),
                    config.absoluteMaxBtcExposurePercent,
                )
            } else {
                minOf(
                    dynamicTargetExposurePercent + adaptiveBuyThresholdOffset(config),
                    config.absoluteMaxBtcExposurePercent,
                )
            }
        val effectiveSellThresholdPercent =
            if (config.exposureBandModelEnabled) {
                dynamicTargetExposurePercent + bandSellOffsetForRegime(config, context.regime)
            } else {
                dynamicTargetExposurePercent + config.exposureBufferPercent + adaptiveSellThresholdOffset(config)
            }

        return when {
            signal == TradeSignal.HOLD ->
                RiskDecision(
                    approved = false,
                    reason = "No trade signal generated",
                )
            signal == TradeSignal.PAUSE_GRID ->
                RiskDecision(
                    approved = false,
                    reason = "Grid paused due to market regime",
                )
            signal == TradeSignal.WOULD_BUY &&
                config.longNeutralBiasOnlyEnabled &&
                context.rangeBias != RangeBias.RANGE_NEUTRAL ->
                RiskDecision(
                    approved = false,
                    reason = "Long blocked: range bias ${context.rangeBias?.name ?: "UNKNOWN"} is not RANGE_NEUTRAL",
                )
            signal == TradeSignal.WOULD_SELL &&
                context.portfolio.btcBalance <= 0.0 &&
                !config.futuresAllowShortFromFlat ->
                RiskDecision(
                    approved = false,
                    reason = "Cannot sell because simulated BTC balance is zero",
                )
            signal == TradeSignal.WOULD_SELL &&
                context.portfolio.btcBalance <= 0.0 &&
                config.futuresAllowShortFromFlat &&
                context.regime == MarketRegime.HIGH_VOLATILITY ->
                RiskDecision(
                    approved = false,
                    reason = "Volatility too high",
                )
            signal == TradeSignal.WOULD_SELL &&
                context.portfolio.btcBalance <= 0.0 &&
                config.futuresAllowShortFromFlat &&
                context.indicators.volatilityPercent > config.volatilityThresholdPercent ->
                RiskDecision(
                    approved = false,
                    reason = "Volatility exceeds risk threshold",
                )
            signal == TradeSignal.WOULD_SELL &&
                context.portfolio.btcBalance <= 0.0 &&
                config.futuresAllowShortFromFlat &&
                isCooldownActive(
                    latestApprovedRecord = context.latestApprovedSell,
                    cooldownMinutes = config.sellCooldownMinutes,
                    currentTimestamp = context.currentTimestamp,
                ) ->
                RiskDecision(
                    approved = false,
                    reason = "Sell cooldown active",
                )
            signal == TradeSignal.WOULD_SELL &&
                context.portfolio.btcBalance <= 0.0 &&
                config.futuresAllowShortFromFlat &&
                isFailedShortThesisCooldownActive(
                    tradeFailureMemory = context.tradeFailureMemory,
                    cooldownMinutes = config.sellCooldownMinutes,
                    currentTimestamp = context.currentTimestamp,
                ) ->
                RiskDecision(
                    approved = false,
                    reason = "Recent failed short thesis cooldown active",
                )
            signal == TradeSignal.WOULD_SELL &&
                context.portfolio.btcBalance <= 0.0 &&
                config.futuresAllowShortFromFlat &&
                isBullishRangeFuturesShortBlocked(
                    regime = context.regime,
                    rangeBias = context.rangeBias,
                ) ->
                RiskDecision(
                    approved = false,
                    reason =
                        bullishRangeFuturesShortBlockedReason(
                            rangeBias = context.rangeBias,
                        ),
                )
            signal == TradeSignal.WOULD_SELL &&
                context.portfolio.btcBalance <= 0.0 &&
                config.futuresAllowShortFromFlat ->
                RiskDecision(
                    approved = true,
                    reason = "Signal approved by risk engine (futures sell with shorting enabled)",
                )
            signal == TradeSignal.WOULD_SELL &&
                isRangeSellInTrendUpRetentionBand(
                    regime = context.regime,
                    latestPrice = context.latestPrice,
                    sma20 = context.indicators.sma20,
                    currentExposurePercent = currentExposurePercent,
                    latestApprovedTrendUpBuy = context.latestApprovedTrendCampaignBuy,
                    trendUpExposureRetentionEnabled = config.trendCampaignRetentionEnabled,
                    trendUpRetentionWindowMinutes = config.trendCampaignRetentionWindowMinutes,
                    trendUpRetentionFloorPercent = config.trendCampaignRetentionFloorPercent,
                    trendUpRetentionAllowSellAbovePercent = config.trendCampaignRetentionAllowSellAbovePercent,
                    trendUpRetentionRequireAboveSma20 = config.trendUpRetentionRequireAboveSma20,
                    trendUpRetentionMaxSmaBreakPercent = config.trendUpRetentionMaxSmaBreakPercent,
                    currentTimestamp = context.currentTimestamp,
                    requiredStrategyReason = TrendEpisodeReasons.CAMPAIGN_INITIAL_ACCUMULATION,
                ) ->
                RiskDecision(
                    approved = true,
                    reason = TrendEpisodeReasons.CAMPAIGN_PARTIAL_SELL,
                    tradeAllocationPercentOverride = config.trendCampaignPartialSellAllocationPercent,
                )
            signal == TradeSignal.WOULD_SELL &&
                isRangeSellInTrendUpRetentionBand(
                    regime = context.regime,
                    latestPrice = context.latestPrice,
                    sma20 = context.indicators.sma20,
                    currentExposurePercent = currentExposurePercent,
                    latestApprovedTrendUpBuy = context.latestApprovedTrendEpisodeBuy,
                    trendUpExposureRetentionEnabled = config.trendEpisodeRetentionEnabled,
                    trendUpRetentionWindowMinutes = config.trendEpisodeRetentionWindowMinutes,
                    trendUpRetentionFloorPercent = config.trendEpisodeRetentionFloorPercent,
                    trendUpRetentionAllowSellAbovePercent = config.trendEpisodeRetentionAllowSellAbovePercent,
                    trendUpRetentionRequireAboveSma20 = config.trendUpRetentionRequireAboveSma20,
                    trendUpRetentionMaxSmaBreakPercent = config.trendUpRetentionMaxSmaBreakPercent,
                    currentTimestamp = context.currentTimestamp,
                    requiredStrategyReason = TrendEpisodeReasons.INITIAL_ACCUMULATION,
                ) ->
                RiskDecision(
                    approved = true,
                    reason = TrendEpisodeReasons.PARTIAL_SELL,
                    tradeAllocationPercentOverride = config.trendEpisodePartialSellAllocationPercent,
                )
            signal == TradeSignal.WOULD_SELL &&
                isRangeSellInTrendUpRetentionBand(
                    regime = context.regime,
                    latestPrice = context.latestPrice,
                    sma20 = context.indicators.sma20,
                    currentExposurePercent = currentExposurePercent,
                    latestApprovedTrendUpBuy = context.latestApprovedTrendUpBuy,
                    trendUpExposureRetentionEnabled = config.trendUpExposureRetentionEnabled,
                    trendUpRetentionWindowMinutes = config.trendUpRetentionWindowMinutes,
                    trendUpRetentionFloorPercent = config.trendUpRetentionFloorPercent,
                    trendUpRetentionAllowSellAbovePercent = config.trendUpRetentionAllowSellAbovePercent,
                    trendUpRetentionRequireAboveSma20 = config.trendUpRetentionRequireAboveSma20,
                    trendUpRetentionMaxSmaBreakPercent = config.trendUpRetentionMaxSmaBreakPercent,
                    currentTimestamp = context.currentTimestamp,
                    requiredStrategyReason = null,
                ) &&
                config.trendUpRetentionPartialSellEnabled ->
                RiskDecision(
                    approved = true,
                    reason = "Range sell reduced by trend-up exposure retention",
                    tradeAllocationPercentOverride = config.trendUpRetentionPartialSellAllocationPercent,
                )
            signal == TradeSignal.WOULD_SELL &&
                isRangeSellInTrendUpRetentionBand(
                    regime = context.regime,
                    latestPrice = context.latestPrice,
                    sma20 = context.indicators.sma20,
                    currentExposurePercent = currentExposurePercent,
                    latestApprovedTrendUpBuy = context.latestApprovedTrendUpBuy,
                    trendUpExposureRetentionEnabled = config.trendUpExposureRetentionEnabled,
                    trendUpRetentionWindowMinutes = config.trendUpRetentionWindowMinutes,
                    trendUpRetentionFloorPercent = config.trendUpRetentionFloorPercent,
                    trendUpRetentionAllowSellAbovePercent = config.trendUpRetentionAllowSellAbovePercent,
                    trendUpRetentionRequireAboveSma20 = config.trendUpRetentionRequireAboveSma20,
                    trendUpRetentionMaxSmaBreakPercent = config.trendUpRetentionMaxSmaBreakPercent,
                    currentTimestamp = context.currentTimestamp,
                    requiredStrategyReason = null,
                ) ->
                RiskDecision(
                    approved = false,
                    reason = "Range sell suppressed by trend-up exposure retention",
                )
            signal == TradeSignal.WOULD_SELL &&
                currentExposurePercent <= effectiveSellThresholdPercent ->
                RiskDecision(
                    approved = false,
                    reason =
                        dynamicSellThresholdReason(
                            currentExposurePercent = currentExposurePercent,
                            targetExposurePercent = dynamicTargetExposurePercent,
                            effectiveSellThresholdPercent = effectiveSellThresholdPercent,
                            exposureBufferPercent = config.exposureBufferPercent,
                            adaptiveSellThresholdOffsetPercent = adaptiveSellThresholdOffset(config),
                            bandModelEnabled = config.exposureBandModelEnabled,
                            bandSellThresholdOffsetPercent = bandSellOffsetForRegime(config, context.regime),
                            regime = context.regime,
                        ),
                )
            signal == TradeSignal.WOULD_SELL &&
                isCooldownActive(
                    latestApprovedRecord = context.latestApprovedSell,
                    cooldownMinutes = config.sellCooldownMinutes,
                    currentTimestamp = context.currentTimestamp,
                )
            ->
                RiskDecision(
                    approved = false,
                    reason = "Sell cooldown active",
                )
            signal == TradeSignal.WOULD_SELL ->
                RiskDecision(
                    approved = true,
                    reason = "Signal approved by risk engine",
                )
            signal == TradeSignal.WOULD_BUY && currentExposurePercent >= config.absoluteMaxBtcExposurePercent ->
                RiskDecision(
                    approved = false,
                    reason =
                        absoluteMaxThresholdReason(
                            currentExposurePercent = currentExposurePercent,
                            absoluteMaxBtcExposurePercent = config.absoluteMaxBtcExposurePercent,
                            regime = context.regime,
                        ),
                )
            signal == TradeSignal.WOULD_BUY && currentExposurePercent >= effectiveBuyThresholdPercent ->
                RiskDecision(
                    approved = false,
                    reason =
                        dynamicBuyThresholdReason(
                            currentExposurePercent = currentExposurePercent,
                            targetExposurePercent = dynamicTargetExposurePercent,
                            effectiveBuyThresholdPercent = effectiveBuyThresholdPercent,
                            absoluteMaxBtcExposurePercent = config.absoluteMaxBtcExposurePercent,
                            regime = context.regime,
                        ),
                )
            signal == TradeSignal.WOULD_BUY &&
                isBearishRangeBuyFreshSetupResetBlocked(
                    context = context,
                    config = config,
                ) ->
                RiskDecision(
                    approved = false,
                    reason =
                        bearishRangeBuyFreshSetupResetReason(
                            context = context,
                            config = config,
                        ),
                )
            signal == TradeSignal.WOULD_BUY &&
                isFailedLongThesisCooldownActive(
                    tradeFailureMemory = context.tradeFailureMemory,
                    cooldownMinutes =
                        buyCooldownMinutesForRegime(
                            regime = context.regime,
                            buyCooldownMinutes = config.buyCooldownMinutes,
                            trendUpCooldownMinutes = config.trendUpCooldownMinutes,
                        ),
                    currentTimestamp = context.currentTimestamp,
                ) ->
                RiskDecision(
                    approved = false,
                    reason = "Recent failed long thesis cooldown active",
                )
            signal == TradeSignal.WOULD_BUY &&
                isTrendStabilityGuardBlocked(
                    regime = context.regime,
                    rangeBias = context.rangeBias,
                    indicators = context.indicators,
                    latestPrice = context.latestPrice,
                    trendUpStreak = context.trendUpStreak,
                ) ->
                RiskDecision(
                    approved = false,
                    reason =
                        trendStabilityGuardReason(
                            indicators = context.indicators,
                            latestPrice = context.latestPrice,
                            trendUpStreak = context.trendUpStreak,
                            rangeBias = context.rangeBias,
                        ),
                )
            context.regime == MarketRegime.HIGH_VOLATILITY ->
                RiskDecision(
                    approved = false,
                    reason = "Volatility too high",
                )
            context.indicators.volatilityPercent > config.volatilityThresholdPercent ->
                RiskDecision(
                    approved = false,
                    reason = "Volatility exceeds risk threshold",
                )
            signal == TradeSignal.WOULD_BUY &&
                isBuyCooldownActive(
                    latestApprovedBuy = context.latestApprovedBuy,
                    buyCooldownMinutes =
                        buyCooldownMinutesForRegime(
                            regime = context.regime,
                            buyCooldownMinutes = config.buyCooldownMinutes,
                            trendUpCooldownMinutes = config.trendUpCooldownMinutes,
                        ),
                    currentTimestamp = context.currentTimestamp,
                )
            ->
                RiskDecision(
                    approved = false,
                    reason =
                        if (context.regime == MarketRegime.TREND_UP) {
                            "Trend-up buy cooldown active"
                        } else {
                            "Buy cooldown active"
                        },
                )
            signal == TradeSignal.WOULD_BUY &&
                isTrendStabilityBuyChallengerEligible(
                    regime = context.regime,
                    rangeBias = context.rangeBias,
                    indicators = context.indicators,
                    latestPrice = context.latestPrice,
                    trendUpStreak = context.trendUpStreak,
                ) ->
                RiskDecision(
                    approved = true,
                    reason =
                        trendStabilityBuyChallengerReason(
                            indicators = context.indicators,
                            latestPrice = context.latestPrice,
                            trendUpStreak = context.trendUpStreak,
                            rangeBias = context.rangeBias,
                        ),
                )
            else ->
                RiskDecision(
                    approved = true,
                    reason = "Signal approved by risk engine",
                )
        }
    }

    fun validate(
        signal: TradeSignal,
        regime: MarketRegime,
        rangeBias: RangeBias? = null,
        indicators: MarketIndicators,
        portfolio: PaperPortfolio,
        latestPrice: Double = portfolio.lastPrice,
        volatilityThresholdPercent: Double = 3.0,
        latestApprovedBuy: DecisionRecord? = null,
        latestApprovedTrendUpBuy: DecisionRecord? = null,
        latestApprovedTrendEpisodeBuy: DecisionRecord? = null,
        latestApprovedTrendCampaignBuy: DecisionRecord? = null,
        latestApprovedSell: DecisionRecord? = null,
        latestRegimeInvalidationClose: DecisionRecord? = null,
        tradeFailureMemory: TradeFailureMemory? = null,
        buyCooldownMinutes: Long = 60,
        bearishRangeBuyFreshSetupResetEnabled: Boolean = false,
        bearishRangeBuyFreshSetupResetMinLossPercent: Double =
            DEFAULT_BEARISH_RANGE_BUY_FRESH_SETUP_RESET_MIN_LOSS_PERCENT,
        trendUpCooldownMinutes: Long = 240,
        targetBtcExposurePercent: Double = 50.0,
        sellCooldownMinutes: Long = 60,
        rangeTargetBtcExposurePercent: Double = 55.0,
        trendUpTargetBtcExposurePercent: Double = 70.0,
        trendDownTargetBtcExposurePercent: Double = 35.0,
        highVolatilityTargetBtcExposurePercent: Double = 25.0,
        exposureBufferPercent: Double = 5.0,
        absoluteMaxBtcExposurePercent: Double = 85.0,
        trendUpExposureRetentionEnabled: Boolean = false,
        trendUpRetentionPartialSellEnabled: Boolean = true,
        trendUpRetentionPartialSellAllocationPercent: Double = 5.0,
        trendUpRetentionWindowMinutes: Long = 1440,
        trendUpRetentionFloorPercent: Double = 60.0,
        trendUpRetentionAllowSellAbovePercent: Double = 70.0,
        trendUpRetentionRequireAboveSma20: Boolean = true,
        trendUpRetentionMaxSmaBreakPercent: Double = 1.0,
        trendEpisodeRetentionEnabled: Boolean = false,
        trendEpisodePartialSellAllocationPercent: Double = 3.0,
        trendEpisodeRetentionWindowMinutes: Long = 1440,
        trendEpisodeRetentionFloorPercent: Double = 60.0,
        trendEpisodeRetentionAllowSellAbovePercent: Double = 70.0,
        trendCampaignRetentionEnabled: Boolean = false,
        trendCampaignPartialSellAllocationPercent: Double = 3.0,
        trendCampaignRetentionWindowMinutes: Long = 1440,
        trendCampaignRetentionFloorPercent: Double = 60.0,
        trendCampaignRetentionAllowSellAbovePercent: Double = 70.0,
        futuresAllowShortFromFlat: Boolean = false,
        currentTimestamp: Instant = Instant.now(),
    ): RiskDecision =
        validate(
            context =
                RiskValidationContext(
                    signal = signal,
                    regime = regime,
                    rangeBias = rangeBias,
                    indicators = indicators,
                    portfolio = portfolio,
                    latestPrice = latestPrice,
                    latestApprovedBuy = latestApprovedBuy,
                    latestApprovedTrendUpBuy = latestApprovedTrendUpBuy,
                    latestApprovedTrendEpisodeBuy = latestApprovedTrendEpisodeBuy,
                    latestApprovedTrendCampaignBuy = latestApprovedTrendCampaignBuy,
                    latestApprovedSell = latestApprovedSell,
                    tradeFailureMemory =
                        tradeFailureMemory
                            ?: TradeFailureMemoryEvaluator.latest(
                                listOfNotNull(latestRegimeInvalidationClose),
                            ),
                    trendUpStreak = 0,
                    currentTimestamp = currentTimestamp,
                ),
            config =
                RiskEngineConfig(
                    volatilityThresholdPercent = volatilityThresholdPercent,
                    buyCooldownMinutes = buyCooldownMinutes,
                    bearishRangeBuyFreshSetupResetEnabled = bearishRangeBuyFreshSetupResetEnabled,
                    bearishRangeBuyFreshSetupResetMinLossPercent = bearishRangeBuyFreshSetupResetMinLossPercent,
                    trendUpCooldownMinutes = trendUpCooldownMinutes,
                    targetBtcExposurePercent = targetBtcExposurePercent,
                    sellCooldownMinutes = sellCooldownMinutes,
                    rangeTargetBtcExposurePercent = rangeTargetBtcExposurePercent,
                    trendUpTargetBtcExposurePercent = trendUpTargetBtcExposurePercent,
                    trendDownTargetBtcExposurePercent = trendDownTargetBtcExposurePercent,
                    highVolatilityTargetBtcExposurePercent = highVolatilityTargetBtcExposurePercent,
                    exposureBufferPercent = exposureBufferPercent,
                    absoluteMaxBtcExposurePercent = absoluteMaxBtcExposurePercent,
                    trendUpExposureRetentionEnabled = trendUpExposureRetentionEnabled,
                    trendUpRetentionPartialSellEnabled = trendUpRetentionPartialSellEnabled,
                    trendUpRetentionPartialSellAllocationPercent = trendUpRetentionPartialSellAllocationPercent,
                    trendUpRetentionWindowMinutes = trendUpRetentionWindowMinutes,
                    trendUpRetentionFloorPercent = trendUpRetentionFloorPercent,
                    trendUpRetentionAllowSellAbovePercent = trendUpRetentionAllowSellAbovePercent,
                    trendUpRetentionRequireAboveSma20 = trendUpRetentionRequireAboveSma20,
                    trendUpRetentionMaxSmaBreakPercent = trendUpRetentionMaxSmaBreakPercent,
                    trendEpisodeRetentionEnabled = trendEpisodeRetentionEnabled,
                    trendEpisodePartialSellAllocationPercent = trendEpisodePartialSellAllocationPercent,
                    trendEpisodeRetentionWindowMinutes = trendEpisodeRetentionWindowMinutes,
                    trendEpisodeRetentionFloorPercent = trendEpisodeRetentionFloorPercent,
                    trendEpisodeRetentionAllowSellAbovePercent = trendEpisodeRetentionAllowSellAbovePercent,
                    trendCampaignRetentionEnabled = trendCampaignRetentionEnabled,
                    trendCampaignPartialSellAllocationPercent = trendCampaignPartialSellAllocationPercent,
                    trendCampaignRetentionWindowMinutes = trendCampaignRetentionWindowMinutes,
                    trendCampaignRetentionFloorPercent = trendCampaignRetentionFloorPercent,
                    trendCampaignRetentionAllowSellAbovePercent = trendCampaignRetentionAllowSellAbovePercent,
                    futuresAllowShortFromFlat = futuresAllowShortFromFlat,
                ),
        )

    private fun btcExposurePercent(portfolio: PaperPortfolio): Double {
        return ExposureModel.baseAssetExposurePercent(
            baseAssetBalance = portfolio.btcBalance,
            baseAssetPriceInQuote = portfolio.lastPrice,
            totalPortfolioValueInQuote = portfolio.portfolioValue,
        )
    }

    private fun formatPercent(value: Double): String = String.format(Locale.US, "%.1f", value)

    private fun adaptiveBuyThresholdOffset(config: RiskEngineConfig): Double =
        if (config.adaptiveExposureGeometryEnabled) config.adaptiveBuyThresholdOffsetPercent else 0.0

    private fun adaptiveSellThresholdOffset(config: RiskEngineConfig): Double =
        if (config.adaptiveExposureGeometryEnabled) config.adaptiveSellThresholdOffsetPercent else 0.0

    private fun bandBuyOffsetForRegime(
        config: RiskEngineConfig,
        regime: MarketRegime,
    ): Double =
        when (regime) {
            MarketRegime.RANGE -> config.exposureBandRangeBuyThresholdOffsetPercent
            MarketRegime.TREND_UP -> config.exposureBandTrendUpBuyThresholdOffsetPercent
            MarketRegime.TREND_DOWN -> config.exposureBandTrendDownBuyThresholdOffsetPercent
            MarketRegime.HIGH_VOLATILITY -> config.exposureBandHighVolBuyThresholdOffsetPercent
        } ?: config.exposureBandBuyThresholdOffsetPercent

    private fun bandSellOffsetForRegime(
        config: RiskEngineConfig,
        regime: MarketRegime,
    ): Double =
        when (regime) {
            MarketRegime.RANGE -> config.exposureBandRangeSellThresholdOffsetPercent
            MarketRegime.TREND_UP -> config.exposureBandTrendUpSellThresholdOffsetPercent
            MarketRegime.TREND_DOWN -> config.exposureBandTrendDownSellThresholdOffsetPercent
            MarketRegime.HIGH_VOLATILITY -> config.exposureBandHighVolSellThresholdOffsetPercent
        } ?: config.exposureBandSellThresholdOffsetPercent

    private fun targetExposurePercent(
        regime: MarketRegime,
        rangeTargetBtcExposurePercent: Double,
        trendUpTargetBtcExposurePercent: Double,
        trendDownTargetBtcExposurePercent: Double,
        highVolatilityTargetBtcExposurePercent: Double,
        fallbackTargetBtcExposurePercent: Double,
    ): Double =
        when (regime) {
            MarketRegime.RANGE -> rangeTargetBtcExposurePercent
            MarketRegime.TREND_UP -> trendUpTargetBtcExposurePercent
            MarketRegime.TREND_DOWN -> trendDownTargetBtcExposurePercent
            MarketRegime.HIGH_VOLATILITY -> highVolatilityTargetBtcExposurePercent
        }.takeIf { it > 0.0 } ?: fallbackTargetBtcExposurePercent

    private fun dynamicBuyThresholdReason(
        currentExposurePercent: Double,
        targetExposurePercent: Double,
        effectiveBuyThresholdPercent: Double,
        absoluteMaxBtcExposurePercent: Double,
        regime: MarketRegime,
    ): String =
        "BTC exposure exceeds dynamic buy threshold " +
            "(current=${formatPercent(currentExposurePercent)}%, " +
            "target=${formatPercent(targetExposurePercent)}%, " +
            "threshold=${formatPercent(effectiveBuyThresholdPercent)}%, " +
            "absoluteMax=${formatPercent(absoluteMaxBtcExposurePercent)}%, " +
            "regime=${regime.name})"

    private fun dynamicSellThresholdReason(
        currentExposurePercent: Double,
        targetExposurePercent: Double,
        effectiveSellThresholdPercent: Double,
        exposureBufferPercent: Double,
        adaptiveSellThresholdOffsetPercent: Double,
        bandModelEnabled: Boolean,
        bandSellThresholdOffsetPercent: Double,
        regime: MarketRegime,
    ): String =
        "BTC exposure below dynamic sell threshold " +
            "(current=${formatPercent(currentExposurePercent)}%, " +
            "target=${formatPercent(targetExposurePercent)}%, " +
            "threshold=${formatPercent(effectiveSellThresholdPercent)}%, " +
            "buffer=${formatPercent(exposureBufferPercent)}%, " +
            "adaptiveSellOffset=${formatPercent(adaptiveSellThresholdOffsetPercent)}%, " +
            "bandModelEnabled=$bandModelEnabled, " +
            "bandSellOffset=${formatPercent(bandSellThresholdOffsetPercent)}%, " +
            "regime=${regime.name})"

    private fun absoluteMaxThresholdReason(
        currentExposurePercent: Double,
        absoluteMaxBtcExposurePercent: Double,
        regime: MarketRegime,
    ): String =
        "BTC exposure exceeds absolute max threshold " +
            "(current=${formatPercent(currentExposurePercent)}%, " +
            "absoluteMax=${formatPercent(absoluteMaxBtcExposurePercent)}%, " +
            "regime=${regime.name})"

    private fun isBuyCooldownActive(
        latestApprovedBuy: DecisionRecord?,
        buyCooldownMinutes: Long,
        currentTimestamp: Instant,
    ): Boolean =
        isCooldownActive(
            latestApprovedRecord = latestApprovedBuy,
            cooldownMinutes = buyCooldownMinutes,
            currentTimestamp = currentTimestamp,
        )

    private fun buyCooldownMinutesForRegime(
        regime: MarketRegime,
        buyCooldownMinutes: Long,
        trendUpCooldownMinutes: Long,
    ): Long =
        if (regime == MarketRegime.TREND_UP) {
            trendUpCooldownMinutes
        } else {
            buyCooldownMinutes
        }

    private fun isBearishRangeBuyFreshSetupResetBlocked(
        context: RiskValidationContext,
        config: RiskEngineConfig,
    ): Boolean {
        val latestApprovedBuy = context.latestApprovedBuy ?: return false
        val cooldownMinutes =
            buyCooldownMinutesForRegime(
                regime = context.regime,
                buyCooldownMinutes = config.buyCooldownMinutes,
                trendUpCooldownMinutes = config.trendUpCooldownMinutes,
            )

        val currentSetupMatches =
            config.bearishRangeBuyFreshSetupResetEnabled &&
                context.signal == TradeSignal.WOULD_BUY &&
                context.regime == MarketRegime.RANGE &&
                context.rangeBias == RangeBias.RANGE_BEARISH_DRIFT
        val previousSetupMatches =
            latestApprovedBuy.isApprovedRangeBuy() &&
                latestApprovedBuy.isBearishRangeBuyOrLegacyUnknown()
        val withinCooldownWindow = isCooldownActive(latestApprovedBuy, cooldownMinutes, context.currentTimestamp)
        val failedBeyondThreshold =
            bearishRangeBuyLossPercent(context) >= config.bearishRangeBuyFreshSetupResetMinLossPercent

        return currentSetupMatches &&
            previousSetupMatches &&
            withinCooldownWindow &&
            failedBeyondThreshold
    }

    private fun bearishRangeBuyFreshSetupResetReason(
        context: RiskValidationContext,
        config: RiskEngineConfig,
    ): String {
        val cooldownMinutes =
            buyCooldownMinutesForRegime(
                regime = context.regime,
                buyCooldownMinutes = config.buyCooldownMinutes,
                trendUpCooldownMinutes = config.trendUpCooldownMinutes,
            )

        return "Fresh setup reset required after failed bearish range buy " +
            "(loss=${formatPercent(bearishRangeBuyLossPercent(context))}%, " +
            "min=${formatPercent(config.bearishRangeBuyFreshSetupResetMinLossPercent)}%, " +
            "window=${cooldownMinutes}m)"
    }

    private fun bearishRangeBuyLossPercent(context: RiskValidationContext): Double {
        val previousPortfolioValue =
            context.latestApprovedBuy
                ?.portfolioValue
                ?: 0.0
        val currentPortfolioValue = context.portfolio.portfolioValue

        return if (previousPortfolioValue > 0.0 && currentPortfolioValue > 0.0) {
            ((previousPortfolioValue - currentPortfolioValue) / previousPortfolioValue) * PERCENT_SCALE
        } else {
            0.0
        }
    }

    private fun isTrendStabilityGuardBlocked(
        regime: MarketRegime,
        rangeBias: RangeBias?,
        indicators: MarketIndicators,
        latestPrice: Double,
        trendUpStreak: Int,
    ): Boolean {
        val guardApplies =
            trendStabilityConfig.enabled &&
                (regime == MarketRegime.TREND_UP || regime == MarketRegime.RANGE)
        if (!guardApplies) return false

        val score = trendStabilityScorer.score(indicators, latestPrice, trendUpStreak)
        return score < trendStabilityConfig.minScore &&
            !isTrendStabilityBuyChallengerEligible(regime, rangeBias, score)
    }

    private fun trendStabilityGuardReason(
        indicators: MarketIndicators,
        latestPrice: Double,
        trendUpStreak: Int,
        rangeBias: RangeBias?,
    ): String {
        val score = trendStabilityScorer.score(indicators, latestPrice, trendUpStreak)
        return "Trend stability guard blocked buy " +
            "(score=${formatPercent(score)}, min=${formatPercent(trendStabilityConfig.minScore)}, " +
            "rangeBias=${rangeBias?.name ?: "UNKNOWN"})"
    }

    private fun isTrendStabilityBuyChallengerEligible(
        regime: MarketRegime,
        rangeBias: RangeBias?,
        indicators: MarketIndicators,
        latestPrice: Double,
        trendUpStreak: Int,
    ): Boolean =
        isTrendStabilityBuyChallengerEligible(
            regime = regime,
            rangeBias = rangeBias,
            score = trendStabilityScorer.score(indicators, latestPrice, trendUpStreak),
        )

    private fun isTrendStabilityBuyChallengerEligible(
        regime: MarketRegime,
        rangeBias: RangeBias?,
        score: Double,
    ): Boolean {
        val challengerEnabled =
            trendStabilityConfig.enabled &&
                trendStabilityConfig.buyChallengerEnabled
        val inChallengerRegime = regime == MarketRegime.RANGE
        val inBearishRangeDrift = rangeBias == RangeBias.RANGE_BEARISH_DRIFT
        val inChallengerBand =
            score >= trendStabilityConfig.buyChallengerMinScore &&
                score < trendStabilityConfig.buyChallengerMaxScore &&
                score < trendStabilityConfig.minScore
        return challengerEnabled && inChallengerRegime && inBearishRangeDrift && inChallengerBand
    }

    private fun trendStabilityBuyChallengerReason(
        indicators: MarketIndicators,
        latestPrice: Double,
        trendUpStreak: Int,
        rangeBias: RangeBias?,
    ): String {
        val score = trendStabilityScorer.score(indicators, latestPrice, trendUpStreak)
        return "Signal approved by risk engine " +
            "(trend stability bearish range BUY exception: score=${formatPercent(score)}, " +
            "min=${formatPercent(trendStabilityConfig.buyChallengerMinScore)}, " +
            "mainMin=${formatPercent(trendStabilityConfig.minScore)}, " +
            "rangeBias=${rangeBias?.name ?: "UNKNOWN"})"
    }

    private fun isBullishRangeFuturesShortBlocked(
        regime: MarketRegime,
        rangeBias: RangeBias?,
    ): Boolean =
        trendStabilityConfig.enabled &&
            regime == MarketRegime.RANGE &&
            rangeBias == RangeBias.RANGE_BULLISH_DRIFT

    private fun bullishRangeFuturesShortBlockedReason(rangeBias: RangeBias?): String =
        "Range bullish drift guard blocked futures short " +
            "(rangeBias=${rangeBias?.name ?: "UNKNOWN"})"

    private fun isRangeSellInTrendUpRetentionBand(
        regime: MarketRegime,
        latestPrice: Double,
        sma20: Double,
        currentExposurePercent: Double,
        latestApprovedTrendUpBuy: DecisionRecord?,
        trendUpExposureRetentionEnabled: Boolean,
        trendUpRetentionWindowMinutes: Long,
        trendUpRetentionFloorPercent: Double,
        trendUpRetentionAllowSellAbovePercent: Double,
        trendUpRetentionRequireAboveSma20: Boolean,
        trendUpRetentionMaxSmaBreakPercent: Double,
        currentTimestamp: Instant,
        requiredStrategyReason: String?,
    ): Boolean {
        if (!trendUpExposureRetentionEnabled || regime != MarketRegime.RANGE) {
            return false
        }
        if (latestApprovedTrendUpBuy == null || !latestApprovedTrendUpBuy.isApprovedTrendUpBuy()) {
            return false
        }
        if (requiredStrategyReason != null && latestApprovedTrendUpBuy.strategyReason != requiredStrategyReason) {
            return false
        }
        if (
            currentExposurePercent < trendUpRetentionFloorPercent ||
            currentExposurePercent >= trendUpRetentionAllowSellAbovePercent
        ) {
            return false
        }

        val latestTrendUpBuyTimestamp = Instant.parse(latestApprovedTrendUpBuy.timestamp)
        val minutesSinceTrendUpBuy = Duration.between(latestTrendUpBuyTimestamp, currentTimestamp).toMinutes()

        return minutesSinceTrendUpBuy in 0..trendUpRetentionWindowMinutes &&
            isTrendUpRetentionSupportValid(
                latestPrice = latestPrice,
                sma20 = sma20,
                trendUpRetentionRequireAboveSma20 = trendUpRetentionRequireAboveSma20,
                trendUpRetentionMaxSmaBreakPercent = trendUpRetentionMaxSmaBreakPercent,
            )
    }

    private fun isTrendUpRetentionSupportValid(
        latestPrice: Double,
        sma20: Double,
        trendUpRetentionRequireAboveSma20: Boolean,
        trendUpRetentionMaxSmaBreakPercent: Double,
    ): Boolean {
        if (!trendUpRetentionRequireAboveSma20 || sma20 <= 0.0) {
            return true
        }

        val supportPrice = sma20 * (1 - trendUpRetentionMaxSmaBreakPercent / 100.0)

        return latestPrice >= supportPrice
    }

    private fun DecisionRecord.isApprovedTrendUpBuy(): Boolean =
        marketRegime == MarketRegime.TREND_UP.name &&
            tradeSignal == TradeSignal.WOULD_BUY.name &&
            riskApproved

    private fun DecisionRecord.isApprovedRangeBuy(): Boolean =
        marketRegime == MarketRegime.RANGE.name &&
            tradeSignal == TradeSignal.WOULD_BUY.name &&
            riskApproved

    private fun DecisionRecord.isBearishRangeBuyOrLegacyUnknown(): Boolean =
        rangeBias == RangeBias.RANGE_BEARISH_DRIFT.name ||
            rangeBias.isNullOrBlank()

    private fun isCooldownActive(
        latestApprovedRecord: DecisionRecord?,
        cooldownMinutes: Long,
        currentTimestamp: Instant,
    ): Boolean {
        if (latestApprovedRecord == null) {
            return false
        }

        val latestApprovedTimestamp = Instant.parse(latestApprovedRecord.timestamp)
        val minutesSinceLatestApproval = Duration.between(latestApprovedTimestamp, currentTimestamp).toMinutes()

        return minutesSinceLatestApproval < cooldownMinutes
    }

    private fun isFailedLongThesisCooldownActive(
        tradeFailureMemory: TradeFailureMemory?,
        cooldownMinutes: Long,
        currentTimestamp: Instant,
    ): Boolean =
        tradeFailureMemory?.type == TradeFailureType.FAILED_LONG_THESIS &&
            isTradeFailureMemoryActive(
                tradeFailureMemory = tradeFailureMemory,
                cooldownMinutes = cooldownMinutes,
                currentTimestamp = currentTimestamp,
            )

    private fun isFailedShortThesisCooldownActive(
        tradeFailureMemory: TradeFailureMemory?,
        cooldownMinutes: Long,
        currentTimestamp: Instant,
    ): Boolean =
        tradeFailureMemory?.type == TradeFailureType.FAILED_SHORT_THESIS &&
            isTradeFailureMemoryActive(
                tradeFailureMemory = tradeFailureMemory,
                cooldownMinutes = cooldownMinutes,
                currentTimestamp = currentTimestamp,
            )

    private fun isTradeFailureMemoryActive(
        tradeFailureMemory: TradeFailureMemory,
        cooldownMinutes: Long,
        currentTimestamp: Instant,
    ): Boolean {
        val minutesSinceClose = Duration.between(tradeFailureMemory.closedAt, currentTimestamp).toMinutes()
        return minutesSinceClose < cooldownMinutes
    }
}
