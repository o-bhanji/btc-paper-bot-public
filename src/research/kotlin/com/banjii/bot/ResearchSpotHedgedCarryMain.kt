package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseExchangePublicClient
import com.banjii.bot.exchange.coinbase.CoinbaseInternationalPublicClient
import com.banjii.bot.research.SpotHedgeCapital
import java.io.File
import java.time.Instant

/**
 * Measures what a self-collateralised spot hedge would have paid over the past year.
 *
 * Hold the coin, short its own perp. The price cancels exactly, the coin collateralises its own short,
 * and what remains is the funding payment. This is the term that survived
 * `plans/funding-carry-cross-section-v1.md`: carry was positive in both halves of that study at about
 * +9.3%/yr gross, and it failed only because price drift swamped it. Here there is no drift.
 *
 * Criteria are fixed in `plans/spot-hedged-funding-carry-v1.md` and were written before any yield was
 * computed. This file produces numbers; that document decides what they mean.
 *
 * Usage:
 *   ./gradlew runResearchSpotHedgedCarry
 */
fun main() {
    val inputPath = System.getenv("FUNDING_FILE")?.ifBlank { null } ?: SPOT_DEFAULT_INPUT

    println("=== SPOT-HEDGED FUNDING CARRY ===")
    println("Pre-registration: plans/spot-hedged-funding-carry-v1.md")
    println()

    val series = loadFundingSeries(File(inputPath))
    if (series.isEmpty()) {
        println("  No data at $inputPath — run runResearchFundingHistoryBackfill first.")
        return
    }

    val universe = tripleIntersection()
    if (universe.isEmpty()) {
        println("  Could not build the universe — venue lookup failed.")
        return
    }
    println("  ${series.size} instruments in file, ${universe.size} in the perp+spot+collateral universe")
    println()

    val results =
        universe.mapNotNull { (asset, weight) ->
            series["$asset-PERP"]?.let { evaluate(asset, weight, it) }
        }.sortedByDescending { it.netOnCapital(MID_SPOT_FEE) }

    if (results.isEmpty()) {
        println("  No universe instrument had funding history.")
        return
    }

    reportCoins(results)
    println()
    reportFeeSensitivity(results)
    println()
    reportVerdict(results)
}

// ---------------------------------------------------------------------------------------------
// Universe
// ---------------------------------------------------------------------------------------------

/**
 * Coins that are perp-traded, spot-buyable **and** collateral-eligible, mapped to collateral weight.
 *
 * All three are required: no spot leg means no hedge, and no collateral eligibility means the coin
 * cannot back its own short and the capital divisor doubles.
 */
private fun tripleIntersection(): Map<String, Double> {
    val international = CoinbaseInternationalPublicClient()
    val perps =
        international.perpetualInstruments()
            .filterNot { it.isDelisted }
            .map { it.symbol.removeSuffix(PERP_ONLY_SUFFIX) }
            .toSet()
    val collateral = international.collateralWeights()
    val spot = CoinbaseExchangePublicClient().spotBaseCurrencies()
    return collateral.filterKeys { it in perps && it in spot }
}

// ---------------------------------------------------------------------------------------------
// Evaluation
// ---------------------------------------------------------------------------------------------

private class FundingSeries(val times: List<Instant>, val rates: List<Double>, val marks: List<Double>)

private class CoinResult(
    val asset: String,
    val weight: Double,
    val hours: Int,
    val grossYield: Double,
    val persistence: Double,
    val maxAdverseMove: Double,
    val divisor: Double,
    val firstHalfYield: Double,
    val secondHalfYield: Double,
) {
    val halvesAgree get() = (firstHalfYield > 0.0) == (secondHalfYield > 0.0)

    /** Annualised return on total committed capital, after one round trip of fees. */
    fun netOnCapital(spotFee: Double): Double {
        val years = hours / ANNUAL_HOURS_SPOT
        val roundTrip = SPOT_LEGS * spotFee + PERP_LEGS * PERP_FEE
        return (grossYield - roundTrip / years.coerceAtLeast(MIN_YEARS)) / divisor
    }
}

private fun evaluate(
    asset: String,
    weight: Double,
    series: FundingSeries,
): CoinResult? {
    if (series.rates.size < MIN_HOURS) return null
    val years = series.rates.size / ANNUAL_HOURS_SPOT
    val grossYield = series.rates.sum() / years
    val positive = series.rates.count { it > 0.0 }.toDouble() / series.rates.size
    val maxAdverse = maximumRunUp(series.marks)
    val mid = series.rates.size / 2
    return CoinResult(
        asset = asset,
        weight = weight,
        hours = series.rates.size,
        grossYield = grossYield,
        persistence = positive,
        maxAdverseMove = maxAdverse,
        divisor = SpotHedgeCapital.capitalDivisor(weight, maxAdverse * MAE_SAFETY_MULTIPLE),
        firstHalfYield = series.rates.take(mid).sum(),
        secondHalfYield = series.rates.drop(mid).sum(),
    )
}

/**
 * Largest rise from any earlier low to any later high — the worst case for a short entered at any
 * point in the window, which is what sizes the collateral buffer.
 */
private fun maximumRunUp(marks: List<Double>): Double {
    var lowest = Double.MAX_VALUE
    var worst = 0.0
    marks.forEach { mark ->
        if (mark <= 0.0) return@forEach
        if (mark < lowest) lowest = mark
        if (lowest > 0.0 && lowest != Double.MAX_VALUE) worst = maxOf(worst, mark / lowest - 1.0)
    }
    return worst
}

// ---------------------------------------------------------------------------------------------
// Loading
// ---------------------------------------------------------------------------------------------

private fun loadFundingSeries(file: File): Map<String, FundingSeries> {
    if (!file.exists()) return emptyMap()
    val raw = HashMap<String, MutableList<Triple<Instant, Double, Double>>>()
    file.forEachLine { line ->
        if (line.isBlank()) return@forEachLine
        val instrument = line.jsonString("instrument") ?: return@forEachLine
        val eventTime = line.jsonString("eventTime")?.let(Instant::parse) ?: return@forEachLine
        val rate = line.jsonNumber("fundingRate") ?: return@forEachLine
        val mark = line.jsonNumber("markPrice") ?: return@forEachLine
        raw.getOrPut(instrument) { mutableListOf() } += Triple(eventTime, rate, mark)
    }
    return raw.mapValues { (_, rows) ->
        val sorted = rows.sortedBy { it.first }
        FundingSeries(sorted.map { it.first }, sorted.map { it.second }, sorted.map { it.third })
    }
}

private fun String.jsonString(name: String): String? {
    val marker = "\"$name\":\""
    val start = indexOf(marker).takeIf { it >= 0 }?.plus(marker.length) ?: return null
    val end = indexOf('"', start).takeIf { it >= 0 } ?: return null
    return substring(start, end)
}

private fun String.jsonNumber(name: String): Double? {
    val marker = "\"$name\":"
    val start = indexOf(marker).takeIf { it >= 0 }?.plus(marker.length) ?: return null
    var end = start
    while (end < length && this[end] != ',' && this[end] != '}') end++
    return substring(start, end).trim().toDoubleOrNull()
}

// ---------------------------------------------------------------------------------------------
// Reporting
// ---------------------------------------------------------------------------------------------

private fun reportCoins(results: List<CoinResult>) {
    println("  PER COIN (annualised, mid spot-fee assumption)")
    println(
        "    %-10s %8s %8s %9s %8s %8s %7s".format(
            "asset",
            "gross",
            "net/cap",
            "positive",
            "maxRise",
            "divisor",
            "halves",
        ),
    )
    results.forEach { row ->
        println(
            "    %-10s %+7.2f%% %+7.2f%% %8.1f%% %7.0f%% %8.2f %7s".format(
                row.asset,
                row.grossYield * PERCENT_SPOT,
                row.netOnCapital(MID_SPOT_FEE) * PERCENT_SPOT,
                row.persistence * PERCENT_SPOT,
                row.maxAdverseMove * PERCENT_SPOT,
                row.divisor,
                if (row.halvesAgree) "agree" else "DIFFER",
            ),
        )
    }
}

/**
 * The perp fee is measured; the spot fee is not, and Advanced Trade spot runs an order of magnitude
 * above the INTX perp schedule at low volume. Reported as a range until the account's real tier is read.
 */
private fun reportFeeSensitivity(results: List<CoinResult>) {
    println("  FEE SENSITIVITY — perp leg measured at 0.0299%, spot leg unknown")
    println("    %-22s %12s %12s".format("spot fee assumption", "qualifying", "best net/cap"))
    listOf("optimistic 0.05%" to LOW_SPOT_FEE, "mid 0.25%" to MID_SPOT_FEE, "retail 0.60%" to HIGH_SPOT_FEE)
        .forEach { (label, fee) ->
            val qualifying = results.filter { it.qualifies(fee) }
            println(
                "    %-22s %12d %11.2f%%".format(
                    label,
                    qualifying.size,
                    (results.maxOfOrNull { it.netOnCapital(fee) } ?: 0.0) * PERCENT_SPOT,
                ),
            )
        }
}

private fun CoinResult.qualifies(spotFee: Double) =
    netOnCapital(spotFee) >= MIN_NET_ON_CAPITAL && persistence >= MIN_PERSISTENCE && halvesAgree

private fun reportVerdict(results: List<CoinResult>) {
    val qualifying = results.filter { it.qualifies(MID_SPOT_FEE) }
    val enough = qualifying.size >= MIN_QUALIFYING_COINS
    println("  VERDICT AGAINST THE PRE-REGISTERED CRITERIA (mid fee)")
    println("    1. net on total capital >= 8% ..... ${qualifying.isNotEmpty().mark()} (${qualifying.size} coins clear it)")
    println("    2. persistence >= 70% ............. ${results.any { it.persistence >= MIN_PERSISTENCE }.mark()}")
    println("    3. at least 10 coins qualify ...... ${enough.mark()}")
    println("    4. split halves agree ............. ${results.any { it.halvesAgree }.mark()}")
    println()
    if (enough) {
        println("    Criteria met by ${qualifying.size} coins: ${qualifying.joinToString { it.asset }}")
        println("    Next: read the account's real spot fee tier, then a small live test.")
    } else {
        println("    FAILED. Per the plan: below 10 qualifying coins is too thin to diversify")
        println("    delisting and liquidation risk. No re-cut, no lowering the bar.")
    }
}

private fun Boolean.mark() = if (this) "PASS" else "FAIL"

private const val SPOT_DEFAULT_INPUT = "build/research/funding-history.jsonl"
private const val PERP_ONLY_SUFFIX = "-PERP"
private const val ANNUAL_HOURS_SPOT = 8_760.0
private const val PERCENT_SPOT = 100.0
private const val MIN_HOURS = 720
private const val MIN_YEARS = 0.25
private const val MAE_SAFETY_MULTIPLE = 1.5
private const val PERP_FEE = 0.0002989
private const val SPOT_LEGS = 2.0
private const val PERP_LEGS = 2.0
private const val LOW_SPOT_FEE = 0.0005
private const val MID_SPOT_FEE = 0.0025
private const val HIGH_SPOT_FEE = 0.006
private const val MIN_NET_ON_CAPITAL = 0.08
private const val MIN_PERSISTENCE = 0.70
private const val MIN_QUALIFYING_COINS = 10
