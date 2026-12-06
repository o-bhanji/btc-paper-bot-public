package com.banjii.bot.research

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Splits a return stream into the part explained by the market and the part that is not.
 *
 * The distinction this project needs most. Measured 2026-08-09, the bot returned +13.09% while
 * buy-and-hold lost 12.66% — but over a sample in which the market only ever fell. A strategy that
 * leans short is indistinguishable from a skilled one until the market rises, and no per-trade
 * statistic can tell them apart, because they agree on every trade in the sample.
 *
 * [beta] answers "how much of this is a market position?" — near −1 is a short in disguise, near 0
 * is genuinely market-independent. [alpha] is what is left over per period, and like every estimate
 * in this package it refuses to be read without [alphaMinimumDetectableEffect] beside it.
 */
object MarketExposureFit {
    data class Fit(
        val n: Int,
        val alpha: Double,
        val beta: Double,
        val alphaStandardError: Double,
        val betaStandardError: Double,
        val rSquared: Double,
    ) {
        val alphaT: Double get() = alpha / alphaStandardError
        val betaT: Double get() = beta / betaStandardError
        val alphaMinimumDetectableEffect: Double get() = POWER_FACTOR * alphaStandardError

        /** True when the per-period alpha is smaller than this sample could reliably resolve. */
        val alphaUnderpowered: Boolean get() = abs(alpha) < alphaMinimumDetectableEffect

        /**
         * Periods needed to resolve an alpha of the size observed, at the same 80% power. Answers
         * "how long until this is provable?" — which for a slow strategy can be the finding itself.
         * Null when alpha is zero, since no sample size resolves nothing.
         */
        fun periodsNeededForAlpha(): Int? =
            alpha.takeIf { it != 0.0 }
                ?.let { n * (alphaMinimumDetectableEffect / abs(it)).let { ratio -> ratio * ratio } }
                ?.let { Math.ceil(it).toInt() }

        fun describe(label: String): String =
            "%-16s n=%-4d alpha %+6.3f%% (t %+5.2f, MDE %5.3f%%)  beta %+5.2f (t %+5.2f)  R2 %4.2f%s".format(
                label,
                n,
                alpha,
                alphaT,
                alphaMinimumDetectableEffect,
                beta,
                betaT,
                rSquared,
                if (alphaUnderpowered) "  [alpha unresolved]" else "",
            )
    }

    /**
     * Ordinary least squares of [returns] on [marketReturns], paired by index.
     *
     * Null when there are too few periods, or when the market did not vary — with no spread in the
     * regressor there is no way to separate exposure from skill, and any beta reported would be an
     * artefact of the arithmetic rather than a finding.
     */
    fun fit(
        returns: List<Double>,
        marketReturns: List<Double>,
    ): Fit? {
        require(returns.size == marketReturns.size) { "returns and marketReturns must be paired" }
        val n = returns.size
        val meanX = marketReturns.average()
        val meanY = returns.average()
        val sxx = marketReturns.sumOf { (it - meanX) * (it - meanX) }
        if (n < MIN_PERIODS || sxx <= 0.0) return null

        val sxy = returns.indices.sumOf { (marketReturns[it] - meanX) * (returns[it] - meanY) }
        val beta = sxy / sxx
        val alpha = meanY - beta * meanX

        val residualSumOfSquares =
            returns.indices.sumOf {
                val residual = returns[it] - (alpha + beta * marketReturns[it])
                residual * residual
            }
        val totalSumOfSquares = returns.sumOf { (it - meanY) * (it - meanY) }
        val variance = residualSumOfSquares / (n - 2)

        return Fit(
            n = n,
            alpha = alpha,
            beta = beta,
            alphaStandardError = sqrt(variance * (1.0 / n + meanX * meanX / sxx)),
            betaStandardError = sqrt(variance / sxx),
            rSquared = if (totalSumOfSquares > 0.0) 1.0 - residualSumOfSquares / totalSumOfSquares else 0.0,
        )
    }

    /** Matches [OutcomeStatistics] so detection limits are comparable across the package. */
    private const val POWER_FACTOR = 2.8
    private const val MIN_PERIODS = 5
}
