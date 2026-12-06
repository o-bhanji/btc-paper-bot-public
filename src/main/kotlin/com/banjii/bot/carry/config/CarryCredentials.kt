package com.banjii.bot.carry.config

/**
 * The two Coinbase credentials this strategy needs, deliberately kept out of [CarryConfig].
 *
 * `CarryConfig` has a `describe()` that goes straight to the logs on every invocation. Putting secrets
 * in the same object makes leaking one a matter of someone adding a field to the wrong data class, so
 * they live apart and this type has no `describe`, no `toString` override and is not a `data class` —
 * because a data class would generate a `toString` that prints both PEMs.
 *
 * **Two credentials because Coinbase binds a key to exactly one portfolio.** The API key dialog offers
 * Primary or Perpetuals as a radio button, not checkboxes, so no single key can buy spot and short a
 * perp. The strategy needs both halves:
 *
 * - **Primary** — buy and sell spot, transfer the coin into Perpetuals
 * - **Perpetuals** — short and close the perp, transfer the coin back
 */
class CarryCredentials(
    val primaryApiKey: String,
    val primaryApiSecret: String,
    val perpetualsApiKey: String,
    val perpetualsApiSecret: String,
) {
    /** Guards against printing a PEM if this ever reaches a log line by accident. */
    override fun toString(): String = "CarryCredentials(primary=<redacted>, perpetuals=<redacted>)"

    companion object {
        fun fromEnvironment(read: (String) -> String? = System::getenv): CarryCredentials =
            CarryCredentials(
                primaryApiKey = read.required(PRIMARY_KEY),
                primaryApiSecret = read.required(PRIMARY_SECRET),
                perpetualsApiKey = read.required(PERPETUALS_KEY),
                perpetualsApiSecret = read.required(PERPETUALS_SECRET),
            )

        /**
         * Names the missing variable but never its value.
         *
         * A credential that is present but wrong fails later at the venue with a signing error; one
         * that is absent should fail here, where the message can say which of four it was.
         */
        private fun ((String) -> String?).required(name: String): String =
            this(name)?.takeIf { it.isNotBlank() }
                ?: error("Missing required environment variable: $name")

        const val PRIMARY_KEY = "COINBASE_PRIMARY_API_KEY"
        const val PRIMARY_SECRET = "COINBASE_PRIMARY_API_SECRET"
        const val PERPETUALS_KEY = "COINBASE_API_KEY"
        const val PERPETUALS_SECRET = "COINBASE_API_SECRET"
    }
}
