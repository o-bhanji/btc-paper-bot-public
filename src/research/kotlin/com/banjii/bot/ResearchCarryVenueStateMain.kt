package com.banjii.bot

import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.carry.config.CarryCredentials
import com.banjii.bot.carry.execution.CarryVenueReader
import com.banjii.bot.carry.execution.phase
import com.banjii.bot.carry.signal.CarryFundingSignal
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import tools.jackson.module.kotlin.jacksonObjectMapper

/**
 * Prints what the venue says about every coin the carry strategy could hold, plus where the money is.
 *
 * Step 4 of `plans/funding-carry-automation-v1.md`, and useful on its own: it answers "did the transfer
 * land", "is anything unhedged", and "is capital where it needs to be" without placing an order or
 * needing the Lambda deployed.
 *
 * Read-only. Holds no execution service and cannot trade.
 *
 * Usage: ./gradlew runResearchCarryVenueState
 */
fun main() {
    val credentials = CarryCredentials.fromEnvironment()
    val intxClient =
        CoinbaseReadOnlyClient(
            apiKey = credentials.perpetualsApiKey,
            rawSecret = credentials.perpetualsApiSecret,
        )
    val spotClient =
        CoinbaseReadOnlyClient(
            apiKey = credentials.primaryApiKey,
            rawSecret = credentials.primaryApiSecret,
        )
    val portfolioUuid = intxClient.fetchKeyPermissions().portfolioUuid ?: error("key has no INTX portfolio")
    val config = CarryConfig.fromEnvironment()
    val signal = CarryFundingSignal()

    println("=== CARRY VENUE STATE ===")
    println("  ${config.describe()}")
    println()

    val universe = signal.universe()
    val holdings = CarryVenueReader(spotClient, intxClient, portfolioUuid).read(universe + STABLE_ASSETS)

    printPortfolios(spotClient)
    printPerpetualsPortfolio(intxClient, portfolioUuid)

    println("  CAPITAL")
    STABLE_ASSETS.forEach { asset ->
        val holding = holdings[asset] ?: return@forEach
        if (holding.spotUnits <= 0.0 && holding.collateralUnits <= 0.0) return@forEach
        println(
            "    %-6s spot %12.4f   INTX %12.4f   held %8.4f".format(
                asset,
                holding.spotUnits,
                holding.collateralUnits,
                holding.heldUnits,
            ),
        )
    }

    // Every account this key can reach, so "no balance" is distinguishable from "no visibility".
    // The key is scoped to a portfolio; funds in a portfolio it cannot see are invisible, not absent.
    val accounts = runCatching { spotClient.listAccounts() }.getOrElse { emptyList() }
    println("    ${accounts.size} accounts visible to the Primary key:")
    accounts.filter { (it.availableValue.toDoubleOrNull() ?: 0.0) > 0.0 }
        .forEach { println("      ${it.currency} ${it.availableValue} platform=${it.platform}") }
    if (accounts.none { (it.availableValue.toDoubleOrNull() ?: 0.0) > 0.0 }) {
        println("      all zero — funds may sit in a portfolio outside this key's scope")
    }

    val active =
        universe.mapNotNull { holdings[it] }
            .filter { it.spotUnits > 0.0 || it.collateralUnits > 0.0 || it.shortUnits > 0.0 }
    println()
    println("  POSITIONS (${active.size} of ${universe.size} coins have any holding)")
    if (active.isEmpty()) {
        println("    none — every carry coin is flat")
    } else {
        active.forEach { holding ->
            val phase = holding.phase(dustUnits = 0.0)
            val flag = if (phase.name !in SAFE_PHASES) "  <-- UNHEDGED" else ""
            println(
                "    %-10s %-20s spot %.4f  INTX %.4f  short %.4f%s".format(
                    holding.asset,
                    phase,
                    holding.spotUnits,
                    holding.collateralUnits,
                    holding.shortUnits,
                    flag,
                ),
            )
        }
    }
    println()
    println("  Phase comes from the venue alone. Intent lives in paper-bot-carry-positions and is the")
    println("  only thing the venue cannot tell us — a coin in INTX with no perp looks identical")
    println("  halfway in and halfway out.")
}

/**
 * The account's portfolios and their types.
 *
 * A transfer moves value between two of these, so their UUIDs are the coordinates the open and unwind
 * legs need. Printed from the surviving `portfolios` endpoint rather than the deprecated INTX ones,
 * which retire 2026-09-09.
 */
private fun printPortfolios(client: CoinbaseReadOnlyClient) {
    val body =
        runCatching { client.fetchPortfoliosRaw() }.getOrElse { failure ->
            println("  PORTFOLIOS unreadable: ${failure.message}")
            println()
            return
        }
    val portfolios = jacksonObjectMapper().readTree(body)["portfolios"]?.toList().orEmpty()
    println("  PORTFOLIOS (${portfolios.size})")
    portfolios.forEach { portfolio ->
        println(
            "    %-24s %-12s deleted=%s".format(
                portfolio["name"]?.asString() ?: "?",
                portfolio["type"]?.asString() ?: "?",
                portfolio["deleted"]?.asBoolean() ?: false,
            ),
        )
    }
    println()
}

/**
 * Everything the perpetuals portfolio reports about itself.
 *
 * Printed field by field rather than parsed into a model, because the question it answers is "does a
 * collateral setting appear here at all". Coinbase exposes cross-collateral as a per-portfolio toggle,
 * but on the institutional host under HMAC auth this account does not hold; this is the same portfolio
 * seen through the retail bridge, so what it reports is what applies to us.
 */
private fun printPerpetualsPortfolio(
    client: CoinbaseReadOnlyClient,
    portfolioUuid: String,
) {
    val body =
        runCatching { client.fetchIntxPortfolioRaw(portfolioUuid) }.getOrElse { failure ->
            println("  PERPETUALS PORTFOLIO unreadable: ${failure.message}")
            println()
            return
        }
    val node = jacksonObjectMapper().readTree(body)
    val portfolio = node["portfolios"]?.firstOrNull() ?: node["portfolio"] ?: node
    println("  PERPETUALS PORTFOLIO")
    // toString rather than asString: nested arrays and objects are exactly what is interesting here,
    // and asString throws on them.
    portfolio.propertyNames().forEach { name ->
        println("    %-34s %s".format(name, portfolio[name].toString().take(FIELD_WIDTH)))
    }
    node["summary"]?.propertyNames()?.forEach { name ->
        println("    summary.%-26s %s".format(name, node["summary"][name].toString().take(FIELD_WIDTH)))
    }
    println()
}

private const val FIELD_WIDTH = 40

private val STABLE_ASSETS = listOf("USDC", "USD", "EUR")
private val SAFE_PHASES = setOf("FLAT", "HEDGED")
