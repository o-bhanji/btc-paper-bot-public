package com.banjii.bot.regime

import com.banjii.bot.model.MarketIndicators
import com.banjii.bot.model.MarketRegime

/**
 * Coarse market state. **Its trend branches are near-dead by design, and that is not a gap.**
 *
 * `sma20` is 20 candles at 15m — five hours — so `TREND_UP`/`TREND_DOWN` mean "price is more than 1%
 * from its own five-hour average". Price is inside that band almost always: measured over the week
 * to 2026-08-12, `RANGE` covered **98.9%** of evaluations and the trend labels 0.1%. A market can
 * fall for three weeks while never leaving ±1% of its five-hour mean.
 *
 * That looks like a missing capability and is not one. Directional state is classified by
 * [com.banjii.bot.risk.RangeBiasClassifier] — 12 hours, ±0.5% — which is well spread (43% neutral,
 * 30% bullish, 27% bearish) and is what actually gates entries, selects initial stop width, and
 * drives the profit lock. This enum's remaining live jobs are `HIGH_VOLATILITY` routing and the
 * non-range stop fallback.
 *
 * **Do not "fix" this by widening the window.** Two pre-registered studies closed it — see
 * `plans/regime-window-preregistration-v1.md` and `regime-window-holdout-preregistration-v2.md`.
 * The label does mislabel declining markets (the `RANGE` bucket has a median trailing 72h move of
 * −0.47% across 29,381 bars), but it emits a trend label on ~4% of bars, leaving ~12 independent
 * trend observations per quarter across four assets — too few to demonstrate any replacement is
 * better. Changing it also reroutes sizing and silently disables trailing, since
 * `FUTURES_TPSL_TRAILING_ENABLED_IN_HIGH_VOLATILITY` defaults to false.
 */
class RegimeDetector {
    fun detectRegime(
        latestClose: Double,
        indicators: MarketIndicators,
        volatilityThresholdPercent: Double = 3.0,
    ): MarketRegime =
        when {
            indicators.volatilityPercent > volatilityThresholdPercent -> MarketRegime.HIGH_VOLATILITY
            latestClose > indicators.sma20 * 1.01 -> MarketRegime.TREND_UP
            latestClose < indicators.sma20 * 0.99 -> MarketRegime.TREND_DOWN
            else -> MarketRegime.RANGE
        }
}
