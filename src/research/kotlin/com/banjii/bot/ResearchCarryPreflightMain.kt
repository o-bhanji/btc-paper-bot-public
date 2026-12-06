package com.banjii.bot

import com.banjii.bot.carry.config.CarryCredentials
import com.banjii.bot.exchange.coinbase.CoinbaseKeyPermissions
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient

/**
 * Answers one question before `CARRY_LIVE` is ever set to `"true"`: can these two keys actually do what
 * the strategy will ask of them?
 *
 * A Coinbase key binds to exactly one portfolio, and the carry sequence needs both halves. Getting the
 * grants wrong does not fail at the point of the mistake — it fails at the leg that needs the missing
 * permission, which for `transfer` is the **unwind**, with collateral already posted and a hard deadline
 * approaching. This turns that into a five-second check.
 *
 * **Read-only.** One signed GET per key. It places no orders and moves nothing.
 *
 * Prints no secrets: booleans, a portfolio type, and a truncated UUID.
 *
 * Usage:
 *   ./gradlew runResearchCarryPreflight
 */
fun main() {
    println("=== CARRY PREFLIGHT ===")
    println("  read-only: one key_permissions GET per key, no orders")
    println()

    val credentials = runCatching { CarryCredentials.fromEnvironment() }.getOrNull()
    if (credentials == null) {
        println("  Credentials missing from the environment. Expected COINBASE_PRIMARY_API_KEY /")
        println("  _SECRET and COINBASE_API_KEY / _SECRET.")
        return
    }

    val checks =
        listOf(
            KeyCheck("Primary", "DEFAULT", credentials.primaryApiKey, credentials.primaryApiSecret),
            KeyCheck("Perpetuals", "INTX", credentials.perpetualsApiKey, credentials.perpetualsApiSecret),
        ).map { it to it.read() }

    checks.forEach { (check, permissions) -> report(check, permissions) }

    println()
    val ready = checks.all { (check, permissions) -> permissions != null && check.satisfiedBy(permissions) }
    if (ready) {
        println("  READY. Both keys can trade and transfer, and each is bound to the portfolio it needs.")
        println("  Setting CARRY_LIVE=\"true\" and deploying will place real orders.")
    } else {
        println("  NOT READY. Fix the above before setting CARRY_LIVE — a missing transfer grant fails on")
        println("  the unwind, with collateral already posted.")
    }
}

private class KeyCheck(
    val label: String,
    val expectedPortfolioType: String,
    val apiKey: String,
    val secret: String,
) {
    fun read(): CoinbaseKeyPermissions? =
        runCatching { CoinbaseReadOnlyClient(apiKey = apiKey, rawSecret = secret).fetchKeyPermissions() }
            .getOrNull()

    /** View to read balances, trade to place the legs, transfer to move the coin across the portfolio. */
    fun satisfiedBy(permissions: CoinbaseKeyPermissions): Boolean =
        permissions.canView &&
            permissions.canTrade &&
            permissions.canTransfer &&
            permissions.portfolioType == expectedPortfolioType
}

private fun report(
    check: KeyCheck,
    permissions: CoinbaseKeyPermissions?,
) {
    if (permissions == null) {
        println("  %-11s UNREADABLE — the key was rejected, so nothing else can be checked".format(check.label))
        return
    }
    println("  ${check.label}")
    println("    view ......... ${permissions.canView.mark()}")
    println("    trade ........ ${permissions.canTrade.mark()}   places the order legs")
    println("    transfer ..... ${permissions.canTransfer.mark()}   moves the coin between portfolios")
    println(
        "    portfolio .... %s   %s (expected %s)".format(
            (permissions.portfolioType == check.expectedPortfolioType).mark(),
            permissions.portfolioType ?: "none",
            check.expectedPortfolioType,
        ),
    )
    println("    uuid ......... ${permissions.portfolioUuid?.take(UUID_PREFIX) ?: "none"}…")
}

private fun Boolean.mark() = if (this) "yes" else "NO "

private const val UUID_PREFIX = 8
