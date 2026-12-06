package com.banjii.bot

import com.banjii.bot.carry.CarryIntent
import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.carry.signal.SignalVerdict
import com.banjii.bot.carry.signal.verdict
import com.banjii.bot.exchange.coinbase.CoinbaseExchangePublicClient
import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import com.banjii.bot.research.CarryRuleSimulator
import com.banjii.bot.research.CarryTrips
import com.banjii.bot.research.FundingHistory
import com.banjii.bot.research.FundingHistoryFile
import com.banjii.bot.research.SpotHedgeCapital
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * Where along the coin-quality spectrum the **timed** carry rule actually earns, and whether the long
 * tail's funding is a return or a delisting premium.
 *
 * Criteria are fixed in `plans/carry-quality-tier-v1.md` and were written before any funding was
 * summed. This file produces numbers; that document decides what they mean.
 *
 * Distinct from `runResearchSpotHedgedCarry`, which measured **always-on** carry: hold every coin for
 * the whole year and sum the funding. Nothing has ever measured what entering above 30% and exiting
 * below 0% would have paid, in any tier.
 *
 * Tiers are the venue's own collateral haircut bands, not terciles chosen here. Per Amendment 1 the
 * study runs twice: on the survivor set for tier behaviour, and on the full perp universe including
 * delisted contracts for the delisting question, because Coinbase strips dead assets from the
 * collateral list and the survivor set therefore cannot answer it.
 *
 * Usage:
 *   ./gradlew runResearchCarryQualityTier
 */
fun main() {
    val inputPath = System.getenv("FUNDING_FILE")?.ifBlank { null } ?: TIER_DEFAULT_INPUT

    println("=== CARRY QUALITY TIER ===")
    println("Pre-registration: plans/carry-quality-tier-v1.md")
    println("Rule: enter >${pct(CARRY_RULE.entryAnnualised)}, exit <${pct(CARRY_RULE.exitAnnualised)}, 72h window")
    println("Fees: taker round trip ${pct(ROUND_TRIP_TAKER)} judged, maker ${pct(ROUND_TRIP_MAKER)} sensitivity")
    println()

    val history = FundingHistoryFile.load(File(inputPath))
    val international = CoinbaseInternationalPublicClient()
    val catalogue = runCatching { international.perpetualInstruments() }.getOrElse { emptyList() }
    val weights = runCatching { international.collateralWeights() }.getOrElse { emptyMap() }

    val blocker =
        when {
            history.isEmpty() -> "No data at $inputPath — run runResearchFundingHistoryBackfill first."
            catalogue.isEmpty() -> "Could not read the instrument catalogue — venue lookup failed."
            weights.isEmpty() -> "Could not read collateral weights — venue lookup failed."
            else -> null
        }
    if (blocker != null) {
        println("  $blocker")
        return
    }

    report(history, catalogue, weights)
}

private fun report(
    history: Map<String, FundingHistory>,
    catalogue: List<CoinbaseInternationalPublicClient.Instrument>,
    weights: Map<String, Double>,
) {
    val archiveEnd = history.values.mapNotNull { it.times.lastOrNull() }.maxOrNull() ?: Instant.EPOCH
    val trips = CarryRuleSimulator.simulateAll(history, CARRY_RULE)
    println("  ${history.size} instruments in file, ${trips.size} with enough history to evaluate")
    println("  Archive ends $archiveEnd")
    println()

    reportSurvivorTiers(trips, catalogue, weights)
    println()
    reportDelistingAttribution(trips, catalogue, archiveEnd, spotBases())
    println()
    reportPortfolio(history, catalogue, weights)
}

/**
 * Every asset with a Coinbase spot market, which is what makes a perp hedgeable at all.
 *
 * Empty on failure rather than a guess: an empty set collapses universe (b) to nothing and the report
 * says so, which is a visible failure instead of a silently narrowed study.
 */
private fun spotBases(): Set<String> = runCatching { CoinbaseExchangePublicClient().spotBaseCurrencies() }.getOrElse { emptySet() }

// ---------------------------------------------------------------------------------------------
// (a) Survivor tiers
// ---------------------------------------------------------------------------------------------

private fun reportSurvivorTiers(
    all: List<CarryTrips>,
    catalogue: List<CoinbaseInternationalPublicClient.Instrument>,
    weights: Map<String, Double>,
) {
    val survivors = all.filter { it.asset in tradingBases(catalogue) && (weights[it.asset] ?: 0.0) > 0.0 }

    println("  (a) SURVIVOR TIERS — SURVIVOR-BIASED BY CONSTRUCTION, see Amendment 1")
    println("      ${survivors.size} perps trade today and carry a collateral weight")
    println()

    survivors.groupBy { weights.getValue(it.asset) }
        .toSortedMap(compareByDescending { it })
        .forEach { (weight, coins) -> reportTier(weight, coins) }
}

private fun reportTier(
    weight: Double,
    coins: List<CarryTrips>,
) {
    val pooledHours = coins.sumOf { it.hours }
    val utilisation = if (pooledHours == 0) 0.0 else coins.sumOf { it.hoursInPosition }.toDouble() / pooledHours
    val allTrips = coins.flatMap { it.trips }
    val medianDays = allTrips.map { it.days }.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }
    val pooledYears = (pooledHours / ANNUAL_HOURS_TIER).coerceAtLeast(MIN_YEARS_TIER)
    val worstAdverse = allTrips.maxOfOrNull { it.adverseMove } ?: 0.0
    val divisor = SpotHedgeCapital.capitalDivisor(weight, worstAdverse * MAE_SAFETY_TIER)
    val gross = allTrips.sumOf { it.fundingCollected }
    val netTaker = (gross - allTrips.size * ROUND_TRIP_TAKER) / pooledYears / divisor
    val netMaker = (gross - allTrips.size * ROUND_TRIP_MAKER) / pooledYears / divisor
    val (early, late, agreement) = splitHalves(coins)

    println("    TIER weight=%.3f — %d coins: %s".format(weight, coins.size, coins.joinToString { it.asset }))
    println("      utilisation ...... %6.2f%%   bar 10%%".format(utilisation * PERCENT_TIER))
    println("      median window .... %6.2f d   bar 5 d, over %d trips".format(medianDays, allTrips.size))
    println("      net taker ........ %+6.2f%%   bar 8%%".format(netTaker * PERCENT_TIER))
    println("      net maker ........ %+6.2f%%   sensitivity only".format(netMaker * PERCENT_TIER))
    println("      divisor .......... %6.2f     worst adverse %.0f%%".format(divisor, worstAdverse * PERCENT_TIER))
    println(
        "      split halves ..... %6s     %+.2f%% then %+.2f%%".format(
            agreement,
            early * PERCENT_TIER,
            late * PERCENT_TIER,
        ),
    )

    val operable =
        utilisation >= MIN_UTILISATION && medianDays >= MIN_WINDOW_DAYS &&
            netTaker >= MIN_NET_TIER && agreement == AGREE
    println("      => ${if (operable) "OPERABLE" else "NOT OPERABLE"}")
    println()
}

/** Gross funding from trips entered in the first half of the coverage against the second. */
private fun splitHalves(coins: List<CarryTrips>): Triple<Double, Double, String> {
    val first = coins.minOfOrNull { it.firstTime }
    val last = coins.maxOfOrNull { it.lastTime }
    if (first == null || last == null) return Triple(0.0, 0.0, NOT_APPLICABLE)
    val mid = first.plusSeconds(Duration.between(first, last).seconds / 2)
    val trips = coins.flatMap { it.trips }
    val early = trips.filter { it.entry.isBefore(mid) }.sumOf { it.fundingCollected }
    val late = trips.filterNot { it.entry.isBefore(mid) }.sumOf { it.fundingCollected }
    val agreement =
        when {
            early == 0.0 || late == 0.0 -> NOT_APPLICABLE
            (early > 0.0) == (late > 0.0) -> AGREE
            else -> "DIFFER"
        }
    return Triple(early, late, agreement)
}

// ---------------------------------------------------------------------------------------------
// (b) Delisting attribution — the disqualifier
// ---------------------------------------------------------------------------------------------

private fun reportDelistingAttribution(
    all: List<CarryTrips>,
    catalogue: List<CoinbaseInternationalPublicClient.Instrument>,
    archiveEnd: Instant,
    spotBases: Set<String>,
) {
    // Amendment 2: only perps whose base has a Coinbase spot market could ever have been hedged.
    // Excluding the rest can only enlarge the terminal share, never shrink it, so it cannot buy a pass.
    val hedgeable = all.filter { it.asset in spotBases }
    val flaggedDead = catalogue.filter { it.isDelisted }.map { it.symbol.removeSuffix(TIER_PERP_SUFFIX) }.toSet()
    val (terminal, alive) =
        hedgeable.partition { coin ->
            coin.asset in flaggedDead || Duration.between(coin.lastTime, archiveEnd).toDays() > STALE_SERIES_DAYS
        }

    val terminalGross = terminal.sumOf { it.grossFunding }
    val total = terminalGross + alive.sumOf { it.grossFunding }
    val share = if (total == 0.0) 0.0 else terminalGross / total

    println("  (b) DELISTING ATTRIBUTION — hedgeable perp universe, no collateral filter")
    println("      %d of %d simulated perps have a spot leg and could have been carried".format(hedgeable.size, all.size))
    println("      %d terminal, %d alive".format(terminal.size, alive.size))
    println("      gross from terminal coins .... %+.2f%%".format(terminalGross * PERCENT_TIER))
    println("      gross from surviving coins ... %+.2f%%".format(alive.sumOf { it.grossFunding } * PERCENT_TIER))
    println("      TERMINAL SHARE OF GROSS ...... %.1f%%   disqualifier fires above 50%%".format(share * PERCENT_TIER))
    println()
    println("      top terminal earners:")
    terminal.sortedByDescending { it.grossFunding }.take(TOP_ROWS).forEach { coin ->
        println(
            "        %-14s %+7.2f%% over %2d trips, series ends %s".format(
                coin.asset,
                coin.grossFunding * PERCENT_TIER,
                coin.trips.size,
                coin.lastTime.toString().take(DATE_CHARS_TIER),
            ),
        )
    }
    println("      => ${if (share > MAX_TERMINAL_SHARE) "TIER C DISQUALIFIED" else "disqualifier does not fire"}")
}

// ---------------------------------------------------------------------------------------------
// Portfolio pass — the same rule under the live 3-slot cap
// ---------------------------------------------------------------------------------------------

private fun reportPortfolio(
    history: Map<String, FundingHistory>,
    catalogue: List<CoinbaseInternationalPublicClient.Instrument>,
    weights: Map<String, Double>,
) {
    val trading = tradingBases(catalogue)
    val eligible =
        history.filterKeys { instrument ->
            val asset = instrument.removeSuffix(TIER_PERP_SUFFIX)
            asset in trading && (weights[asset] ?: 0.0) > 0.0
        }
    println("  PORTFOLIO PASS — live 3-slot cap, highest funding first, survivor universe")
    if (eligible.isEmpty()) {
        println("      no eligible instruments.")
        return
    }

    val levels =
        eligible.mapValues { (_, series) ->
            series.times.zip(CarryRuleSimulator.trailingAnnualised(series)).toMap()
        }
    val rates = eligible.mapValues { (_, series) -> series.times.zip(series.rates).toMap() }
    val timeline = eligible.values.flatMap { it.times }.distinct().sorted()

    val open = mutableMapOf<String, Double>()
    var collected = 0.0
    var trips = 0
    var slotHours = 0

    timeline.forEach { time ->
        open.keys.toList().forEach { instrument ->
            val level = levels[instrument]?.get(time)
            if (level == null || verdict(level, CarryIntent.HOLDING, CARRY_RULE) == SignalVerdict.EXIT) {
                collected += open.remove(instrument) ?: 0.0
                trips++
            } else {
                open[instrument] = (open[instrument] ?: 0.0) + (rates[instrument]?.get(time) ?: 0.0)
            }
        }
        eligible.keys.filterNot { it in open }
            .mapNotNull { instrument -> levels[instrument]?.get(time)?.let { instrument to it } }
            .filter { (_, level) -> verdict(level, null, CARRY_RULE, open.size) == SignalVerdict.ENTER }
            .sortedByDescending { it.second }
            .take(CARRY_RULE.maxPositions - open.size)
            .forEach { (instrument, _) -> open[instrument] = 0.0 }
        slotHours += open.size
    }

    val years = (timeline.size / ANNUAL_HOURS_TIER).coerceAtLeast(MIN_YEARS_TIER)
    val slotCapacity = timeline.size * CARRY_RULE.maxPositions
    val net = (collected - trips * ROUND_TRIP_TAKER) / CARRY_RULE.maxPositions / years
    println("      %d hourly steps over %.2f years, %d completed trips".format(timeline.size, years, trips))
    println(
        "      slot utilisation ... %.1f%% of %d slot-hours".format(
            slotHours.toDouble() / slotCapacity * PERCENT_TIER,
            slotCapacity,
        ),
    )
    println("      gross funding ...... %+.2f%%".format(collected * PERCENT_TIER))
    println("      net on 3 slots ..... %+.2f%%/yr at taker fees".format(net * PERCENT_TIER))
    println("      Open positions at the archive edge are excluded, so this understates slightly.")
}

private fun tradingBases(catalogue: List<CoinbaseInternationalPublicClient.Instrument>): Set<String> =
    catalogue.filterNot { it.isDelisted }.map { it.symbol.removeSuffix(TIER_PERP_SUFFIX) }.toSet()

private fun pct(value: Double) = "%.2f%%".format(value * PERCENT_TIER)

/**
 * The deployed thresholds, not swept. Sizing fields are irrelevant to a signal study and carry the live
 * values so the object validates.
 */
private val CARRY_RULE =
    CarryConfig(
        enabled = true,
        live = false,
        entryAnnualised = 0.30,
        exitAnnualised = 0.0,
        positionUsd = 50.0,
        maxPositions = 3,
        dustUsd = 2.0,
    )

private const val TIER_DEFAULT_INPUT = "build/research/funding-history.jsonl"
private const val TIER_PERP_SUFFIX = "-PERP"
private const val ANNUAL_HOURS_TIER = 8_760.0
private const val PERCENT_TIER = 100.0
private const val MIN_YEARS_TIER = 0.25
private const val MAE_SAFETY_TIER = 1.5
private const val DATE_CHARS_TIER = 10
private const val TOP_ROWS = 8
private const val STALE_SERIES_DAYS = 30L
private const val AGREE = "agree"
private const val NOT_APPLICABLE = "n/a"

// VIP 1, read from the venue rather than assumed. Spot 0.16%/0.07%, perps 0.030%/0.015%, two legs each.
private const val ROUND_TRIP_TAKER = 2 * 0.0016 + 2 * 0.00030
private const val ROUND_TRIP_MAKER = 2 * 0.0007 + 2 * 0.00015

// Pre-registered bars, from plans/carry-quality-tier-v1.md.
private const val MIN_UTILISATION = 0.10
private const val MIN_WINDOW_DAYS = 5.0
private const val MIN_NET_TIER = 0.08
private const val MAX_TERMINAL_SHARE = 0.50
