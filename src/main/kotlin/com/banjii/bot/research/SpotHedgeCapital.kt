package com.banjii.bot.research

/**
 * How much capital a self-collateralised spot hedge actually ties up.
 *
 * Hold N coins as collateral and short N of the same coin's perp. The collateral **is** the hedge, so
 * as the price rises the short loses while the collateral gains — but only `weight` of the collateral
 * counts, so the buffer erodes at the haircut rate:
 *
 * ```
 * available = weight·N·P − N·(P − P₀) = N·(P₀ − (1 − weight)·P)
 * ```
 *
 * Liquidation is when `available` falls below maintenance margin. At a 0.85 weight that needs roughly
 * a 5x price rise, which is why the coin usually collateralises its own short with nothing extra —
 * and why the return divisor is near 1 rather than the 2 a segregated-portfolio model implies.
 *
 * Extracted and tested because the divisor multiplies every yield in the study: an error here does not
 * look like an error, it looks like a different answer.
 */
object SpotHedgeCapital {
    /**
     * Extra collateral needed per unit of position value to survive a rise of [adverseMove]
     * (as a fraction, so 0.45 is +45%), given the asset's [weight] and the venue's [maintenanceMargin].
     *
     * Returns 0 when the coin defends its own short unaided.
     */
    fun bufferPerUnit(
        weight: Double,
        adverseMove: Double,
        maintenanceMargin: Double = DEFAULT_MAINTENANCE_MARGIN,
    ): Double {
        val peak = 1.0 + adverseMove
        val available = 1.0 - (1.0 - weight) * peak
        val required = maintenanceMargin * peak
        return maxOf(0.0, required - available)
    }

    /**
     * Total capital committed per unit of position — the divisor applied to the raw funding yield.
     *
     * 1.0 means the coins alone are the whole capital outlay.
     */
    fun capitalDivisor(
        weight: Double,
        adverseMove: Double,
        maintenanceMargin: Double = DEFAULT_MAINTENANCE_MARGIN,
    ): Double = 1.0 + bufferPerUnit(weight, adverseMove, maintenanceMargin)

    /** The rise at which the position liquidates with no extra buffer posted. */
    fun liquidationMove(
        weight: Double,
        maintenanceMargin: Double = DEFAULT_MAINTENANCE_MARGIN,
    ): Double {
        val erosion = (1.0 - weight) + maintenanceMargin
        if (erosion <= 0.0) return Double.POSITIVE_INFINITY
        return 1.0 / erosion - 1.0
    }

    const val DEFAULT_MAINTENANCE_MARGIN = 0.03
}
