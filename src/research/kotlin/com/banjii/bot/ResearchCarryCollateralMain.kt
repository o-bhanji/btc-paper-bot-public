package com.banjii.bot

import com.banjii.bot.carry.config.CarryCredentials
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import tools.jackson.module.kotlin.jacksonObjectMapper

/**
 * What each asset in the Perpetuals portfolio is actually worth **as collateral**.
 *
 * The portfolio-level `collateral` figure is a single number, and dividing it by the coins' market value
 * gives an implied haircut that mixes every asset together — including cash, which is not haircut at all.
 * That implied figure is what the capital-efficiency argument for this whole strategy rests on, so it is
 * worth reading per asset from the venue rather than inferring.
 *
 * Read-only.
 *
 * Usage: ./gradlew runResearchCarryCollateral
 */
fun main() {
    val credentials = CarryCredentials.fromEnvironment()
    val intx =
        CoinbaseReadOnlyClient(
            apiKey = credentials.perpetualsApiKey,
            rawSecret = credentials.perpetualsApiSecret,
        )
    val portfolioUuid = intx.fetchKeyPermissions().portfolioUuid ?: error("key has no INTX portfolio")
    val body = intx.fetchIntxBalancesRaw(portfolioUuid)
    val mapper = jacksonObjectMapper()

    println("=== PERPETUALS COLLATERAL, PER ASSET ===")
    println()
    val portfolios = mapper.readTree(body)["portfolio_balances"]?.toList().orEmpty()
    portfolios.flatMap { it["balances"]?.toList().orEmpty() }.forEach { balance ->
        val asset = balance["asset"]?.get("asset_name")?.asString() ?: "?"
        println("  $asset")
        balance.propertyNames().sorted().forEach { name ->
            val node = balance[name]
            val value = if (node.isValueNode) node.asString() else node.toString()
            if (value.isNotBlank() && value != "0" && value != "null" && value != "0.0") {
                println("    %-34s %s".format(name, value))
            }
        }
        println()
    }
}
