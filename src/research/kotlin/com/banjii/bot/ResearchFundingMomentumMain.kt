package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseExchangePublicClient
import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import com.banjii.bot.research.FundingHistory
import com.banjii.bot.research.FundingHistoryFile
import com.banjii.bot.research.FundingMomentumSimulator
import java.io.File
import java.time.Instant

/**
 * Runs the blind pre-registration in `plans/funding-momentum-harvest-v1.md`.
 *
 * Holds the self-collateralised hedge only while a coin's trailing-72h funding is above a threshold,
 * on the finding that funding clusters (consecutive 72h block autocorrelation +0.52) even though its
 * average is unattractive. Thresholds are fitted on train and the holdout is touched **once**.
 *
 * Usage: ./gradlew runResearchFundingMomentum
 */
fun main() {
    val series = FundingHistoryFile.load(File(System.getenv("FUNDING_FILE")?.ifBlank { null } ?: MOM_INPUT))
    if (series.isEmpty()) {
        println("No funding data — run runResearchFundingHistoryBackfill first.")
        return
    }

    println("=== FUNDING MOMENTUM HARVEST ===")
    println("Pre-registration: plans/funding-momentum-harvest-v1.md")
    println("Train ${TRAIN_FROM.take(DATE_LEN)} -> ${SPLIT_AT.take(DATE_LEN)}, holdout -> ${TEST_TO.take(DATE_LEN)}")
    println()

    val venue = venueUniverses()
    val survivors = series.filterKeys { it in venue.hedgeable }
    val withDead = series.filterKeys { it in venue.hedgeable || it in venue.delisted }
    println("  universe A (survivors): ${survivors.size} coins")
    println("  universe B (+ delisted): ${withDead.size} coins")
    println()

    val simulator = FundingMomentumSimulator()
    val chosen = fitOnTrain(simulator, survivors, venue.delisted)
    if (chosen == null) {
        println("  No grid point met the train constraints (>=10 coins, >=20 cycles). Nothing to test.")
        return
    }
    println()
    runHoldout(simulator, survivors, withDead, venue.delisted, chosen)
}

// ---------------------------------------------------------------------------------------------

private class VenueUniverses(val hedgeable: Set<String>, val delisted: Set<String>)

/**
 * Universe A is what can be hedged today. Universe B adds only those delisted perps that **could have
 * been hedged** — spot-listed and collateral-eligible.
 *
 * The first version of B was every delisted perp, which let the simulation trade 26 contracts that
 * never had a spot leg or collateral status. Coins like BARD and KAIO funded above 2,000%/yr while
 * dying, and harvesting that in a hedge that could not exist produced +532%/yr of pure fiction.
 *
 * The corrected filter leaves exactly **one** delisted coin, VET. That is itself the answer to the
 * delisting question: collateral eligibility is a quality gate, so the hedgeable universe barely
 * intersects the graveyard.
 */
private fun venueUniverses(): VenueUniverses {
    val international = CoinbaseInternationalPublicClient()
    val catalogue = international.perpetualInstruments()
    val collateral = international.collateralWeights()
    val spot = CoinbaseExchangePublicClient().spotBaseCurrencies()

    fun hedgeable(symbol: String): Boolean {
        val asset = symbol.removeSuffix(PERP_TAIL_MOM)
        return asset in collateral && asset in spot
    }
    return VenueUniverses(
        hedgeable = catalogue.filterNot { it.isDelisted }.map { it.symbol }.filter(::hedgeable).toSet(),
        delisted = catalogue.filter { it.isDelisted }.map { it.symbol }.filter(::hedgeable).toSet(),
    )
}

/** The pre-committed grid: entry in {10,20,30,40}%, exit in {0,5,10}%, exit strictly below entry. */
private fun grid(): List<Pair<Double, Double>> =
    ENTRY_LEVELS.flatMap { entry ->
        EXIT_LEVELS.filter { it < entry }.map { entry to it }
    }

private fun fitOnTrain(
    simulator: FundingMomentumSimulator,
    survivors: Map<String, FundingHistory>,
    delisted: Set<String>,
): Pair<Double, Double>? {
    println("  TRAIN — ${grid().size} pre-committed grid points, mid fee and slippage")
    println("    %-8s %-8s %10s %8s %8s %10s".format("entry", "exit", "net/cap", "coins", "cycles", "deployed"))
    var best: Pair<Double, Double>? = null
    var bestNet = Double.NEGATIVE_INFINITY
    grid().forEach { (entry, exit) ->
        val result =
            simulator.run(
                survivors,
                delisted,
                Instant.parse(TRAIN_FROM),
                Instant.parse(SPLIT_AT),
                settings(entry, exit, MID_SPOT_FEE_MOM, MID_SLIPPAGE),
            )
        val eligible = result.coinsTraded >= MIN_COINS_MOM && result.cycles >= MIN_CYCLES_MOM
        println(
            "    %-7.0f%% %-7.0f%% %+9.2f%% %8d %8d %9.0f%% %s".format(
                entry * PCT_MOM,
                exit * PCT_MOM,
                result.netOnCapital * PCT_MOM,
                result.coinsTraded,
                result.cycles,
                result.hoursDeployed.toDouble() / result.totalHours * PCT_MOM,
                if (eligible) "" else "(below minimums)",
            ),
        )
        if (eligible && result.netOnCapital > bestNet) {
            bestNet = result.netOnCapital
            best = entry to exit
        }
    }
    best?.let { (entry, exit) ->
        println()
        println("    Train winner by the pre-committed rule: entry ${entry * PCT_MOM}%, exit ${exit * PCT_MOM}%")
    }
    return best
}

private fun runHoldout(
    simulator: FundingMomentumSimulator,
    survivors: Map<String, FundingHistory>,
    withDead: Map<String, FundingHistory>,
    delisted: Set<String>,
    chosen: Pair<Double, Double>,
) {
    val (entry, exit) = chosen
    val from = Instant.parse(SPLIT_AT)
    val to = Instant.parse(TEST_TO)
    println("  HOLDOUT — run once, with the train-selected thresholds")
    println("    %-26s %10s %8s %8s %10s".format("universe / fee / slip", "net/cap", "coins", "cycles", "deployed"))

    val headline =
        simulator.run(survivors, delisted, from, to, settings(entry, exit, MID_SPOT_FEE_MOM, MID_SLIPPAGE))
    printRow("A survivors, mid/mid", headline)
    val universeB =
        simulator.run(withDead, delisted, from, to, settings(entry, exit, MID_SPOT_FEE_MOM, MID_SLIPPAGE))
    printRow("B with delisted, mid/mid", universeB)

    println()
    println("    fee axis (slippage held at %.0f%%)".format(MID_SLIPPAGE * PCT_MOM))
    listOf(LOW_SPOT_FEE_MOM, MID_SPOT_FEE_MOM, HIGH_SPOT_FEE_MOM).forEach { fee ->
        val row = simulator.run(withDead, delisted, from, to, settings(entry, exit, fee, MID_SLIPPAGE))
        printRow("  spot %.2f%%".format(fee * PCT_MOM), row)
    }
    println("    slippage axis (fee held at the true %.2f%% taker)".format(MID_SPOT_FEE_MOM * PCT_MOM))
    listOf(LOW_SLIPPAGE, MID_SLIPPAGE, HIGH_SLIPPAGE).forEach { slip ->
        val row = simulator.run(withDead, delisted, from, to, settings(entry, exit, MID_SPOT_FEE_MOM, slip))
        printRow("  slip %.0f%%".format(slip * PCT_MOM), row)
    }

    println()
    reportConcentrationMom(headline)

    val tradedCoins = tradedCoinSet(simulator, survivors, delisted, from, to, chosen)
    val control =
        simulator.buyAndHold(survivors, tradedCoins, from, to, settings(entry, exit, MID_SPOT_FEE_MOM, MID_SLIPPAGE))
    println()
    printRow("CONTROL buy-and-hold", control)
    println("    The control holds the same coins for the whole window. Timing must beat it, not zero.")

    verdict(headline, universeB, control)
}

/**
 * Per-coin attribution, and the result with the biggest contributor removed.
 *
 * The cross-sectional study looked healthy until ZEC was deleted and it collapsed. A concentrated
 * winner is the single most common way a result like this turns out to be one coin in a costume.
 */
private fun reportConcentrationMom(result: FundingMomentumSimulator.Result) {
    val rows = result.perCoin.entries.sortedByDescending { it.value }
    if (rows.isEmpty()) return
    println("  CONCENTRATION (holdout, universe A)")
    rows.forEach { (instrument, contribution) ->
        println("    %-16s %+8.2f%%".format(instrument.removeSuffix(PERP_TAIL_MOM), contribution * PCT_MOM))
    }
    val total = rows.sumOf { it.value }
    val largest = rows.first()
    println(
        "    total %+.2f%%   without %s: %+.2f%%".format(
            total * PCT_MOM,
            largest.key.removeSuffix(PERP_TAIL_MOM),
            (total - largest.value) * PCT_MOM,
        ),
    )
    val positive = rows.count { it.value > 0.0 }
    println("    $positive of ${rows.size} coins contributed positively")
}

/** Coins the rule actually touched, so the control holds like for like. */
private fun tradedCoinSet(
    simulator: FundingMomentumSimulator,
    survivors: Map<String, FundingHistory>,
    delisted: Set<String>,
    from: Instant,
    to: Instant,
    chosen: Pair<Double, Double>,
): Set<String> =
    survivors.keys.filter { instrument ->
        val single = survivors.filterKeys { it == instrument }
        simulator.run(
            single,
            delisted,
            from,
            to,
            settings(chosen.first, chosen.second, MID_SPOT_FEE_MOM, MID_SLIPPAGE),
        ).cycles > 0
    }.toSet()

private fun printRow(
    label: String,
    result: FundingMomentumSimulator.Result,
) {
    println(
        "    %-26s %+9.2f%% %8d %8d %9.0f%%".format(
            label,
            result.netOnCapital * PCT_MOM,
            result.coinsTraded,
            result.cycles,
            if (result.totalHours > 0) result.hoursDeployed.toDouble() / result.totalHours * PCT_MOM else 0.0,
        ),
    )
}

private fun verdict(
    headline: FundingMomentumSimulator.Result,
    universeB: FundingMomentumSimulator.Result,
    control: FundingMomentumSimulator.Result,
) {
    val meetsBar = headline.netOnCapital >= TARGET_MOM
    val beatsControl = headline.netOnCapital > control.netOnCapital
    val enoughCoins = headline.coinsTraded >= MIN_COINS_MOM
    val survivesDelisting = universeB.netOnCapital >= TARGET_MOM
    println()
    println("  VERDICT AGAINST THE PRE-REGISTERED CRITERIA")
    println("    1. holdout net on capital >= 8% ... ${meetsBar.markMom()}")
    println("    2. beats buy-and-hold control ..... ${beatsControl.markMom()}")
    println("    3. at least 10 coins traded ....... ${enoughCoins.markMom()}")
    println("    4. universe B survives delisting .. ${survivesDelisting.markMom()}")
    println()
    println(
        if (meetsBar && beatsControl && enoughCoins && survivesDelisting) {
            "    PASSED. Next: resolve the real spot fee with one small live buy before anything else."
        } else {
            "    FAILED. Per the plan: no re-grid, no window shift, no regime excuse."
        },
    )
}

private fun settings(
    entry: Double,
    exit: Double,
    spotFee: Double,
    slippage: Double,
) = FundingMomentumSimulator.Settings(entry, exit, spotFee, slippage)

private fun Boolean.markMom() = if (this) "PASS" else "FAIL"

private const val MOM_INPUT = "build/research/funding-history.jsonl"
private const val PERP_TAIL_MOM = "-PERP"
private const val TRAIN_FROM = "2025-08-15T00:00:00Z"
private const val SPLIT_AT = "2026-05-15T00:00:00Z"
private const val TEST_TO = "2026-08-15T00:00:00Z"
private const val DATE_LEN = 10
private const val PCT_MOM = 100.0
private const val TARGET_MOM = 0.08
private const val MIN_COINS_MOM = 10
private const val MIN_CYCLES_MOM = 20
private const val LOW_SPOT_FEE_MOM = 0.0007
private const val MID_SPOT_FEE_MOM = 0.0016
private const val HIGH_SPOT_FEE_MOM = 0.0060
private const val LOW_SLIPPAGE = 0.0
private const val MID_SLIPPAGE = 0.02
private const val HIGH_SLIPPAGE = 0.05
private val ENTRY_LEVELS = listOf(0.10, 0.20, 0.30, 0.40)
private val EXIT_LEVELS = listOf(0.0, 0.05, 0.10)
