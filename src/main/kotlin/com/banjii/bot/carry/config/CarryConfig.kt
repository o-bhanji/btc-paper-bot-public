package com.banjii.bot.carry.config

/**
 * Configuration for the funding-carry strategy, parsed independently of [com.banjii.bot.config.AppConfig].
 *
 * Deliberately separate: `AppConfig` has already hit the JVM's 255-slot constructor limit once, and the
 * trading Lambdas are close to the 4KB environment ceiling. A new function gets its own budget, so
 * nothing here touches the shared config path — which is also what makes this package liftable into its
 * own repository later.
 *
 * **Everything is off unless explicitly switched on.** Both flags use strict parsing: only the exact
 * string `true` enables them, so a typo, an empty value or a missing variable all fail closed.
 */
data class CarryConfig(
    /** Master switch. Absent means off, and the handler exits before doing anything. */
    val enabled: Boolean,
    /** Places real orders. When false the strategy runs end to end and logs what it would have done. */
    val live: Boolean,
    /** Enter when trailing-72h funding annualises above this. */
    val entryAnnualised: Double,
    /** Exit when it falls below this. */
    val exitAnnualised: Double,
    /** Account-specific historical notes omitted from the public source. */
    val positionUsd: Double,
    /** Hard cap on concurrent positions, independent of how many coins signal. */
    val maxPositions: Int,
    /** Account-specific historical notes omitted from the public source. */
    val dustUsd: Double,
) {
    /** Effective values for the startup log. Contains no secrets and never will — nothing here is one. */
    fun describe(): String =
        "enabled=$enabled live=$live entry=$entryAnnualised exit=$exitAnnualised " +
            "positionUsd=$positionUsd maxPositions=$maxPositions dustUsd=$dustUsd"

    companion object {
        fun fromEnvironment(read: (String) -> String? = System::getenv): CarryConfig {
            val config =
                CarryConfig(
                    enabled = read.strictBoolean(ENABLED),
                    live = read.strictBoolean(LIVE),
                    entryAnnualised = read.decimal(ENTRY_ANN, DEFAULT_ENTRY_ANN),
                    exitAnnualised = read.decimal(EXIT_ANN, DEFAULT_EXIT_ANN),
                    positionUsd = read.decimal(POSITION_USD, DEFAULT_POSITION_USD),
                    maxPositions = read.whole(MAX_POSITIONS, DEFAULT_MAX_POSITIONS),
                    dustUsd = read.decimal(DUST_USD, DEFAULT_DUST_USD),
                )
            config.validate()
            return config
        }

        /**
         * Fails loudly on nonsense rather than trading on it.
         *
         * An entry threshold below the exit threshold would open and close a position on the same
         * invocation, paying fees forever; that is the kind of misconfiguration worth crashing over.
         */
        private fun CarryConfig.validate() {
            require(entryAnnualised > exitAnnualised) {
                "$ENTRY_ANN ($entryAnnualised) must exceed $EXIT_ANN ($exitAnnualised), or positions churn"
            }
            require(positionUsd > 0.0) { "$POSITION_USD must be positive, was $positionUsd" }
            require(maxPositions > 0) { "$MAX_POSITIONS must be positive, was $maxPositions" }
            require(dustUsd >= 0.0) { "$DUST_USD cannot be negative, was $dustUsd" }
        }

        private fun ((String) -> String?).strictBoolean(name: String): Boolean = this(name)?.trim()?.toBooleanStrictOrNull() ?: false

        private fun ((String) -> String?).decimal(
            name: String,
            fallback: Double,
        ): Double {
            val raw = this(name)?.trim()?.takeIf { it.isNotEmpty() } ?: return fallback
            return raw.toDoubleOrNull() ?: error("$name must be a number, was '$raw'")
        }

        private fun ((String) -> String?).whole(
            name: String,
            fallback: Int,
        ): Int {
            val raw = this(name)?.trim()?.takeIf { it.isNotEmpty() } ?: return fallback
            return raw.toIntOrNull() ?: error("$name must be a whole number, was '$raw'")
        }

        const val ENABLED = "CARRY_ENABLED"
        const val LIVE = "CARRY_LIVE"
        const val ENTRY_ANN = "CARRY_ENTRY_ANN"
        const val EXIT_ANN = "CARRY_EXIT_ANN"
        const val POSITION_USD = "CARRY_POSITION_USD"
        const val MAX_POSITIONS = "CARRY_MAX_POSITIONS"
        const val DUST_USD = "CARRY_DUST_USD"

        private const val DEFAULT_ENTRY_ANN = 0.30
        private const val DEFAULT_EXIT_ANN = 0.0
        private const val DEFAULT_POSITION_USD = 50.0
        private const val DEFAULT_MAX_POSITIONS = 3
        private const val DEFAULT_DUST_USD = 2.0
    }
}
