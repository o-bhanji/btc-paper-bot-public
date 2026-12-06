package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseExchangePublicClient
import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Tells you which self-collateralised hedges the momentum rule wants open right now.
 *
 * The rule is the one fitted in `plans/funding-momentum-harvest-v1.md`: enter when trailing-72h
 * funding annualises above 30%, exit below 0%. It is **not proven** — it passed three of four
 * pre-registered criteria and failed on breadth, with two coins producing 80% of the backtest. This
 * exists to make a small manual test practical, not because the strategy is validated.
 *
 * **Read-only and credential-free.** Every endpoint it touches is public. It cannot place an order,
 * holds no execution service, and reads no key. Positions are opened and closed by hand.
 *
 * Tell it what you already hold so it can say EXIT rather than just printing levels:
 *
 *   HELD=FARTCOIN,AERO ./gradlew runResearchFundingSignalMonitor
 */
fun main() {
    val held =
        System.getenv("HELD")?.ifBlank { null }
            ?.split(",")?.map { it.trim().uppercase() }?.filter { it.isNotEmpty() }?.toSet()
            ?: emptySet()

    println("=== FUNDING SIGNAL MONITOR ===")
    println("  ${Instant.now()}")
    println("  enter above ${(ENTRY_LEVEL * MON_PCT).toInt()}%, exit below ${(EXIT_LEVEL * MON_PCT).toInt()}% annualised, 72h window")
    println("  UNPROVEN: failed its breadth criterion; two coins drove 80% of the backtest.")
    println()

    val universe = hedgeableUniverse()
    if (universe.isEmpty()) {
        println("  Could not reach the venue.")
        return
    }
    val levels = currentLevels(universe).sortedByDescending { it.second }

    println("  %-12s %13s   %s".format("coin", "ann. funding", "action"))
    var enters = 0
    var exits = 0
    levels.forEach { (asset, level) ->
        val holding = asset in held
        val action =
            when {
                !holding && level > ENTRY_LEVEL -> "ENTER".also { enters++ }
                holding && level < EXIT_LEVEL -> "EXIT".also { exits++ }
                holding -> "hold"
                else -> ""
            }
        if (action.isNotEmpty() || level > EXIT_LEVEL) {
            println("  %-12s %12.1f%%   %s".format(asset, level * MON_PCT, action))
        }
    }

    println()
    val stale = held.filterNot { asset -> levels.any { it.first == asset } }
    if (stale.isNotEmpty()) println("  HELD but not in the hedgeable universe: ${stale.joinToString()}")
    println("  $enters to open, $exits to close, ${held.size} currently held")
    if (held.isEmpty()) println("  Pass HELD=COIN1,COIN2 to get EXIT signals for open positions.")
}

/** Perps that are spot-buyable and collateral-eligible, so the coin can collateralise its own short. */
private fun hedgeableUniverse(): List<String> {
    val international = CoinbaseInternationalPublicClient()
    val catalogue = runCatching { international.perpetualInstruments() }.getOrElse { return emptyList() }
    val collateral = international.collateralWeights()
    val spot = CoinbaseExchangePublicClient().spotBaseCurrencies()
    return catalogue.filterNot { it.isDelisted }
        .map { it.symbol.removeSuffix(MON_PERP_TAIL) }
        .filter { it in collateral && it in spot }
}

private fun currentLevels(universe: List<String>): List<Pair<String, Double>> {
    val client = CoinbaseInternationalPublicClient()
    val pool = Executors.newFixedThreadPool(MON_THREADS)
    val results = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Double>>())
    universe.forEach { asset ->
        pool.submit {
            val window = Instant.now().minusSeconds(SIGNAL_WINDOW_HOURS * SECONDS_HOUR)
            val points = runCatching { client.fundingHistory("$asset$MON_PERP_TAIL", notBefore = window) }.getOrNull()
            if (!points.isNullOrEmpty()) {
                results += asset to points.sumOf { it.fundingRate } / points.size * MON_ANNUAL_HOURS
            }
        }
    }
    pool.shutdown()
    pool.awaitTermination(MON_TIMEOUT_MINUTES, TimeUnit.MINUTES)
    return results.toList()
}

private const val ENTRY_LEVEL = 0.30
private const val EXIT_LEVEL = 0.0
private const val SIGNAL_WINDOW_HOURS = 72L
private const val SECONDS_HOUR = 3_600L
private const val MON_ANNUAL_HOURS = 8_760.0
private const val MON_PCT = 100.0
private const val MON_PERP_TAIL = "-PERP"
private const val MON_THREADS = 12
private const val MON_TIMEOUT_MINUTES = 5L
