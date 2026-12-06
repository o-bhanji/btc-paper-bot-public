package com.banjii.bot.research

import kotlin.math.abs
import kotlin.math.sqrt

/** Account-specific historical notes omitted from the public source. */
object OutcomeStatistics {
    /**
     * @property minimumDetectableEffect smallest true effect this sample size could detect at
     *   roughly 80% power, two-sided, alpha 0.05. A mean smaller than this is not evidence of
     *   anything, in either direction.
     */
    data class Summary(
        val n: Int,
        val mean: Double,
        val standardDeviation: Double,
        val standardError: Double,
        val tStatistic: Double,
        val winRatePercent: Double,
        val minimumDetectableEffect: Double,
    ) {
        /** True when the observed mean is smaller than what this sample could reliably resolve. */
        val underpowered: Boolean get() = abs(mean) < minimumDetectableEffect

        /** Conventional two-sided 5% significance, which is a weaker bar than [underpowered]. */
        val significant: Boolean get() = abs(tStatistic) >= SIGNIFICANCE_T

        fun describe(label: String): String =
            "%-34s n=%-5d mean %+7.3f%%  sd %5.3f%%  t %+5.2f  win %5.1f%%  MDE %5.3f%%%s".format(
                label,
                n,
                mean,
                standardDeviation,
                tStatistic,
                winRatePercent,
                minimumDetectableEffect,
                powerNote(underpowered, significant),
            )
    }

    /**
     * An effect can clear significance while sitting below the 80%-power threshold — that is the
     * regime where findings are real often enough to publish and fragile enough to vanish on the
     * next sample. Saying "cannot resolve this effect" about a significant result would be the same
     * class of error this object exists to prevent, so the two are reported separately.
     */
    private fun powerNote(
        underpowered: Boolean,
        significant: Boolean,
    ): String =
        when {
            !underpowered -> ""
            significant -> "  [significant but under-powered - provisional, may not replicate]"
            else -> "  [UNDERPOWERED - no conclusion, in either direction]"
        }

    data class Comparison(
        val a: Summary,
        val b: Summary,
        val difference: Double,
        val standardError: Double,
        val tStatistic: Double,
        val minimumDetectableEffect: Double,
    ) {
        val underpowered: Boolean get() = abs(difference) < minimumDetectableEffect

        val significant: Boolean get() = abs(tStatistic) >= SIGNIFICANCE_T

        fun describe(label: String): String =
            "%-34s diff %+7.3f%%  t %+5.2f  MDE %5.3f%%%s".format(
                label,
                difference,
                tStatistic,
                minimumDetectableEffect,
                powerNote(underpowered, significant),
            )
    }

    /** Null rather than a degenerate result when the sample is too small to say anything at all. */
    fun summarise(values: List<Double>): Summary? {
        if (values.size < MIN_SAMPLE) return null
        val n = values.size
        val mean = values.average()
        // Zero variance means every observation is identical; a t-statistic would be infinite and
        // a detection limit meaningless, so refuse rather than emit a confident-looking result.
        return standardDeviation(values, mean).takeIf { it > 0.0 }?.let { sd ->
            val se = sd / sqrt(n.toDouble())
            Summary(
                n = n,
                mean = mean,
                standardDeviation = sd,
                standardError = se,
                tStatistic = mean / se,
                winRatePercent = PERCENT * values.count { it > 0.0 } / n,
                minimumDetectableEffect = POWER_FACTOR * se,
            )
        }
    }

    fun compare(
        a: List<Double>,
        b: List<Double>,
    ): Comparison? {
        val sa = summarise(a)
        val sb = summarise(b)
        if (sa == null || sb == null) return null
        val se = sqrt(sa.standardError * sa.standardError + sb.standardError * sb.standardError)
        return se.takeIf { it > 0.0 }?.let { standardError ->
            val diff = sa.mean - sb.mean
            Comparison(
                a = sa,
                b = sb,
                difference = diff,
                standardError = standardError,
                tStatistic = diff / standardError,
                minimumDetectableEffect = POWER_FACTOR * standardError,
            )
        }
    }

    /**
     * Sample size needed to detect [effect] at roughly 80% power, given observed [standardDeviation].
     * Use this before running a study, not after failing one.
     */
    fun requiredSampleSize(
        effect: Double,
        standardDeviation: Double,
    ): Int {
        require(effect > 0.0) { "effect must be positive" }
        require(standardDeviation > 0.0) { "standardDeviation must be positive" }
        val n = (POWER_FACTOR * standardDeviation / effect)
        return Math.ceil(n * n).toInt()
    }

    private fun standardDeviation(
        values: List<Double>,
        mean: Double,
    ): Double {
        if (values.size < 2) return 0.0
        val variance = values.sumOf { (it - mean) * (it - mean) } / (values.size - 1)
        return sqrt(variance)
    }

    /**
     * z(1-alpha/2) + z(power) = 1.96 + 0.84 for 80% power at a two-sided 5% level. Kept as one
     * constant so every report in this project uses the same convention.
     */
    private const val POWER_FACTOR = 2.8

    /** Two-sided 5%. Deliberately distinct from [POWER_FACTOR]: significance is not power. */
    private const val SIGNIFICANCE_T = 1.96
    private const val MIN_SAMPLE = 3
    private const val PERCENT = 100.0
}
