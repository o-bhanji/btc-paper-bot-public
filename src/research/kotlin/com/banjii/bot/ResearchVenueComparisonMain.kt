package com.banjii.bot

import com.banjii.bot.carry.CarryIntent
import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.carry.signal.SignalVerdict
import com.banjii.bot.carry.signal.verdict
import com.banjii.bot.exchange.coinbase.CoinbaseExchangePublicClient
import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import com.banjii.bot.research.CarryRuleSimulator
import com.banjii.bot.research.FundingHistory
import com.banjii.bot.research.FundingHistoryFile
import com.banjii.bot.research.SpotHedgeCapital
import java.io.File
import java.net.URI
import java.time.Instant

/**
 * Does Kraken's wider universe beat Coinbase's cheaper fees?
 *
 * Pre-registration: `plans/venue-comparison-v1.md`.
 *
 * The same deployed rule over each venue's own real universe at its own real costs. Kraken publishes a
 * full year of hourly funding, so this is measured rather than extrapolated off the end of the breadth
 * curve.
 *
 * Both archives are clipped to their overlapping dates, so neither arm sees a period the other did not.
 *
 * Usage: ./gradlew runResearchVenueComparison
 */
fun main() {
    println("=== VENUE COMPARISON — COINBASE vs KRAKEN ===")
    println("Pre-registration: plans/venue-comparison-v1.md")
    println("Deployed rule throughout: enter >30%, exit <0%, ${VC_RULE.maxPositions} slots.")
    println()

    val coinbase = FundingHistoryFile.load(File(VC_COINBASE_FILE))
    val kraken = FundingHistoryFile.load(File(VC_KRAKEN_FILE))
    if (coinbase.isEmpty() || kraken.isEmpty()) {
        println("  BLOCKED: need both archives. Coinbase=${coinbase.size} Kraken=${kraken.size}")
        return
    }

    val international = CoinbaseInternationalPublicClient()
    val catalogue = runCatching { international.perpetualInstruments() }.getOrElse { emptyList() }
    val cbWeights = runCatching { international.collateralWeights() }.getOrElse { emptyMap() }
    val spot = runCatching { CoinbaseExchangePublicClient().spotBaseCurrencies() }.getOrElse { emptySet() }
    if (catalogue.isEmpty() || spot.isEmpty()) {
        println("  BLOCKED: Coinbase catalogue unreadable, cannot resolve its hedgeable universe.")
        return
    }
    val trading = catalogue.filterNot { it.isDelisted }.map { it.symbol.removeSuffix(VC_PERP) }.toSet()
    val cbHedgeable = coinbase.filterKeys { it.removeSuffix(VC_PERP).let { a -> a in trading && a in spot } }

    val from = maxOf(spanStart(cbHedgeable), spanStart(kraken))
    val to = minOf(spanEnd(cbHedgeable), spanEnd(kraken))
    println("  Coinbase archive ${spanStart(cbHedgeable)} .. ${spanEnd(cbHedgeable)}  (${cbHedgeable.size} hedgeable)")
    println("  Kraken   archive ${spanStart(kraken)} .. ${spanEnd(kraken)}  (${kraken.size} hedgeable)")
    println("  overlap clipped to $from .. $to")
    println()

    // Liquidity filter, applied to BOTH venues at the same threshold.
    //
    // Without it the study measures which venue lists more untradeable micro-caps. Kraken's highest
    // Account-specific historical detail omitted.
    // extreme precisely because the book is too thin for anyone to arbitrage it.
    val krVolumes = krakenDailyVolumes()
    val cbVolumes = coinbaseDailyVolumes(international, catalogue)
    // Account-specific historical detail omitted.
    // threshold would be choosing the answer. Every threshold is reported.
    var judged: Pair<VenueArm, List<VenueArm>>? = null
    VC_LIQUIDITY_THRESHOLDS.forEach { minimum ->
        val cbLiquid = cbHedgeable.filterKeys { (cbVolumes[it.removeSuffix(VC_PERP)] ?: 0.0) >= minimum }
        val krLiquid = kraken.filterKeys { (krVolumes[it.removeSuffix(VC_PERP)] ?: 0.0) >= minimum }
        println(
            "  ===== liquidity filter >= \$%,.0f/day  ->  Coinbase %d, Kraken %d ====="
                .format(minimum, cbLiquid.size, krLiquid.size),
        )
        val cb = clip(cbLiquid, from, to)
        val kr = clip(krLiquid, from, to)
        if (cb.isEmpty() || kr.isEmpty()) {
            println("      one side empty at this threshold")
            println()
            return@forEach
        }
        val a = runVenue("COINBASE", cb, cbWeights, VC_CB_TAKER, VC_CB_MAKER)
        val b = runVenue("KRAKEN all-Kraken", kr, KRAKEN_WEIGHTS, VC_KR_TAKER, VC_KR_MAKER)
        val c = runVenue("KRAKEN split (ceiling)", kr, KRAKEN_WEIGHTS, VC_SPLIT_TAKER, VC_SPLIT_MAKER)
        println()
        if (minimum == VC_LIQUID_MIN) judged = a to listOf(b, c)
    }
    judged?.let { (a, rest) -> verdictOn(a, rest) }
}

/** Live 24h quote volume per Kraken perp, keyed by bare coin name. */
private fun krakenDailyVolumes(): Map<String, Double> {
    val body = runCatching { URI(VC_KRAKEN_TICKERS).toURL().readText() }.getOrNull() ?: return emptyMap()
    val out = HashMap<String, Double>()
    Regex("\\{[^{}]*\\}").findAll(body).forEach { m ->
        val chunk = m.value
        val symbol = Regex("\"symbol\":\"(PF_[A-Z0-9]+)USD\"").find(chunk)?.groupValues?.get(1) ?: return@forEach
        val volume = Regex("\"volumeQuote\":([0-9.eE+-]+)").find(chunk)?.groupValues?.get(1)?.toDoubleOrNull()
        if (volume != null) out[symbol.removePrefix("PF_")] = volume
    }
    return out
}

/** Coinbase's own daily notional, averaged over what the venue returns. */
private fun coinbaseDailyVolumes(
    client: CoinbaseInternationalPublicClient,
    catalogue: List<CoinbaseInternationalPublicClient.Instrument>,
): Map<String, Double> {
    val live = catalogue.filterNot { it.isDelisted }.map { it.symbol }
    val rows = runCatching { client.dailyVolumes(live) }.getOrElse { emptyList() }
    if (rows.isEmpty()) return emptyMap()
    return rows.groupBy { it.instrument.removeSuffix(VC_PERP) }
        .mapValues { (_, v) -> v.map { it.notional }.average() }
}

private class VenueArm(
    val label: String,
    val netTaker: Double,
    val netMaker: Double,
    val gross: Double,
    val trips: Int,
    val topShare: Double,
    val topCoin: String,
    val instruments: Int,
)

private fun spanStart(h: Map<String, FundingHistory>) = h.values.minOf { it.times.first() }

private fun spanEnd(h: Map<String, FundingHistory>) = h.values.maxOf { it.times.last() }

private fun clip(
    h: Map<String, FundingHistory>,
    from: Instant,
    to: Instant,
): Map<String, FundingHistory> =
    h.mapNotNull { (name, series) ->
        val keep = series.times.indices.filter { !series.times[it].isBefore(from) && !series.times[it].isAfter(to) }
        if (keep.size < VC_MIN_HOURS) {
            null
        } else {
            name to
                FundingHistory(
                    series.instrument,
                    keep.map { series.times[it] },
                    keep.map { series.rates[it] },
                    keep.map { series.marks[it] },
                )
        }
    }.toMap()

@Suppress("LongMethod")
private fun runVenue(
    label: String,
    universe: Map<String, FundingHistory>,
    weights: Map<String, Double>,
    taker: Double,
    maker: Double,
): VenueArm {
    val levels =
        universe.mapValues { (_, s) -> s.times.zip(CarryRuleSimulator.trailingAnnualised(s)).toMap() }
    val rates = universe.mapValues { (_, s) -> s.times.zip(s.rates).toMap() }
    val marks = universe.mapValues { (_, s) -> s.times.zip(s.marks).toMap() }
    val timeline = universe.values.flatMap { it.times }.distinct().sorted()

    val open = mutableMapOf<String, Double>()
    val perCoin = mutableMapOf<String, Double>()
    val adverse = mutableMapOf<String, Double>()
    val entryMark = mutableMapOf<String, Double>()
    var collected = 0.0
    var trips = 0

    timeline.forEach { time ->
        open.keys.toList().forEach { instrument ->
            val level = levels[instrument]?.get(time)
            val mark = marks[instrument]?.get(time)
            val entry = entryMark[instrument]
            if (mark != null && entry != null && entry > 0.0) {
                val move = (mark - entry) / entry
                val asset = instrument.removeSuffix(VC_PERP)
                if (move > (adverse[asset] ?: 0.0)) adverse[asset] = move
            }
            if (level == null || verdict(level, CarryIntent.HOLDING, VC_RULE) == SignalVerdict.EXIT) {
                collected += open.remove(instrument) ?: 0.0
                entryMark.remove(instrument)
                trips++
            } else {
                val paid = rates[instrument]?.get(time) ?: 0.0
                open[instrument] = (open[instrument] ?: 0.0) + paid
                perCoin[instrument] = (perCoin[instrument] ?: 0.0) + paid
            }
        }
        universe.keys.filterNot { it in open }
            .mapNotNull { i -> levels[i]?.get(time)?.let { i to it } }
            .filter { (_, level) -> verdict(level, null, VC_RULE, open.size) == SignalVerdict.ENTER }
            .sortedByDescending { it.second }
            .take(VC_RULE.maxPositions - open.size)
            .forEach { (i, _) ->
                open[i] = 0.0
                marks[i]?.get(time)?.let { entryMark[i] = it }
            }
    }

    val years = (timeline.size / VC_ANNUAL_HOURS).coerceAtLeast(VC_MIN_YEARS)
    // Positive contributors only: a negative share would drag the weighted divisor below 1.0, which
    // capitalDivisor cannot return.
    val positive = perCoin.filterValues { it > 0.0 }
    val positiveTotal = positive.values.sum()
    val divisor =
        if (positiveTotal <= 0.0) {
            1.0
        } else {
            positive.entries.sumOf { (i, share) ->
                val w = weights[i.removeSuffix(VC_PERP)] ?: 0.0
                SpotHedgeCapital.capitalDivisor(w, (adverse[i.removeSuffix(VC_PERP)] ?: 0.0) * VC_MAE) *
                    (share / positiveTotal)
            }
        }
    val netTaker = (collected - trips * taker) / VC_RULE.maxPositions / years / divisor
    val netMaker = (collected - trips * maker) / VC_RULE.maxPositions / years / divisor
    val top = perCoin.maxByOrNull { it.value }
    val grossAll = perCoin.values.sum()
    val topShare = if (grossAll > 0.0) (top?.value ?: 0.0) / grossAll else 0.0

    val line = "  %-24s n=%3d  trips %4d  gross %+8.2f%%  taker %+7.2f%%  maker %+7.2f%%  div %.2f  top %s %.0f%%"
    println(
        line.format(
            label,
            universe.size,
            trips,
            collected * VC_PCT,
            netTaker * VC_PCT,
            netMaker * VC_PCT,
            divisor,
            (top?.key ?: "-").removeSuffix(VC_PERP),
            topShare * VC_PCT,
        ),
    )
    return VenueArm(label, netTaker, netMaker, collected, trips, topShare, top?.key ?: "-", universe.size)
}

private fun verdictOn(
    coinbase: VenueArm,
    kraken: List<VenueArm>,
) {
    val realistic = kraken.first()
    println("  ================ PRE-REGISTERED CRITERIA ================")
    println("  Judged on the all-Kraken arm; the split arm ignores transfer cost and is a ceiling.")
    val lift = if (coinbase.netTaker != 0.0) realistic.netTaker / coinbase.netTaker - 1.0 else Double.NaN
    val c1 = realistic.netTaker > coinbase.netTaker
    val c2 = realistic.netTaker >= coinbase.netTaker * (1.0 + VC_REQUIRED_LIFT)
    val c3 = realistic.topShare <= coinbase.topShare + VC_MAX_DRIFT
    val c4 = realistic.netMaker >= coinbase.netMaker * (1.0 + VC_REQUIRED_LIFT)
    println(
        "    1  beats Coinbase ................ %+.2f%% vs %+.2f%%  %s"
            .format(realistic.netTaker * VC_PCT, coinbase.netTaker * VC_PCT, mkv(c1)),
    )
    println(
        "    2  by >= %.0f%% relative ............ %+.1f%%  %s"
            .format(VC_REQUIRED_LIFT * VC_PCT, lift * VC_PCT, mkv(c2)),
    )
    println(
        "    3  concentration no worse ......... %.0f%% vs %.0f%%  %s"
            .format(realistic.topShare * VC_PCT, coinbase.topShare * VC_PCT, mkv(c3)),
    )
    println(
        "    4  holds at maker cost ............ %+.2f%% vs %+.2f%%  %s"
            .format(realistic.netMaker * VC_PCT, coinbase.netMaker * VC_PCT, mkv(c4)),
    )
    println()
    println(
        if (c1 && c2 && c3 && c4) {
            "    RESULT: Kraken is better even after its costs."
        } else {
            "    RESULT: Kraken is NOT shown to be better once its costs are charged."
        },
    )
    val split = kraken.last()
    println()
    println("  The split structure would reach %+.2f%%/yr taker before transfer costs.".format(split.netTaker * VC_PCT))
}

private fun mkv(p: Boolean) = if (p) "PASS" else "FAIL"

private const val VC_COINBASE_FILE = "build/research/funding-history.jsonl"
private const val VC_KRAKEN_FILE = "build/research/kraken-funding-history.jsonl"
private const val VC_PERP = "-PERP"
private const val VC_ANNUAL_HOURS = 8_760.0
private const val VC_MIN_YEARS = 1.0 / 365
private const val VC_MIN_HOURS = 720
private const val VC_PCT = 100.0
private const val VC_MAE = 1.5
private const val VC_REQUIRED_LIFT = 0.30
private const val VC_MAX_DRIFT = 0.10
private const val VC_KRAKEN_TICKERS = "https://futures.kraken.com/derivatives/api/v3/tickers"

/**
 * Minimum current daily volume for an instrument to be considered tradeable.
 *
 * Not arbitrary: the depth scan found the liquid band starts around here, and below it the order book
 * within 0.2% of mid is smaller than a single position.
 */
private const val VC_LIQUID_MIN = 500_000.0

/** Every threshold is reported; VC_LIQUID_MIN is the one the criteria are judged on. */
private val VC_LIQUIDITY_THRESHOLDS = listOf(0.0, 50_000.0, 100_000.0, 500_000.0, 2_000_000.0)

/** Coinbase VIP 1: spot 0.16/0.07, perp 0.030/0.015, each leg twice. */
private const val VC_CB_TAKER = 2 * 0.0016 + 2 * 0.00030
private const val VC_CB_MAKER = 2 * 0.0007 + 2 * 0.00015

/** Kraken EEA: spot 0.40/0.25, futures 0.05/0.02, each leg twice. */
private const val VC_KR_TAKER = 2 * 0.0040 + 2 * 0.00050
private const val VC_KR_MAKER = 2 * 0.0025 + 2 * 0.00020

/** Coinbase spot with Kraken perp. Excludes two on-chain transfers, so it is a ceiling. */
private const val VC_SPLIT_TAKER = 2 * 0.0016 + 2 * 0.00050
private const val VC_SPLIT_MAKER = 2 * 0.0007 + 2 * 0.00020

/** Kraken's published derivatives haircuts, as collateral weights. Absent means not collateral. */
private val KRAKEN_WEIGHTS =
    buildMap {
        listOf("USD", "CAD", "EUR", "GBP", "AUD", "CHF").forEach { put(it, 1.0) }
        listOf("USDC", "USDT").forEach { put(it, 0.995) }
        listOf("BTC", "ETH").forEach { put(it, 0.99) }
        put("PAXG", 0.97)
        put("XRP", 0.95)
        listOf("DOT", "SOL", "ADA", "LTC").forEach { put(it, 0.925) }
        listOf("ALGO", "FET", "ARB", "AVAX", "TIA", "LINK", "ATOM", "CRV", "ENA", "ONDO", "SEI", "TRX", "UNI")
            .forEach { put(it, 0.90) }
        listOf("WIF", "FARTCOIN", "FIL", "HYPE", "INJ", "KAS", "KSM", "MINA", "PEPE", "SHIB", "SPX", "GRT")
            .forEach { put(it, 0.80) }
    }

private val VC_RULE =
    CarryConfig(
        enabled = true,
        live = false,
        entryAnnualised = 0.30,
        exitAnnualised = 0.0,
        positionUsd = 50.0,
        maxPositions = 3,
        dustUsd = 2.0,
    )
