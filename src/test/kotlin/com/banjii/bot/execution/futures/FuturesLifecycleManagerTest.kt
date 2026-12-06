package com.banjii.bot.execution.futures

import com.banjii.bot.config.AppConfig
import com.banjii.bot.config.FuturesTpSlConfig
import com.banjii.bot.config.FuturesTpSlMode
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.FuturesOverlayExitReason
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.FuturesLifecycleState
import com.banjii.bot.persistence.FuturesLifecycleStateRepository
import com.banjii.bot.research.RangeNeutralContext
import com.banjii.bot.risk.RangeBias
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.jupiter.api.Test
import java.time.Instant

class FuturesLifecycleManagerTest {
    private val repository = InMemoryFuturesLifecycleStateRepository()
    private val manager = FuturesLifecycleManager(repository)
    private val symbol = "BTC-PERP-INTX"
    private val trackId = "BTCEUR#FUTURES_LIVE"

    @Test
    fun `returns no override when lifecycle disabled`() {
        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.TREND_DOWN,
                latestPrice = 90.0,
                config =
                    AppConfig(
                        symbol = "BTCEUR",
                        interval = "15m",
                        candleLimit = 100,
                        volatilityThresholdPercent = 3.0,
                        tradeAllocationPercent = 20.0,
                        initialEurBalance = 1000.0,
                        futuresLifecycleEnabled = false,
                    ),
            )
        assertThat(eval.overrideSignal).isNull()
    }

    @Test
    fun `sync ignores positions from another futures product`() {
        sync(snapshot = longSnapshot(entryPrice = 100.0), latestPrice = 100.0)

        manager.syncFromSnapshot(
            trackId = trackId,
            symbol = "ETHEUR",
            venueProductId = "ETH-PERP-INTX",
            snapshot = longSnapshot(entryPrice = 100.0),
            context = FuturesLifecycleManager.SnapshotSyncContext(latestPrice = 100.0),
            now = Instant.parse("2026-06-05T10:00:00Z"),
        )

        assertThat(repository.load(trackId, "ETHEUR")).isNull()
        assertThat(repository.load(trackId, symbol)).isNotNull
    }

    @Test
    fun `tp sl evaluation ignores positions from another futures product`() {
        repository.save(
            FuturesLifecycleState(
                trackId = trackId,
                symbol = "ETHEUR",
                side = FuturesLifecycleManager.Side.LONG.name,
                entryPrice = 100.0,
                quantity = 1.0,
                openedAt = Instant.parse("2026-06-05T10:00:00Z"),
                updatedAt = Instant.parse("2026-06-05T10:00:00Z"),
            ),
        )

        val directive =
            manager.evaluateTpSl(
                trackId = trackId,
                symbol = "ETHEUR",
                venueProductId = "ETH-PERP-INTX",
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 102.0,
                tpSlConfig = FuturesTpSlConfig(enabled = true),
            )

        assertThat(directive).isNull()
    }

    @Test
    fun `long invalidation on trend down emits sell override`() {
        sync(snapshot = longSnapshot(entryPrice = 100.0), latestPrice = 100.0)
        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.TREND_DOWN,
                latestPrice = 99.0,
                config = enabledConfig(),
            )
        assertThat(eval.overrideSignal).isEqualTo(TradeSignal.WOULD_SELL)
    }

    @Test
    fun `short invalidation on trend up emits buy override`() {
        sync(snapshot = shortSnapshot(entryPrice = 100.0), latestPrice = 100.0)
        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = shortSnapshot(entryPrice = 100.0),
                regime = MarketRegime.TREND_UP,
                latestPrice = 101.0,
                config = enabledConfig(),
            )
        assertThat(eval.overrideSignal).isEqualTo(TradeSignal.WOULD_BUY)
    }

    @Test
    fun `regime invalidation defers until persistence threshold is reached`() {
        val now = Instant.parse("2026-06-05T10:00:00Z")
        sync(snapshot = shortSnapshot(entryPrice = 100.0), latestPrice = 100.0, now = now)

        val firstEval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = shortSnapshot(entryPrice = 100.0),
                regime = MarketRegime.TREND_UP,
                latestPrice = 99.0,
                config = enabledConfig().copy(futuresLifecycleRegimeInvalidationPersistenceCycles = 2),
                now = now.plusSeconds(60),
            )

        assertThat(firstEval.overrideSignal).isNull()
        assertThat(repository.load(trackId, symbol)?.regimeInvalidationPersistenceCount).isEqualTo(1)

        val secondEval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = shortSnapshot(entryPrice = 100.0),
                regime = MarketRegime.TREND_UP,
                latestPrice = 99.0,
                config = enabledConfig().copy(futuresLifecycleRegimeInvalidationPersistenceCycles = 2),
                now = now.plusSeconds(120),
            )

        assertThat(secondEval.overrideSignal).isEqualTo(TradeSignal.WOULD_BUY)
    }

    @Test
    fun `regime invalidation fast closes unprotected losing short despite persistence threshold`() {
        val now = Instant.parse("2026-06-05T10:00:00Z")
        sync(snapshot = shortSnapshot(entryPrice = 100.0), latestPrice = 100.0, now = now)

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = shortSnapshot(entryPrice = 100.0),
                regime = MarketRegime.TREND_UP,
                latestPrice = 101.0,
                config = enabledConfig().copy(futuresLifecycleRegimeInvalidationPersistenceCycles = 2),
                now = now.plusSeconds(60),
            )

        assertThat(eval.overrideSignal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(repository.load(trackId, symbol)?.regimeInvalidationPersistenceCount).isEqualTo(1)
    }

    @Test
    fun `regime invalidation defers protected losing short until persistence threshold`() {
        val now = Instant.parse("2026-06-05T10:00:00Z")
        sync(snapshot = shortSnapshot(entryPrice = 100.0), latestPrice = 100.0, now = now)
        markRunnerProtected(now)

        val firstEval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = shortSnapshot(entryPrice = 100.0),
                regime = MarketRegime.TREND_UP,
                latestPrice = 101.0,
                config = enabledConfig().copy(futuresLifecycleRegimeInvalidationPersistenceCycles = 2),
                now = now.plusSeconds(60),
            )

        assertThat(firstEval.overrideSignal).isNull()
        assertThat(repository.load(trackId, symbol)?.regimeInvalidationPersistenceCount).isEqualTo(1)

        val secondEval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = shortSnapshot(entryPrice = 100.0),
                regime = MarketRegime.TREND_UP,
                latestPrice = 101.0,
                config = enabledConfig().copy(futuresLifecycleRegimeInvalidationPersistenceCycles = 2),
                now = now.plusSeconds(120),
            )

        assertThat(secondEval.overrideSignal).isEqualTo(TradeSignal.WOULD_BUY)
    }

    @Test
    fun `regime invalidation persistence resets when regime recovers`() {
        val now = Instant.parse("2026-06-05T10:00:00Z")
        sync(snapshot = longSnapshot(entryPrice = 100.0), latestPrice = 100.0, now = now)

        manager.evaluate(
            trackId = trackId,
            symbol = symbol,
            snapshot = longSnapshot(entryPrice = 100.0),
            regime = MarketRegime.TREND_DOWN,
            latestPrice = 99.0,
            config = enabledConfig().copy(futuresLifecycleRegimeInvalidationPersistenceCycles = 2),
            now = now.plusSeconds(60),
        )

        val recoveredEval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 100.0,
                config = enabledConfig().copy(futuresLifecycleRegimeInvalidationPersistenceCycles = 2),
                now = now.plusSeconds(120),
            )

        assertThat(recoveredEval.overrideSignal).isNull()
        assertThat(repository.load(trackId, symbol)?.regimeInvalidationPersistenceCount).isZero()
    }

    @Test
    fun `max loss exits long with sell override`() {
        sync(snapshot = longSnapshot(entryPrice = 100.0), latestPrice = 100.0)
        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 94.0,
                config = enabledConfig(maxLoss = 5.0),
            )
        assertThat(eval.overrideSignal).isEqualTo(TradeSignal.WOULD_SELL)
    }

    @Test
    fun `range drift thesis invalidation keeps losing long when signal is hold`() {
        val openedAt = Instant.parse("2026-06-28T10:00:00Z")
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
            now = openedAt,
        )

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 99.6,
                config = enabledConfig(),
                tpSlConfig = rangeDriftThesisInvalidationConfig(),
                currentSignal = TradeSignal.HOLD,
                now = openedAt.plusSeconds(45 * 60),
            )

        assertThat(eval.overrideSignal).isNull()
    }

    @Test
    fun `range drift thesis invalidation closes losing long on opposite signal`() {
        val openedAt = Instant.parse("2026-06-28T10:00:00Z")
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
            now = openedAt,
        )

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 99.6,
                config = enabledConfig(),
                tpSlConfig = rangeDriftThesisInvalidationConfig(),
                currentSignal = TradeSignal.WOULD_SELL,
                now = openedAt.plusSeconds(45 * 60),
            )

        assertThat(eval.overrideSignal).isEqualTo(TradeSignal.WOULD_SELL)
        assertThat(eval.exitReason).isEqualTo(FuturesOverlayExitReason.THESIS_INVALIDATION)
    }

    @Test
    fun `range drift thesis invalidation waits until minimum age`() {
        val openedAt = Instant.parse("2026-06-28T10:00:00Z")
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
            now = openedAt,
        )

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 99.6,
                config = enabledConfig(),
                tpSlConfig = rangeDriftThesisInvalidationConfig(),
                currentSignal = TradeSignal.HOLD,
                now = openedAt.plusSeconds(44 * 60),
            )

        assertThat(eval.overrideSignal).isNull()
    }

    @Test
    fun `range drift thesis invalidation keeps trade when signal still supports long`() {
        val openedAt = Instant.parse("2026-06-28T10:00:00Z")
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
            now = openedAt,
        )

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 99.6,
                config = enabledConfig(),
                tpSlConfig = rangeDriftThesisInvalidationConfig(),
                currentSignal = TradeSignal.WOULD_BUY,
                now = openedAt.plusSeconds(45 * 60),
            )

        assertThat(eval.overrideSignal).isNull()
    }

    @Test
    fun `range drift thesis invalidation ignores protected trade`() {
        val openedAt = Instant.parse("2026-06-28T10:00:00Z")
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
            now = openedAt,
        )
        markRunnerProtected(openedAt.plusSeconds(10))

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 99.6,
                config = enabledConfig(),
                tpSlConfig = rangeDriftThesisInvalidationConfig(),
                currentSignal = TradeSignal.HOLD,
                now = openedAt.plusSeconds(45 * 60),
            )

        assertThat(eval.overrideSignal).isNull()
    }

    @Test
    fun `range drift thesis invalidation keeps losing short when signal is hold`() {
        val openedAt = Instant.parse("2026-06-28T10:00:00Z")
        syncWithRangeBias(
            snapshot = shortSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
            now = openedAt,
        )

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = shortSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 100.4,
                config = enabledConfig(),
                tpSlConfig = rangeDriftThesisInvalidationConfig(),
                currentSignal = TradeSignal.HOLD,
                now = openedAt.plusSeconds(45 * 60),
            )

        assertThat(eval.overrideSignal).isNull()
    }

    @Test
    fun `range drift thesis invalidation closes losing short on opposite signal`() {
        val openedAt = Instant.parse("2026-06-28T10:00:00Z")
        syncWithRangeBias(
            snapshot = shortSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
            now = openedAt,
        )

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = shortSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 100.4,
                config = enabledConfig(),
                tpSlConfig = rangeDriftThesisInvalidationConfig(),
                currentSignal = TradeSignal.WOULD_BUY,
                now = openedAt.plusSeconds(45 * 60),
            )

        assertThat(eval.overrideSignal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(eval.exitReason).isEqualTo(FuturesOverlayExitReason.THESIS_INVALIDATION)
    }

    @Test
    fun `quality invalidation closes adverse unprotected range long after persistence threshold`() {
        val openedAt = Instant.parse("2026-06-28T10:00:00Z")
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
            now = openedAt,
        )
        val config = qualityInvalidationConfig(persistenceCycles = 2)
        val quality =
            FuturesLifecycleManager.QualityContext(
                riskApproved = false,
                riskReason = "entry quality deteriorated",
                v3Verdict = "NO_TRADE_CHOP",
                v3Band = "WEAK",
            )

        val firstEval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 99.5,
                config = config,
                currentSignal = TradeSignal.WOULD_BUY,
                qualityContext = quality,
                now = openedAt.plusSeconds(45 * 60),
            )

        assertThat(firstEval.overrideSignal).isNull()
        assertThat(repository.load(trackId, symbol)?.qualityInvalidationPersistenceCount).isEqualTo(1)

        val secondEval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 99.5,
                config = config,
                currentSignal = TradeSignal.WOULD_BUY,
                qualityContext = quality,
                now = openedAt.plusSeconds(60 * 60),
            )

        assertThat(secondEval.overrideSignal).isEqualTo(TradeSignal.WOULD_SELL)
        assertThat(secondEval.exitReason).isEqualTo(FuturesOverlayExitReason.QUALITY_INVALIDATION)
    }

    @Test
    fun `quality invalidation resets when quality recovers`() {
        val openedAt = Instant.parse("2026-06-28T10:00:00Z")
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
            now = openedAt,
        )
        val config = qualityInvalidationConfig(persistenceCycles = 2)

        manager.evaluate(
            trackId = trackId,
            symbol = symbol,
            snapshot = longSnapshot(entryPrice = 100.0),
            regime = MarketRegime.RANGE,
            latestPrice = 99.5,
            config = config,
            qualityContext =
                FuturesLifecycleManager.QualityContext(
                    riskApproved = false,
                    v3Verdict = "NO_TRADE_CHOP",
                    v3Band = "WEAK",
                ),
            now = openedAt.plusSeconds(45 * 60),
        )

        val recoveredEval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 99.5,
                config = config,
                qualityContext =
                    FuturesLifecycleManager.QualityContext(
                        riskApproved = true,
                        v3Verdict = "TRADE_CLEAN",
                        v3Band = "STRONG",
                    ),
                now = openedAt.plusSeconds(60 * 60),
            )

        assertThat(recoveredEval.overrideSignal).isNull()
        assertThat(repository.load(trackId, symbol)?.qualityInvalidationPersistenceCount).isZero()
    }

    @Test
    fun `quality invalidation lets clean v3 override generic risk rejection`() {
        val openedAt = Instant.parse("2026-06-28T10:00:00Z")
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
            now = openedAt,
        )

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 99.5,
                config = qualityInvalidationConfig(persistenceCycles = 1),
                qualityContext =
                    FuturesLifecycleManager.QualityContext(
                        riskApproved = false,
                        riskReason = "max open positions reached",
                        v3Verdict = "TRADE_CLEAN",
                        v3Band = "STRONG",
                    ),
                now = openedAt.plusSeconds(45 * 60),
            )

        assertThat(eval.overrideSignal).isNull()
        assertThat(repository.load(trackId, symbol)?.qualityInvalidationPersistenceCount).isZero()
    }

    @Test
    fun `quality invalidation ignores protected range trade`() {
        val openedAt = Instant.parse("2026-06-28T10:00:00Z")
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
            now = openedAt,
        )
        markRunnerProtected(openedAt.plusSeconds(10))

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 99.5,
                config =
                    qualityInvalidationConfig(persistenceCycles = 1),
                qualityContext =
                    FuturesLifecycleManager.QualityContext(
                        riskApproved = false,
                        v3Verdict = "NO_TRADE_CHOP",
                        v3Band = "WEAK",
                    ),
                now = openedAt.plusSeconds(45 * 60),
            )

        assertThat(eval.overrideSignal).isNull()
        assertThat(repository.load(trackId, symbol)?.qualityInvalidationPersistenceCount).isZero()
    }

    private fun enabledConfig(maxLoss: Double = 0.0): AppConfig =
        AppConfig(
            symbol = "BTCEUR",
            interval = "15m",
            candleLimit = 100,
            volatilityThresholdPercent = 3.0,
            tradeAllocationPercent = 20.0,
            initialEurBalance = 1000.0,
            futuresLifecycleEnabled = true,
            futuresLifecycleMaxLossPercent = maxLoss,
        )

    private fun qualityInvalidationConfig(persistenceCycles: Int): AppConfig =
        enabledConfig().also {
            it.futuresLifecycleQualityInvalidationEnabled = true
            it.futuresLifecycleQualityInvalidationMinHoldMinutes = 45
            it.futuresLifecycleQualityInvalidationMinAdversePnlPercent = 0.35
            it.futuresLifecycleQualityInvalidationPersistenceCycles = persistenceCycles
        }

    private fun rangeDriftThesisInvalidationConfig(): FuturesTpSlConfig =
        FuturesTpSlConfig(
            rangeDriftThesisInvalidationEnabled = true,
            rangeDriftThesisInvalidationMinHoldMinutes = 45,
            rangeDriftThesisInvalidationMinAdversePnlPercent = 0.35,
        )

    private fun longSnapshot(
        entryPrice: Double,
        markPrice: Double? = null,
    ): FuturesLiveExecutionService.AccountSnapshot =
        FuturesLiveExecutionService.AccountSnapshot(
            totalWalletBalance = 20.0,
            availableBalance = 20.0,
            positions =
                listOf(
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = symbol,
                        positionAmt = 0.5,
                        entryPrice = entryPrice,
                        unrealizedPnl = 0.0,
                        leverage = 5,
                        markPrice = markPrice,
                    ),
                ),
        )

    private fun shortSnapshot(
        entryPrice: Double,
        markPrice: Double? = null,
    ): FuturesLiveExecutionService.AccountSnapshot =
        FuturesLiveExecutionService.AccountSnapshot(
            totalWalletBalance = 20.0,
            availableBalance = 20.0,
            positions =
                listOf(
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = symbol,
                        positionAmt = -0.5,
                        entryPrice = entryPrice,
                        unrealizedPnl = 0.0,
                        leverage = 5,
                        markPrice = markPrice,
                    ),
                ),
        )

    @Test
    fun `stale position exits long with sell override`() {
        sync(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            now = Instant.parse("2026-05-24T10:00:00Z"),
        )
        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 100.0,
                config = enabledConfig(maxLoss = 0.0).copy(futuresLifecycleMaxHoldMinutes = 1),
                now = Instant.parse("2026-05-24T12:00:00Z"),
            )
        assertThat(eval.overrideSignal).isEqualTo(TradeSignal.WOULD_SELL)
    }

    @Test
    fun `stale unprotected losing long exits after threshold`() {
        val openedAt = Instant.parse("2026-06-20T00:00:00Z")
        sync(snapshot = longSnapshot(entryPrice = 100.0), latestPrice = 100.0, now = openedAt)

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 99.0,
                config =
                    enabledConfig()
                        .copy(
                            futuresLifecycleStaleUnprotectedExitEnabled = true,
                            futuresLifecycleStaleUnprotectedMaxHoldMinutes = 480,
                        ),
                now = openedAt.plusSeconds(480 * 60),
            )

        assertThat(eval.overrideSignal).isEqualTo(TradeSignal.WOULD_SELL)
        assertThat(eval.exitReason).isEqualTo(FuturesOverlayExitReason.STALE_POSITION)
    }

    @Test
    fun `stale unprotected flat short exits after threshold`() {
        val openedAt = Instant.parse("2026-06-20T00:00:00Z")
        sync(snapshot = shortSnapshot(entryPrice = 100.0), latestPrice = 100.0, now = openedAt)

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = shortSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 100.0,
                config =
                    enabledConfig()
                        .copy(
                            futuresLifecycleStaleUnprotectedExitEnabled = true,
                            futuresLifecycleStaleUnprotectedMaxHoldMinutes = 480,
                        ),
                now = openedAt.plusSeconds(480 * 60),
            )

        assertThat(eval.overrideSignal).isEqualTo(TradeSignal.WOULD_BUY)
        assertThat(eval.exitReason).isEqualTo(FuturesOverlayExitReason.STALE_POSITION)
    }

    @Test
    fun `stale protected losing short does not exit from stale unprotected rule`() {
        val openedAt = Instant.parse("2026-06-20T00:00:00Z")
        sync(snapshot = shortSnapshot(entryPrice = 100.0), latestPrice = 100.0, now = openedAt)
        markRunnerProtected(openedAt)

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = shortSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 101.0,
                config =
                    enabledConfig()
                        .copy(
                            futuresLifecycleStaleUnprotectedExitEnabled = true,
                            futuresLifecycleStaleUnprotectedMaxHoldMinutes = 480,
                        ),
                now = openedAt.plusSeconds(480 * 60),
            )

        assertThat(eval.overrideSignal).isNull()
    }

    @Test
    fun `stale unprotected profitable short does not exit from stale unprotected rule`() {
        val openedAt = Instant.parse("2026-06-20T00:00:00Z")
        sync(snapshot = shortSnapshot(entryPrice = 100.0), latestPrice = 100.0, now = openedAt)

        val eval =
            manager.evaluate(
                trackId = trackId,
                symbol = symbol,
                snapshot = shortSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 99.0,
                config =
                    enabledConfig()
                        .copy(
                            futuresLifecycleStaleUnprotectedExitEnabled = true,
                            futuresLifecycleStaleUnprotectedMaxHoldMinutes = 480,
                        ),
                now = openedAt.plusSeconds(480 * 60),
            )

        assertThat(eval.overrideSignal).isNull()
    }

    @Test
    fun `tp-sl engine emits partial tp directive when enabled and tp1 reached`() {
        val now = Instant.parse("2026-05-26T12:00:00Z")
        sync(snapshot = longSnapshot(entryPrice = 100.0), latestPrice = 100.0, now = now)

        val directive =
            manager.evaluateTpSl(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.TREND_UP,
                latestPrice = 101.0,
                tpSlConfig = FuturesTpSlConfig(enabled = true),
                now = now.plusSeconds(60),
            )

        assertThat(directive).isNotNull
        assertThat(directive?.overrideSignal).isEqualTo(TradeSignal.WOULD_SELL)
        assertThat(directive?.executionIntent).isEqualTo(FuturesExecutionIntent.PARTIAL_TP)
        assertThat(directive?.tradeAllocationPercentOverride).isEqualTo(40.0)
        assertThat(repository.load(trackId, symbol)?.tp1Reached).isTrue()
        assertThat(repository.load(trackId, symbol)?.partialTpTaken).isTrue()
    }

    @Test
    fun `pre tp1 profit lock directive does not mark lifecycle until confirmed`() {
        val now = Instant.parse("2026-06-13T12:00:00Z")
        repository.delete(trackId, symbol)
        sync(snapshot = longSnapshot(entryPrice = 100.0), latestPrice = 100.65, now = now)

        val directive =
            manager.evaluateTpSl(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 100.65,
                tpSlConfig =
                    FuturesTpSlConfig(
                        enabled = true,
                        tp1TriggerPercent = 1.2,
                        preTp1ProfitLockEnabled = true,
                        preTp1ProfitLockTriggerPercent = 0.6,
                    ),
                now = now.plusSeconds(60),
            )

        val state = repository.load(trackId, symbol)
        assertThat(directive).isNotNull
        assertThat(directive?.executionIntent).isEqualTo(FuturesExecutionIntent.STOP_UPDATE)
        assertThat(directive?.note).isEqualTo("pre-tp1-profit-lock")
        assertThat(directive?.stopPrice).isEqualTo(100.0)
        assertThat(directive?.confirmPreTp1ProfitLockOnSuccess).isTrue()
        assertThat(state?.preTp1ProfitLockActivated).isFalse()
        assertThat(state?.partialTpTaken).isFalse()
        assertThat(state?.tp1Reached).isFalse()
    }

    @Test
    fun `confirmed pre tp1 profit lock persists milestone without marking partial tp`() {
        val now = Instant.parse("2026-06-13T12:00:00Z")
        sync(snapshot = shortSnapshot(entryPrice = 100.0), latestPrice = 100.0, now = now)

        manager.markPreTp1ProfitLockActivated(
            FuturesLifecycleManager.PreTp1ProfitLockActivationRequest(
                trackId = trackId,
                symbol = symbol,
                stopPrice = 100.0,
                tpSlConfig =
                    FuturesTpSlConfig(
                        enabled = true,
                        preTp1ProfitLockTriggerPercent = 0.6,
                        preTp1ProfitLockStopOffsetPercent = 0.0,
                    ),
                now = now.plusSeconds(60),
            ),
        )

        val state = repository.load(trackId, symbol)
        assertThat(state?.preTp1ProfitLockActivated).isTrue()
        assertThat(state?.preTp1ProfitLockActivatedAt).isEqualTo(now.plusSeconds(60))
        assertThat(state?.preTp1ProfitLockStopPrice).isEqualTo(100.0)
        assertThat(state?.preTp1ProfitLockTriggerPercent).isEqualTo(0.6)
        assertThat(state?.preTp1ProfitLockStopOffsetPercent).isEqualTo(0.0)
        assertThat(state?.partialTpTaken).isFalse()
        assertThat(state?.tp1Reached).isFalse()
    }

    @Test
    fun `runner only protection directive does not mark lifecycle until confirmed`() {
        val now = Instant.parse("2026-06-14T12:00:00Z")
        repository.delete(trackId, symbol)
        sync(snapshot = longSnapshot(entryPrice = 100.0), latestPrice = 100.65, now = now)

        val directive =
            manager.evaluateTpSl(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.TREND_UP,
                latestPrice = 100.65,
                tpSlConfig =
                    FuturesTpSlConfig(
                        enabled = true,
                        mode = FuturesTpSlMode.RUNNER_ONLY,
                        tp1TriggerPercent = 1.2,
                        preTp1ProfitLockTriggerPercent = 0.6,
                        preTp1ProfitLockStopOffsetPercent = 0.0,
                    ),
                now = now.plusSeconds(60),
            )

        val state = repository.load(trackId, symbol)
        assertThat(directive).isNotNull
        assertThat(directive?.executionIntent).isEqualTo(FuturesExecutionIntent.STOP_UPDATE)
        assertThat(directive?.note).isEqualTo("runner-only-protection")
        assertThat(directive?.stopPrice).isEqualTo(100.0)
        assertThat(directive?.confirmRunnerProtectionOnSuccess).isTrue()
        assertThat(state?.runnerProtectionActivated).isFalse()
        assertThat(state?.preTp1ProfitLockActivated).isFalse()
        assertThat(state?.partialTpTaken).isFalse()
        assertThat(state?.tp1Reached).isFalse()
    }

    @Test
    fun `tp sl evaluation prefers position mark price over stale market latest price`() {
        val now = Instant.parse("2026-06-14T12:00:00Z")
        repository.delete(trackId, symbol)
        sync(snapshot = longSnapshot(entryPrice = 100.0, markPrice = 100.65), latestPrice = 100.0, now = now)

        val directive =
            manager.evaluateTpSl(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0, markPrice = 100.65),
                regime = MarketRegime.TREND_UP,
                latestPrice = 100.0,
                tpSlConfig =
                    FuturesTpSlConfig(
                        enabled = true,
                        mode = FuturesTpSlMode.RUNNER_ONLY,
                        tp1TriggerPercent = 1.2,
                        preTp1ProfitLockTriggerPercent = 0.6,
                        preTp1ProfitLockStopOffsetPercent = 0.0,
                    ),
                now = now.plusSeconds(60),
            )

        assertThat(directive).isNotNull
        assertThat(directive?.executionIntent).isEqualTo(FuturesExecutionIntent.STOP_UPDATE)
        assertThat(directive?.note).isEqualTo("runner-only-protection")
    }

    @Test
    fun `runner only range bearish drift short directive carries setup trigger into activation`() {
        val now = Instant.parse("2026-06-24T12:00:00Z")
        repository.delete(trackId, symbol)
        syncWithRangeBias(
            snapshot = shortSnapshot(entryPrice = 100.0),
            latestPrice = 99.59,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BEARISH_DRIFT,
            now = now,
        )

        val directive =
            manager.evaluateTpSl(
                trackId = trackId,
                symbol = symbol,
                snapshot = shortSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 99.59,
                tpSlConfig =
                    FuturesTpSlConfig(
                        enabled = true,
                        mode = FuturesTpSlMode.RUNNER_ONLY,
                        preTp1ProfitLockTriggerPercent = 0.6,
                        preTp1ProfitLockStopOffsetPercent = 0.08,
                        rangeDriftContinuationPreTp1ProfitLockEnabled = true,
                        rangeDriftContinuationPreTp1ProfitLockTriggerPercent = 0.40,
                    ),
                now = now.plusSeconds(60),
            )

        assertThat(directive).isNotNull
        assertThat(directive?.note).isEqualTo("runner-only-protection")
        assertThat(directive?.protectionTriggerPercent).isEqualTo(0.40)
        assertThat(directive?.protectionStopOffsetPercent).isEqualTo(0.08)

        val confirmedDirective = directive ?: error("Missing directive")
        manager.markRunnerProtectionActivated(
            FuturesLifecycleManager.PreTp1ProfitLockActivationRequest(
                trackId = trackId,
                symbol = symbol,
                stopPrice = confirmedDirective.stopPrice ?: error("Missing stop price"),
                tpSlConfig =
                    FuturesTpSlConfig(
                        enabled = true,
                        mode = FuturesTpSlMode.RUNNER_ONLY,
                        preTp1ProfitLockTriggerPercent = 0.6,
                        preTp1ProfitLockStopOffsetPercent = 0.08,
                    ),
                triggerPercent = confirmedDirective.protectionTriggerPercent,
                stopOffsetPercent = confirmedDirective.protectionStopOffsetPercent,
                now = now.plusSeconds(120),
            ),
        )

        val state = repository.load(trackId, symbol)
        assertThat(state?.runnerProtectionActivated).isTrue()
        assertThat(state?.preTp1ProfitLockTriggerPercent).isEqualTo(0.40)
        assertThat(state?.preTp1ProfitLockStopOffsetPercent).isEqualTo(0.08)
    }

    @Test
    fun `confirmed runner only protection persists milestone without marking partial tp`() {
        val now = Instant.parse("2026-06-14T12:00:00Z")
        sync(snapshot = longSnapshot(entryPrice = 100.0), latestPrice = 100.0, now = now)

        manager.markRunnerProtectionActivated(
            FuturesLifecycleManager.PreTp1ProfitLockActivationRequest(
                trackId = trackId,
                symbol = symbol,
                stopPrice = 100.0,
                tpSlConfig =
                    FuturesTpSlConfig(
                        enabled = true,
                        mode = FuturesTpSlMode.RUNNER_ONLY,
                        preTp1ProfitLockTriggerPercent = 0.6,
                        preTp1ProfitLockStopOffsetPercent = 0.0,
                    ),
                now = now.plusSeconds(60),
            ),
        )

        val state = repository.load(trackId, symbol)
        assertThat(state?.runnerProtectionActivated).isTrue()
        assertThat(state?.preTp1ProfitLockActivated).isTrue()
        assertThat(state?.preTp1ProfitLockActivatedAt).isEqualTo(now.plusSeconds(60))
        assertThat(state?.preTp1ProfitLockStopPrice).isEqualTo(100.0)
        assertThat(state?.suggestedStopPrice).isEqualTo(100.0)
        assertThat(state?.partialTpTaken).isFalse()
        assertThat(state?.tp1Reached).isFalse()
    }

    @Test
    fun `range bullish drift runner trails when pre runner lock threshold is crossed`() {
        val now = Instant.parse("2026-06-14T12:00:00Z")
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
            now = now,
        )
        manager.markRunnerProtectionActivated(
            FuturesLifecycleManager.PreTp1ProfitLockActivationRequest(
                trackId = trackId,
                symbol = symbol,
                stopPrice = 100.0,
                tpSlConfig =
                    FuturesTpSlConfig(
                        enabled = true,
                        mode = FuturesTpSlMode.RUNNER_ONLY,
                        preTp1ProfitLockTriggerPercent = 0.6,
                    ),
                now = now.plusSeconds(60),
            ),
        )

        val directive =
            manager.evaluateTpSl(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 100.85,
                tpSlConfig =
                    FuturesTpSlConfig(
                        enabled = true,
                        mode = FuturesTpSlMode.RUNNER_ONLY,
                        tp1TriggerPercent = 1.2,
                        rangeDriftPreRunnerProfitLockEnabled = true,
                    ),
                now = now.plusSeconds(120),
            )

        val state = repository.load(trackId, symbol)
        assertThat(directive).isNotNull
        assertThat(directive?.executionIntent).isEqualTo(FuturesExecutionIntent.TRAIL_UPDATE)
        assertThat(directive?.note).isEqualTo("trail-update")
        assertThat(directive?.stopPrice).isCloseTo(100.54745, offset(0.000001))
        assertThat(state?.suggestedStopPrice).isCloseTo(100.54745, offset(0.000001))
        assertThat(state?.tp1Reached).isFalse()
        assertThat(state?.partialTpTaken).isFalse()
    }

    @Test
    fun `range bullish drift runner can trail after protection`() {
        val now = Instant.parse("2026-06-14T12:00:00Z")
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
            now = now,
        )
        manager.markRunnerProtectionActivated(
            FuturesLifecycleManager.PreTp1ProfitLockActivationRequest(
                trackId = trackId,
                symbol = symbol,
                stopPrice = 100.0,
                tpSlConfig =
                    FuturesTpSlConfig(
                        enabled = true,
                        mode = FuturesTpSlMode.RUNNER_ONLY,
                        preTp1ProfitLockTriggerPercent = 0.6,
                    ),
                now = now.plusSeconds(60),
            ),
        )
        repository.load(trackId, symbol)?.let { state ->
            repository.save(state.copy(suggestedStopPrice = 100.25))
        }

        val directive =
            manager.evaluateTpSl(
                trackId = trackId,
                symbol = symbol,
                snapshot = longSnapshot(entryPrice = 100.0),
                regime = MarketRegime.RANGE,
                latestPrice = 101.6,
                tpSlConfig =
                    FuturesTpSlConfig(
                        enabled = true,
                        mode = FuturesTpSlMode.RUNNER_ONLY,
                        tp1TriggerPercent = 1.2,
                    ),
                now = now.plusSeconds(120),
            )

        val state = repository.load(trackId, symbol)
        assertThat(directive).isNotNull
        assertThat(directive?.executionIntent).isEqualTo(FuturesExecutionIntent.TRAIL_UPDATE)
        assertThat(directive?.note).isEqualTo("trail-update")
        assertThat(directive?.stopPrice).isCloseTo(101.2952, offset(0.000001))
        assertThat(state?.suggestedStopPrice).isCloseTo(101.2952, offset(0.000001))
    }

    @Test
    fun `small-position partial tp skip records tp1 reached and recommends profit lock`() {
        val now = Instant.parse("2026-06-01T06:00:00Z")
        sync(snapshot = longSnapshot(entryPrice = 100.0), latestPrice = 100.0, now = now)

        val directive =
            manager.markSmallPositionPartialTpSkipped(
                FuturesLifecycleManager.SmallPositionProfitLockRequest(
                    trackId = trackId,
                    symbol = symbol,
                    latestPrice = 100.7,
                    regime = MarketRegime.TREND_UP,
                    tpSlConfig = FuturesTpSlConfig(enabled = true),
                    now = now.plusSeconds(60),
                ),
            )

        val state = repository.load(trackId, symbol)
        assertThat(directive).isNotNull
        assertThat(directive?.overrideSignal).isEqualTo(TradeSignal.WOULD_SELL)
        assertThat(directive?.executionIntent).isEqualTo(FuturesExecutionIntent.STOP_UPDATE)
        assertThat(directive?.stopPrice).isEqualTo(100.05)
        assertThat(state?.tp1Reached).isTrue()
        assertThat(state?.partialTpTaken).isFalse()
        assertThat(state?.partialTpSkippedSmallPosition).isTrue()
        assertThat(state?.stopMovedToProfitLock).isTrue()
    }

    @Test
    fun `successful partial tp recommends immediate profit lock`() {
        val now = Instant.parse("2026-06-01T06:00:00Z")
        sync(snapshot = longSnapshot(entryPrice = 100.0), latestPrice = 100.0, now = now)
        manager.evaluateTpSl(
            trackId = trackId,
            symbol = symbol,
            snapshot = longSnapshot(entryPrice = 100.0),
            regime = MarketRegime.TREND_UP,
            latestPrice = 100.7,
            tpSlConfig = FuturesTpSlConfig(enabled = true),
            now = now.plusSeconds(60),
        )

        val directive =
            manager.recommendProfitLockAfterPartialTp(
                FuturesLifecycleManager.PostPartialTpProfitLockRequest(
                    trackId = trackId,
                    symbol = symbol,
                    latestPrice = 100.7,
                    regime = MarketRegime.TREND_UP,
                    tpSlConfig = FuturesTpSlConfig(enabled = true),
                    now = now.plusSeconds(61),
                ),
            )

        val state = repository.load(trackId, symbol)
        assertThat(directive).isNotNull
        assertThat(directive?.overrideSignal).isEqualTo(TradeSignal.WOULD_SELL)
        assertThat(directive?.executionIntent).isEqualTo(FuturesExecutionIntent.STOP_UPDATE)
        assertThat(directive?.stopPrice).isEqualTo(100.05)
        assertThat(directive?.note).isEqualTo("post-partial-tp-profit-lock")
        assertThat(state?.partialTpTaken).isTrue()
        assertThat(state?.stopMovedToProfitLock).isTrue()
    }

    @Test
    fun `sync persists state when config symbol differs from venue symbol format`() {
        val now = Instant.parse("2026-06-01T06:00:00Z")
        sync(
            symbolOverride = "BTCEUR",
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 102.0,
            now = now,
        )

        val state = repository.load(trackId, "BTCEUR")
        assertThat(state).isNotNull
        assertThat(state?.bestFavorablePrice).isEqualTo(102.0)
        assertThat(state?.quantity).isEqualTo(0.5)
    }

    @Test
    fun `sync persists entry regime when position is first observed`() {
        val now = Instant.parse("2026-06-01T06:00:00Z")
        sync(
            snapshot = shortSnapshot(entryPrice = 100.0),
            latestPrice = 99.0,
            regime = MarketRegime.RANGE,
            now = now,
        )

        val state = repository.load(trackId, symbol)
        assertThat(state?.entryRegime).isEqualTo(MarketRegime.RANGE.name)
    }

    @Test
    fun `sync persists entry range bias when position is first observed`() {
        val now = Instant.parse("2026-06-01T06:00:00Z")
        syncWithRangeBias(
            snapshot = shortSnapshot(entryPrice = 100.0),
            latestPrice = 99.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
            now = now,
        )

        val state = repository.load(trackId, symbol)
        assertThat(state?.entryRangeBias).isEqualTo(RangeBias.RANGE_BULLISH_DRIFT.name)
    }

    @Test
    fun `sync persists entry range neutral context when position is first observed`() {
        val now = Instant.parse("2026-06-01T06:00:00Z")
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_NEUTRAL,
            rangeNeutralContext = RangeNeutralContext.LOWER_EDGE_STABILIZING.name,
            now = now,
        )

        val state = repository.load(trackId, symbol)
        assertThat(state?.entryRangeBias).isEqualTo(RangeBias.RANGE_NEUTRAL.name)
        assertThat(state?.entryRangeNeutralContext).isEqualTo(RangeNeutralContext.LOWER_EDGE_STABILIZING.name)
    }

    @Test
    fun `sync preserves original entry regime on later cycles`() {
        val now = Instant.parse("2026-06-01T06:00:00Z")
        sync(
            snapshot = shortSnapshot(entryPrice = 100.0),
            latestPrice = 99.0,
            regime = MarketRegime.RANGE,
            now = now,
        )
        sync(
            snapshot = shortSnapshot(entryPrice = 100.0),
            latestPrice = 98.0,
            regime = MarketRegime.TREND_DOWN,
            now = now.plusSeconds(60),
        )

        val state = repository.load(trackId, symbol)
        assertThat(state?.entryRegime).isEqualTo(MarketRegime.RANGE.name)
    }

    @Test
    fun `sync preserves original entry range bias on later same-side cycles`() {
        val now = Instant.parse("2026-06-01T06:00:00Z")
        syncWithRangeBias(
            snapshot = shortSnapshot(entryPrice = 100.0),
            latestPrice = 99.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_BULLISH_DRIFT,
            now = now,
        )
        syncWithRangeBias(
            snapshot = shortSnapshot(entryPrice = 100.0),
            latestPrice = 98.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_NEUTRAL,
            now = now.plusSeconds(60),
        )

        val state = repository.load(trackId, symbol)
        assertThat(state?.entryRangeBias).isEqualTo(RangeBias.RANGE_BULLISH_DRIFT.name)
    }

    @Test
    fun `sync preserves original entry range neutral context on later same-side cycles`() {
        val now = Instant.parse("2026-06-01T06:00:00Z")
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.0,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_NEUTRAL,
            rangeNeutralContext = RangeNeutralContext.LOWER_EDGE_STABILIZING.name,
            now = now,
        )
        syncWithRangeBias(
            snapshot = longSnapshot(entryPrice = 100.0),
            latestPrice = 100.5,
            regime = MarketRegime.RANGE,
            rangeBias = RangeBias.RANGE_NEUTRAL,
            rangeNeutralContext = RangeNeutralContext.MID_RANGE_CHOP.name,
            now = now.plusSeconds(60),
        )

        val state = repository.load(trackId, symbol)
        assertThat(state?.entryRangeNeutralContext).isEqualTo(RangeNeutralContext.LOWER_EDGE_STABILIZING.name)
    }

    @Test
    fun `sync best favorable price prefers position mark price over stale market latest price`() {
        val now = Instant.parse("2026-06-01T06:00:00Z")
        sync(
            snapshot = shortSnapshot(entryPrice = 100.0, markPrice = 99.4),
            latestPrice = 100.0,
            now = now,
        )

        val state = repository.load(trackId, symbol)
        assertThat(state?.bestFavorablePrice).isEqualTo(99.4)
    }

    private fun sync(
        snapshot: FuturesLiveExecutionService.AccountSnapshot,
        latestPrice: Double,
        symbolOverride: String = symbol,
        regime: MarketRegime? = null,
        now: Instant = Instant.now(),
    ) {
        manager.syncFromSnapshot(
            trackId = trackId,
            symbol = symbolOverride,
            snapshot = snapshot,
            context =
                FuturesLifecycleManager.SnapshotSyncContext(
                    latestPrice = latestPrice,
                    regime = regime,
                ),
            now = now,
        )
    }

    private fun syncWithRangeBias(
        snapshot: FuturesLiveExecutionService.AccountSnapshot,
        latestPrice: Double,
        regime: MarketRegime?,
        rangeBias: RangeBias?,
        rangeNeutralContext: String? = null,
        now: Instant,
    ) {
        manager.syncFromSnapshot(
            trackId = trackId,
            symbol = symbol,
            snapshot = snapshot,
            context =
                FuturesLifecycleManager.SnapshotSyncContext(
                    latestPrice = latestPrice,
                    regime = regime,
                    rangeBias = rangeBias,
                    rangeNeutralContext = rangeNeutralContext,
                ),
            now = now,
        )
    }

    private fun markRunnerProtected(now: Instant) {
        val state = repository.load(trackId, symbol) ?: error("Missing lifecycle state")
        repository.save(
            state.copy(
                runnerProtectionActivated = true,
                preTp1ProfitLockActivated = true,
                suggestedStopPrice = 100.0,
                lastTpSlActionAt = now,
                updatedAt = now,
            ),
        )
    }

    private class InMemoryFuturesLifecycleStateRepository : FuturesLifecycleStateRepository {
        private val store = mutableMapOf<String, FuturesLifecycleState>()

        override fun load(
            trackId: String,
            symbol: String,
        ): FuturesLifecycleState? = store["$trackId:$symbol"]

        override fun save(state: FuturesLifecycleState) {
            store["${state.trackId}:${state.symbol}"] = state
        }

        override fun delete(
            trackId: String,
            symbol: String,
        ) {
            store.remove("$trackId:$symbol")
        }
    }
}
