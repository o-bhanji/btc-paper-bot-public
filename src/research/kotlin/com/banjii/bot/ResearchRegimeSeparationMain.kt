package com.banjii.bot

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.model.Candle
import com.banjii.bot.research.OutcomeStatistics
import java.time.Duration
import java.time.Instant
import kotlin.math.sqrt

/**
 * Does a three-day regime label carry directional information the deployed five-hour label does not?
 *
 * Predictions are fixed in `plans/regime-window-preregistration-v1.md`, committed before this ran.
 *
 * **The registered metric is a paired difference, and that choice is the whole design.** Absolute
 * separation is nearly meaningless here: the market fell over most of the 3.5 months available, so
 * any labelling that leans short flatters itself. But the same bars are labelled twice — once by the
 * deployed rule, once by a wider variant — and both see the identical market, so the common move
 * cancels in the difference:
 *
 * ```
 * separation = mean(forward move | TREND_UP) - mean(forward move | TREND_DOWN)
 * delta      = separation(variant) - separation(deployed 5h)
 * ```
 *
 * **Windows do not overlap.** Overlapping forward windows have inflated t-statistics on this
 * codebase by roughly 5x before, so bars are thinned to one observation every *h* hours.
 *
 * **No market-neutralisation**, deliberately, unlike every other study here: the claim is about
 * market direction, and neutralising against peers would remove the thing under test.
 *
 * Usage: SYMBOLS=BTCEUR,ETHEUR,SOLEUR,XRPEUR ./gradlew runResearchRegimeSeparation -PfromTimestamp=2026-05-01T00:00:00Z
 */
object ResearchRegimeSeparationMain {
    private data class Observation(val variant: String, val regime: ResearchRegimeWindowMain.Regime, val forward: Double)

    @JvmStatic
    fun main(args: Array<String>) {
        val symbols =
            (System.getenv("SYMBOLS") ?: "BTCEUR,ETHEUR,SOLEUR,XRPEUR")
                .split(",").map { it.trim() }.filter { it.isNotBlank() }
        val from =
            Instant.parse(
                System.getProperty("fromTimestamp") ?: System.getenv("FROM_TIMESTAMP") ?: DEFAULT_FROM,
            )
        // A holdout must end before the sample that generated the hypothesis, or it is not a holdout.
        val to =
            (System.getProperty("toTimestamp") ?: System.getenv("TO_TIMESTAMP"))
                ?.let(Instant::parse)
                ?: Instant.now()

        println("=== DOES A WIDER REGIME WINDOW CARRY DIRECTIONAL INFORMATION? ===")
        println("Pre-registered: plans/regime-window-preregistration-v1.md")
        println("Registered metric is the PAIRED difference against the deployed 5h rule. The absolute")
        println("level is not interpretable on one mostly-falling market; the difference is.")
        println()

        println("  window: $from to $to")
        val series = symbols.associateWith { loadCandles(it, from, to) }.filterValues { it.size > MIN_CANDLES }
        if (series.isEmpty()) {
            println("No candles loaded. Set COINBASE_API_KEY and COINBASE_API_SECRET.")
            return
        }
        series.forEach { (symbol, candles) -> println("  $symbol: ${candles.size} candles") }

        HORIZON_HOURS.forEach { hours -> report(series, hours) }
        // At every horizon, not just one: the primary prediction is made at 4h and 12h, and a sign
        // check run at some other horizon tests a claim nobody made.
        HORIZON_HOURS.forEach { hours -> perAssetSignCheck(series, hours) }
    }

    private fun report(
        series: Map<String, List<Candle>>,
        horizonHours: Int,
    ) {
        val bars = horizonHours * CANDLES_PER_HOUR
        println()
        println("--- FORWARD HORIZON ${horizonHours}h (non-overlapping windows) ---")
        println(
            "  %-22s %11s %11s %13s %9s %10s".format("variant", "UP mean", "DOWN mean", "separation", "n", "vs 5h"),
        )

        val observations = series.entries.flatMap { (_, candles) -> observe(candles, bars) }
        val baseline = separation(observations, VARIANT_NAMES.first())
        // The registered metric is a paired difference against the deployed rule. If the deployed
        // rule has too few labelled windows to have a separation, there is nothing to pair against —
        // and subtracting an absent baseline silently turns the column into a raw separation, which
        // is exactly the level the pre-registration says is uninterpretable here. Refuse instead.
        val baselineUsable = baseline.se > 0.0

        VARIANT_NAMES.forEach { name ->
            val subset = observations.filter { it.variant == name }
            val up = subset.filter { it.regime == ResearchRegimeWindowMain.Regime.TREND_UP }.map { it.forward }
            val down = subset.filter { it.regime == ResearchRegimeWindowMain.Regime.TREND_DOWN }.map { it.forward }
            if (up.size < MIN_ARM || down.size < MIN_ARM) {
                println("  %-22s %11s %11s %13s %9d %10s".format(name, "-", "-", "too few", up.size + down.size, "-"))
                return@forEach
            }
            val sep = separation(observations, name)
            val versusBaseline =
                when {
                    name == VARIANT_NAMES.first() -> "baseline"
                    !baselineUsable -> "NO BASELINE"
                    else -> {
                        val delta = sep.value - baseline.value
                        val deltaSe = sqrt(sep.se * sep.se + baseline.se * baseline.se)
                        if (deltaSe <= 0.0) "NO BASELINE" else "%+.3f (t%+.2f)".format(delta, delta / deltaSe)
                    }
                }
            println(
                "  %-22s %+10.3f%% %+10.3f%% %+8.3f%% %9d %11s".format(
                    name,
                    up.average(),
                    down.average(),
                    sep.value,
                    up.size + down.size,
                    versusBaseline,
                ),
            )
        }
        if (!baselineUsable) {
            println(
                "  NO BASELINE at this horizon: the deployed rule labels a trend on ~4% of bars, so " +
                    "non-overlapping",
            )
            println("  thinning leaves too few windows to form a separation. The registered metric cannot be")
            println("  computed here. Nothing in this block is the pre-registered test.")
            return
        }
        val mde = MDE_MULTIPLIER * baseline.se * sqrt(2.0)
        println("  Detection limit on the paired difference: %.3f%%. Anything smaller is no conclusion.".format(mde))
    }

    /**
     * Signs must agree across assets. Four correlated majors make the pooled sample look larger than
     * the independent information it carries, so a pooled result driven by one asset is not a result.
     */
    private fun perAssetSignCheck(
        series: Map<String, List<Candle>>,
        horizonHours: Int,
    ) {
        println()
        println("--- PER-ASSET SIGN CHECK, ${horizonHours}h horizon (paired difference vs deployed 5h) ---")
        println("  Pooled n overstates independent information across four correlated majors.")
        println()
        println("  %-10s %s".format("asset", VARIANT_NAMES.drop(1).joinToString("") { "%20s".format(it) }))
        val bars = horizonHours * CANDLES_PER_HOUR
        series.forEach { (symbol, candles) ->
            val observations = observe(candles, bars)
            val baselineSeparation = separation(observations, VARIANT_NAMES.first())
            if (baselineSeparation.se <= 0.0) {
                println("  %-10s no deployed-rule baseline at this horizon; nothing to pair against".format(symbol))
                return@forEach
            }
            val baseline = baselineSeparation.value
            val cells =
                VARIANT_NAMES.drop(1).joinToString("") { name ->
                    val subset = observations.filter { it.variant == name }
                    val up = subset.count { it.regime == ResearchRegimeWindowMain.Regime.TREND_UP }
                    val down = subset.count { it.regime == ResearchRegimeWindowMain.Regime.TREND_DOWN }
                    if (up < MIN_ASSET_ARM || down < MIN_ASSET_ARM) {
                        "%20s".format("too few")
                    } else {
                        "%19.3f%%".format(separation(observations, name).value - baseline)
                    }
                }
            println("  %-10s %s".format(symbol, cells))
        }
    }

    private data class Separation(val value: Double, val se: Double)

    private fun separation(
        observations: List<Observation>,
        variant: String,
    ): Separation {
        val subset = observations.filter { it.variant == variant }
        val up = subset.filter { it.regime == ResearchRegimeWindowMain.Regime.TREND_UP }.map { it.forward }
        val down = subset.filter { it.regime == ResearchRegimeWindowMain.Regime.TREND_DOWN }.map { it.forward }
        if (up.size < 2 || down.size < 2) return Separation(0.0, 0.0)
        val upStats = OutcomeStatistics.summarise(up) ?: return Separation(0.0, 0.0)
        val downStats = OutcomeStatistics.summarise(down) ?: return Separation(0.0, 0.0)
        val se = sqrt(upStats.standardError * upStats.standardError + downStats.standardError * downStats.standardError)
        return Separation(upStats.mean - downStats.mean, se)
    }

    /** One observation every [bars] candles, so no two forward windows share data. */
    private fun observe(
        candles: List<Candle>,
        bars: Int,
    ): List<Observation> {
        val closes = candles.map { it.close.toDouble() }
        val labelsByVariant = VARIANTS.associate { it.label to classifyVariant(candles, it) }
        val observations = mutableListOf<Observation>()
        var i = 0
        while (i + bars < closes.size) {
            val forward = (closes[i + bars] - closes[i]) / closes[i] * PERCENT
            labelsByVariant.forEach { (name, labels) ->
                labels.getOrNull(i)?.let { observations += Observation(name, it, forward) }
            }
            i += bars
        }
        return observations
    }

    private fun classifyVariant(
        candles: List<Candle>,
        variant: ResearchRegimeWindowMain.Variant,
    ): List<ResearchRegimeWindowMain.Regime?> = ResearchRegimeWindowMain.classifyForResearch(candles, variant)

    private fun loadCandles(
        symbol: String,
        from: Instant,
        to: Instant,
    ): List<Candle> {
        val apiKey = System.getenv("COINBASE_API_KEY")?.takeIf { it.isNotBlank() } ?: return emptyList()
        val apiSecret = System.getenv("COINBASE_API_SECRET")?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching {
            CoinbaseReadOnlyClient(apiKey = apiKey, rawSecret = apiSecret)
                .fetchCandlesBetween(
                    productId = productIdFor(symbol),
                    granularity = "FIFTEEN_MINUTE",
                    startTime = from.minus(Duration.ofDays(WARMUP_DAYS)),
                    endTime = to,
                )
        }.getOrElse {
            println("  $symbol candles skipped: ${it.message}")
            emptyList()
        }
    }

    private fun productIdFor(symbol: String): String =
        when (symbol.uppercase()) {
            "ETHEUR" -> "ETH-PERP-INTX"
            "SOLEUR" -> "SOL-PERP-INTX"
            "XRPEUR" -> "XRP-PERP-INTX"
            else -> "BTC-PERP-INTX"
        }

    private val VARIANTS =
        listOf(
            ResearchRegimeWindowMain.Variant("deployed 5h dev", window = 20, useSlope = false),
            ResearchRegimeWindowMain.Variant("24h dev", window = 96, useSlope = false),
            ResearchRegimeWindowMain.Variant("72h dev", window = 288, useSlope = false),
            ResearchRegimeWindowMain.Variant("24h slope", window = 96, useSlope = true),
            ResearchRegimeWindowMain.Variant("72h slope", window = 288, useSlope = true),
        )
    private val VARIANT_NAMES = VARIANTS.map { it.label }

    private val HORIZON_HOURS = listOf(4, 12, 24)
    private const val CANDLES_PER_HOUR = 4
    private const val DEFAULT_FROM = "2026-05-01T00:00:00Z"
    private const val PERCENT = 100.0
    private const val MDE_MULTIPLIER = 2.8
    private const val MIN_ARM = 20
    private const val MIN_ASSET_ARM = 5
    private const val WARMUP_DAYS = 7L
    private const val MIN_CANDLES = 600
}
