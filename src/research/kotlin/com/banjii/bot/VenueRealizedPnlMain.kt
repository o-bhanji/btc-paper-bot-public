package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import kotlin.math.abs

/**
 * Realised profit and loss per position, rebuilt from the venue's own fills.
 *
 * The instrument this project has never had. Three separate P&L figures were published and retracted
 * because every local record is unfit for the job: `paper-bot-real-execution-costs` has quantity
 * residuals and partly synthetic exit rows ([[execution-costs-data-model]]), the equity curve is
 * account-level and cannot attribute a single asset, and the position-outcome table keeps the peak
 * and the final stop but never the exit price.
 *
 * This reads nothing of ours. Coinbase reports, per order, the filled size, the average fill price
 * and the fee actually charged; positions are reconstructed by walking those fills in fill-time
 * order and netting them down. What comes out is arithmetic on exchange data, not inference.
 *
 * **Fees are included.** A gross figure would flatter every result here, where fees have historically
 * exceeded gross profit.
 *
 * Usage: PRODUCT_ID=BTC-PERP-INTX SINCE=2026-08-12T00:00:00Z ./gradlew runVenueRealizedPnl
 */
fun main() {
    val products = resolveProducts()
    val since =
        System.getenv("SINCE")?.ifBlank { null }?.let(Instant::parse)
            ?: Instant.now().minusSeconds(DEFAULT_LOOKBACK_SECONDS)

    val client =
        CoinbaseReadOnlyClient(
            apiKey = requireEnvOrFail("COINBASE_API_KEY"),
            rawSecret = requireEnvOrFail("COINBASE_API_SECRET"),
        )

    println("=== REALISED P&L, FROM VENUE FILLS ===")
    println("Since: $since")

    val fleet = mutableListOf<ClosedPosition>()
    products.forEach { (label, productId) ->
        println()
        println("--- $label ($productId) ---")
        val pages =
            runCatching { client.fetchAllHistoricalOrdersRaw(productId, since) }
                .getOrElse {
                    println("  FAILED — ${it.message?.take(FAILURE_LIMIT)}")
                    return@forEach
                }
        val mapper = jacksonObjectMapper()
        val fills = pages.flatMap { parseFills(mapper.readTree(it)["orders"]) }.sortedBy { it.at }
        println("  ${fills.size} fills across ${pages.size} page(s)")
        val positions = reconstructPositions(fills)
        if (positions.isEmpty()) {
            println("  ${fills.size} fills, no closed position in this window.")
            return@forEach
        }
        printPositions(positions)
        printSummary(positions, indent = "  ")
        printCashflowCheck(fills, positions)
        printFeeComposition(fills)
        fleet += positions
    }

    if (products.size > 1 && fleet.isNotEmpty()) {
        println()
        println("=== FLEET TOTAL ===")
        printSummary(fleet, indent = "  ")
    }

    if (fleet.isNotEmpty()) {
        printBySide(fleet)
    }

    println()
    println("Every figure is net of the fees Coinbase actually charged, on Coinbase's own fill")
    println("prices. Nothing here comes from our records. Positions still open are excluded —")
    println("only closed round trips can have a realised result.")
}

/**
 * `SYMBOLS` for a fleet run, `PRODUCT_ID` for one product, and the whole fleet by default.
 *
 * A fleet total assembled by hand across four separate runs is an arithmetic mistake waiting to
 * happen, on the one number that matters most.
 */
private fun resolveProducts(): List<Pair<String, String>> {
    System.getenv("PRODUCT_ID")?.ifBlank { null }?.let { return listOf(it to it) }
    val symbols =
        (System.getenv("SYMBOLS")?.ifBlank { null } ?: "BTCEUR,ETHEUR,SOLEUR,XRPEUR")
            .split(",")
            .map { it.trim().uppercase() }
            .filter { it.isNotEmpty() }
    return symbols.mapNotNull { symbol -> productIdFor(symbol)?.let { symbol to it } }
}

private fun productIdFor(symbol: String): String? =
    when (symbol) {
        "BTCEUR" -> "BTC-PERP-INTX"
        "ETHEUR" -> "ETH-PERP-INTX"
        "SOLEUR" -> "SOL-PERP-INTX"
        "XRPEUR" -> "XRP-PERP-INTX"
        else -> {
            println("  $symbol: unsupported symbol")
            null
        }
    }

private fun printPositions(positions: List<ClosedPosition>) {
    println(
        "  %-20s %-6s %10s %10s %10s %9s %9s %9s %8s %-7s".format(
            "closed",
            "side",
            "qty",
            "entry",
            "exit",
            "gross",
            "fees",
            "net",
            "holdMin",
            "exit",
        ),
    )
    positions.forEach { p ->
        println(
            "  %-20s %-6s %10.6f %10.4f %10.4f %9.4f %9.4f %9.4f %8.1f %-7s".format(
                p.closedAt.toString().take(TIMESTAMP_WIDTH),
                p.side,
                p.quantity,
                p.entryPrice,
                p.exitPrice,
                p.gross,
                p.fees,
                p.net,
                p.holdMinutes,
                if (p.closedByStop) "STOP" else "SIGNAL",
            ),
        )
    }
}

/** Account-specific historical notes omitted from the public source. */
private fun printBySide(positions: List<ClosedPosition>) {
    println()
    println("=== BY SIDE ===")
    listOf("LONG", "SHORT").forEach { side ->
        val group = positions.filter { it.side == side }
        if (group.isEmpty()) {
            println()
            println("--- $side ---")
            println("  none closed in this window")
            return@forEach
        }
        println()
        println("--- $side ---")
        printSummary(group, indent = "  ")
    }
}

private fun printSummary(
    positions: List<ClosedPosition>,
    indent: String,
) {
    val nets = positions.map { it.net }
    val total = nets.sum()
    val wins = nets.count { it > 0.0 }
    val fees = positions.sumOf { it.fees }
    val notional = positions.sumOf { it.entryPrice * it.quantity }
    println("${indent}closed positions       %d".format(positions.size))
    println("${indent}total net              EUR %+.4f".format(total))
    println("${indent}mean per position      EUR %+.4f".format(total / positions.size))
    println("${indent}median per position    EUR %+.4f".format(median(nets)))
    println(
        "${indent}win rate               %.1f%%  (%d of %d)"
            .format(wins * PERCENT / positions.size, wins, positions.size),
    )
    println("${indent}gross before fees      EUR %+.4f".format(total + fees))
    println("${indent}total fees             EUR %.4f".format(fees))
    if (total + fees > 0.0) {
        println("${indent}fees as %% of gross     %.0f%%".format(fees / (total + fees) * PERCENT))
    }
    if (notional > 0.0) {
        println("${indent}net as %% of notional   %+.4f%%".format(total / notional * PERCENT))
    }
}

/**
 * What the fee bill is made of, and what is still available to save.
 *
 * Fees are 135% of gross edge across the whole history, so the cost structure — not signal quality —
 * is what decides whether this system nets anything. That makes the maker/taker split the number to
 * watch: each fill is classified by its own effective rate rather than by anything we recorded, so a
 * passive fill that silently paid taker cannot hide.
 *
 * The counterfactuals are floors, not forecasts. "All maker" is unreachable while stops exist — a
 * triggered stop must cross the book — so it bounds the prize rather than describing a plan.
 */
private fun printFeeComposition(fills: List<Fill>) {
    val priced = fills.filter { it.price * it.size > 0.0 && it.fee > 0.0 }
    if (priced.isEmpty()) return
    val notional = priced.sumOf { it.price * it.size }
    val fees = priced.sumOf { it.fee }
    val midpoint = (MAKER_RATE + TAKER_RATE) / 2.0
    val maker = priced.filter { it.fee / (it.price * it.size) < midpoint }
    val taker = priced - maker.toSet()

    fun leg(
        label: String,
        group: List<Fill>,
    ) {
        if (group.isEmpty()) {
            println("  %-6s                 none".format(label))
            return
        }
        val legNotional = group.sumOf { it.price * it.size }
        val legFees = group.sumOf { it.fee }
        println(
            "  %-6s %5d fills     EUR %8.4f  (%2.0f%% of fees, rate %.5f%%)".format(
                label,
                group.size,
                legFees,
                legFees / fees * PERCENT,
                legFees / legNotional * PERCENT,
            ),
        )
    }

    println("  --- fee composition ---")
    println("  effective rate         %.5f%% of notional".format(fees / notional * PERCENT))
    leg("maker", maker)
    leg("taker", taker)
    println(
        "  if every fill were maker: EUR %.4f (saves %.4f)".format(
            notional * MAKER_RATE,
            fees - notional * MAKER_RATE,
        ),
    )
}

/**
 * An independent arithmetic on the same fills, to catch the pairing logic being wrong.
 *
 * For a product that starts flat and ends flat, realised P&L is just money received minus money
 * paid, minus fees. No notion of a "position" is involved, so it cannot inherit a bug from
 * [reconstructPositions] — which is the point. If the two disagree, the pairing is at fault.
 *
 * The residual is the honest caveat: the venue window may open mid-position, or a closing fill may
 * exceed the quantity on the books. Either leaves buys and sells unequal, and the cashflow figure is
 * then not comparable — so it is reported rather than quietly reconciled.
 */
private fun printCashflowCheck(
    fills: List<Fill>,
    positions: List<ClosedPosition>,
) {
    val bought = fills.filter { it.isBuy }.sumOf { it.size }
    val sold = fills.filterNot { it.isBuy }.sumOf { it.size }
    val cash = fills.sumOf { if (it.isBuy) -it.price * it.size else it.price * it.size }
    val fees = fills.sumOf { it.fee }
    val paired = positions.sumOf { it.net }
    val residual = bought - sold

    println("  --- cashflow check (independent of pairing) ---")
    println("  bought %.6f, sold %.6f, residual %+.6f".format(bought, sold, residual))
    println("  cashflow net           EUR %+.4f  (money in - money out - fees)".format(cash - fees))
    println("  paired net             EUR %+.4f".format(paired))
    val divergence = (cash - fees) - paired
    println("  divergence             EUR %+.4f".format(divergence))
    if (abs(residual) > RESIDUAL_EPSILON) {
        println("  NOT FLAT — buys and sells differ, so the two figures are not comparable.")
        println("  A window opening mid-position or a discarded flip remainder both do this.")
    } else if (abs(divergence) > DIVERGENCE_EPSILON) {
        println("  DIVERGENT while flat — the pairing logic is wrong, not the data.")
    }
}

private fun median(values: List<Double>): Double {
    if (values.isEmpty()) return 0.0
    val sorted = values.sorted()
    val middle = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2.0
}

private fun requireEnvOrFail(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: error("Missing required environment variable: $name")

private const val DEFAULT_LOOKBACK_SECONDS = 604_800L
private const val FAILURE_LIMIT = 300
private const val TIMESTAMP_WIDTH = 19
private const val PERCENT = 100.0

/** Loose enough to ignore venue rounding on a base quantity, tight enough to catch a lost fill. */
private const val RESIDUAL_EPSILON = 1e-6

/** One cent. Below this the two arithmetics agree for reporting purposes. */
private const val DIVERGENCE_EPSILON = 0.01

/** Account-specific historical notes omitted from the public source. */
private const val MAKER_RATE = 0.0001495
private const val TAKER_RATE = 0.0002989
