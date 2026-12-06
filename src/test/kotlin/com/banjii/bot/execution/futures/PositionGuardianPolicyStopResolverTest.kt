package com.banjii.bot.execution.futures

import com.banjii.bot.config.FuturesTpSlConfig
import com.banjii.bot.config.FuturesTpSlMode
import com.banjii.bot.config.PositionGuardianConfig
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.persistence.FuturesLifecycleState
import com.banjii.bot.persistence.FuturesLifecycleStateRepository
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.risk.RangeBias
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.offset
import org.junit.jupiter.api.Test
import java.time.Instant

class PositionGuardianPolicyStopResolverTest {
    private val now = Instant.parse("2026-07-16T14:30:00Z")

    @Test
    fun `resolves range drift long trailing stop from lifecycle state`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState = guardianState(side = "LONG", currentStopPrice = 100.25)
        repository.save(
            lifecycleState(
                side = "LONG",
                runnerProtectionActivated = true,
                suggestedStopPrice = 100.25,
                bestFavorablePrice = 101.6,
                entryRangeBias = RangeBias.RANGE_BULLISH_DRIFT.name,
            ),
        )
        val resolver = PositionGuardianPolicyStopResolver(repository, tpSlConfig())

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETHEUR",
                        positionAmt = 1.0,
                        entryPrice = 100.0,
                        unrealizedPnl = 1.6,
                        leverage = 3,
                    ),
                marketLatestPrice = 101.6,
            )

        assertThat(stop).isCloseTo(101.2952, offset(0.000001))
    }

    @Test
    fun `resolves range drift short trailing stop from lifecycle state`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState = guardianState(side = "SHORT", currentStopPrice = 99.50)
        repository.save(
            lifecycleState(
                side = "SHORT",
                runnerProtectionActivated = true,
                suggestedStopPrice = 99.50,
                bestFavorablePrice = 98.4,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
            ),
        )
        val resolver = PositionGuardianPolicyStopResolver(repository, tpSlConfig())

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETHEUR",
                        positionAmt = -1.0,
                        entryPrice = 100.0,
                        unrealizedPnl = 1.6,
                        leverage = 3,
                    ),
                marketLatestPrice = 98.4,
            )

        assertThat(stop).isCloseTo(98.6952, offset(0.000001))
    }

    @Test
    fun `uses persisted short side when exchange snapshot amount sign disagrees`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState = guardianState(side = "SHORT", currentStopPrice = 99.50)
        repository.save(
            lifecycleState(
                side = "SHORT",
                runnerProtectionActivated = true,
                suggestedStopPrice = 99.50,
                bestFavorablePrice = 98.4,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
            ),
        )
        val resolver = PositionGuardianPolicyStopResolver(repository, tpSlConfig())

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETHEUR",
                        positionAmt = 1.0,
                        entryPrice = 100.0,
                        unrealizedPnl = 1.6,
                        leverage = 3,
                    ),
                marketLatestPrice = 98.4,
            )

        assertThat(stop).isCloseTo(98.6952, offset(0.000001))
    }

    @Test
    fun `surfaces lifecycle suggested stop when guardian handoff stop is stale`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState = guardianState(side = "LONG", currentStopPrice = 99.25)
        repository.save(
            lifecycleState(
                side = "LONG",
                runnerProtectionActivated = true,
                suggestedStopPrice = 100.25,
                bestFavorablePrice = 100.55,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
            ),
        )
        val resolver = PositionGuardianPolicyStopResolver(repository, tpSlConfig())

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETHEUR",
                        positionAmt = 1.0,
                        entryPrice = 100.0,
                        unrealizedPnl = 0.35,
                        leverage = 3,
                    ),
                marketLatestPrice = 100.35,
            )

        assertThat(stop).isEqualTo(100.25)
    }

    @Test
    fun `uses guardian fresh best price for pre tp1 profit lock when snapshot price is stale`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState =
            guardianState(side = "LONG", currentStopPrice = 99.25)
                .copy(bestFavorablePrice = 100.35)
        repository.save(
            lifecycleState(
                side = "LONG",
                runnerProtectionActivated = false,
                suggestedStopPrice = 99.25,
                bestFavorablePrice = 100.10,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
            ),
        )
        val resolver = PositionGuardianPolicyStopResolver(repository, tpSlConfig())

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETHEUR",
                        positionAmt = 1.0,
                        entryPrice = 100.0,
                        unrealizedPnl = 0.10,
                        leverage = 3,
                    ),
                marketLatestPrice = 100.10,
            )

        assertThat(stop).isCloseTo(100.08, offset(0.000001))
    }

    @Test
    fun `uses fresh market latest price for runner trailing when snapshot price is stale`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState = guardianState(side = "LONG", currentStopPrice = 100.08)
        repository.save(
            lifecycleState(
                side = "LONG",
                runnerProtectionActivated = true,
                suggestedStopPrice = 100.08,
                bestFavorablePrice = 100.20,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
            ),
        )
        val resolver = PositionGuardianPolicyStopResolver(repository, tpSlConfig())

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETHEUR",
                        positionAmt = 1.0,
                        entryPrice = 100.0,
                        unrealizedPnl = 0.10,
                        leverage = 3,
                    ),
                marketLatestPrice = 100.45,
            )

        assertThat(stop).isCloseTo(100.14865, offset(0.000001))
    }

    @Test
    fun `trails from guardian best favorable price when latest price has pulled back`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState =
            guardianState(side = "LONG", currentStopPrice = 100.08)
                .copy(bestFavorablePrice = 100.70)
        repository.save(
            lifecycleState(
                side = "LONG",
                runnerProtectionActivated = true,
                suggestedStopPrice = 100.08,
                bestFavorablePrice = 100.20,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
            ),
        )
        val resolver = PositionGuardianPolicyStopResolver(repository, tpSlConfig())

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETHEUR",
                        positionAmt = 1.0,
                        entryPrice = 100.0,
                        unrealizedPnl = 0.10,
                        leverage = 3,
                    ),
                marketLatestPrice = 100.45,
            )

        assertThat(stop).isCloseTo(100.3979, offset(0.000001))
    }

    @Test
    fun `recommends fresh runner stop for live sol long when lifecycle snapshot price is stale`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState =
            PositionGuardianState(
                guardianId = "SOLEUR#FUTURES_LIVE:SOLEUR",
                trackId = "SOLEUR#FUTURES_LIVE",
                symbol = "SOLEUR",
                side = "LONG",
                entryPrice = 74.63,
                quantity = 1.339,
                openedAt = Instant.parse("2026-07-18T13:18:29Z"),
                currentStopPrice = 74.6967096,
                lastSubmittedStopPrice = 74.6967096,
                bestFavorablePrice = 74.97,
                updatedAt = now,
            )
        repository.save(
            FuturesLifecycleState(
                trackId = "SOLEUR#FUTURES_LIVE",
                symbol = "SOLEUR",
                side = "LONG",
                entryRegime = MarketRegime.RANGE.name,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                entryPrice = 74.637,
                quantity = 1.339,
                runnerProtectionActivated = true,
                preTp1ProfitLockActivated = true,
                preTp1ProfitLockStopPrice = 74.6967096,
                preTp1ProfitLockTriggerPercent = 0.30,
                preTp1ProfitLockStopOffsetPercent = 0.08,
                suggestedStopPrice = 74.6967096,
                bestFavorablePrice = 74.96,
                openedAt = Instant.parse("2026-07-18T13:18:29Z"),
                updatedAt = now,
            ),
        )
        val resolver = PositionGuardianPolicyStopResolver(repository, tpSlConfig())

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "SOL-PERP-INTX",
                        positionAmt = 1.339,
                        entryPrice = 74.637,
                        unrealizedPnl = 0.037492,
                        leverage = 3,
                    ),
                marketLatestPrice = 74.97,
            )

        assertThat(stop).isCloseTo(74.74509, offset(0.000001))
    }

    @Test
    fun `uses lifecycle stored trigger for active guardian runner trail`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState =
            PositionGuardianState(
                guardianId = "SOLEUR#FUTURES_LIVE:SOLEUR",
                trackId = "SOLEUR#FUTURES_LIVE",
                symbol = "SOLEUR",
                side = "LONG",
                entryPrice = 74.63,
                quantity = 1.339,
                openedAt = Instant.parse("2026-07-18T13:18:29Z"),
                currentStopPrice = 74.73512,
                lastSubmittedStopPrice = 74.73512,
                bestFavorablePrice = 75.028,
                updatedAt = now,
            )
        repository.save(
            FuturesLifecycleState(
                trackId = "SOLEUR#FUTURES_LIVE",
                symbol = "SOLEUR",
                side = "LONG",
                entryRegime = MarketRegime.RANGE.name,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                entryPrice = 74.637,
                quantity = 1.339,
                runnerProtectionActivated = true,
                preTp1ProfitLockActivated = true,
                preTp1ProfitLockStopPrice = 74.6967096,
                preTp1ProfitLockTriggerPercent = 0.30,
                preTp1ProfitLockStopOffsetPercent = 0.08,
                suggestedStopPrice = 74.73512,
                bestFavorablePrice = 75.037,
                openedAt = Instant.parse("2026-07-18T13:18:29Z"),
                updatedAt = now,
            ),
        )
        val resolver =
            PositionGuardianPolicyStopResolver(
                repository,
                tpSlConfig(preTp1ProfitLockTriggerPercent = 0.60),
            )

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "SOL-PERP-INTX",
                        positionAmt = 1.339,
                        entryPrice = 74.637,
                        unrealizedPnl = 0.037492,
                        leverage = 3,
                    ),
                marketLatestPrice = 75.002,
            )

        assertThat(stop).isCloseTo(74.811889, offset(0.000001))
    }

    @Test
    fun `trails from guardian protected stop before lifecycle runner flag catches up`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState =
            guardianState(side = "LONG", currentStopPrice = 100.08)
                .copy(bestFavorablePrice = 100.70)
        repository.save(
            lifecycleState(
                side = "LONG",
                runnerProtectionActivated = false,
                suggestedStopPrice = 100.08,
                bestFavorablePrice = 100.20,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
            ),
        )
        val resolver = PositionGuardianPolicyStopResolver(repository, tpSlConfig())

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETHEUR",
                        positionAmt = 1.0,
                        entryPrice = 100.0,
                        unrealizedPnl = 0.10,
                        leverage = 3,
                    ),
                marketLatestPrice = 100.45,
            )

        assertThat(stop).isCloseTo(100.3979, offset(0.000001))
    }

    @Test
    fun `uses guardian best favorable price for lifecycle runner protection trigger`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState =
            guardianState(side = "LONG", currentStopPrice = 99.25)
                .copy(bestFavorablePrice = 100.35)
        repository.save(
            lifecycleState(
                side = "LONG",
                runnerProtectionActivated = false,
                suggestedStopPrice = 99.25,
                bestFavorablePrice = 100.10,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
            ),
        )
        val resolver = PositionGuardianPolicyStopResolver(repository, tpSlConfig(preTp1ProfitLockTriggerPercent = 0.30))

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETHEUR",
                        positionAmt = 1.0,
                        entryPrice = 100.0,
                        unrealizedPnl = 0.10,
                        leverage = 3,
                    ),
                marketLatestPrice = 100.12,
            )

        assertThat(stop).isCloseTo(100.08, offset(0.000001))
    }

    @Test
    fun `recommends eth short pre tp1 stop from fresh guardian price before lifecycle catches up`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState =
            PositionGuardianState(
                guardianId = "ETHEUR#FUTURES_LIVE#ETHEUR#00000000-0000-4000-8000-000000000002",
                trackId = "ETHEUR#FUTURES_LIVE",
                symbol = "ETHEUR",
                side = "SHORT",
                entryPrice = 1886.94,
                quantity = 0.1589,
                openedAt = Instant.parse("2026-07-28T05:21:48Z"),
                currentStopPrice = 1903.93,
                lastSubmittedStopPrice = 1903.93,
                bestFavorablePrice = 1880.58,
                updatedAt = now,
            )
        repository.save(
            FuturesLifecycleState(
                trackId = "ETHEUR#FUTURES_LIVE",
                symbol = "ETHEUR",
                side = "SHORT",
                entryRegime = MarketRegime.RANGE.name,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                entryPrice = 1887.29,
                quantity = -0.1589,
                runnerProtectionActivated = false,
                preTp1ProfitLockActivated = false,
                suggestedStopPrice = null,
                bestFavorablePrice = 1881.75,
                openedAt = Instant.parse("2026-07-28T05:26:49Z"),
                updatedAt = now,
            ),
        )
        val resolver = PositionGuardianPolicyStopResolver(repository, tpSlConfig())

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETH-PERP-INTX",
                        positionAmt = -0.1589,
                        entryPrice = 1886.94,
                        unrealizedPnl = 0.2104475,
                        leverage = 3,
                    ),
                marketLatestPrice = 1880.58,
            )

        assertThat(stop).isCloseTo(1885.780168, offset(0.000001))
    }

    @Test
    fun `uses earlier pre tp1 lock trigger for premium scaled guardian position`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState =
            guardianState(side = "SHORT", currentStopPrice = 101.50)
                .copy(quantity = 10.0)
        repository.save(
            lifecycleState(
                side = "SHORT",
                runnerProtectionActivated = false,
                suggestedStopPrice = 101.50,
                bestFavorablePrice = 99.77,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
            ),
        )
        val resolver =
            PositionGuardianPolicyStopResolver(
                lifecycleStateRepository = repository,
                tpSlConfig = tpSlConfig(preTp1ProfitLockTriggerPercent = 0.30),
                guardianConfig = premiumGuardianConfig(),
            )

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETHEUR",
                        positionAmt = -10.0,
                        entryPrice = 100.0,
                        unrealizedPnl = 0.23,
                        leverage = 5,
                    ),
                marketLatestPrice = 99.77,
            )

        assertThat(stop).isCloseTo(99.92, offset(0.000001))
    }

    @Test
    fun `does not use earlier pre tp1 lock trigger for non premium guardian position`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState =
            guardianState(side = "SHORT", currentStopPrice = 101.50)
                .copy(quantity = 1.0)
        repository.save(
            lifecycleState(
                side = "SHORT",
                runnerProtectionActivated = false,
                suggestedStopPrice = 101.50,
                bestFavorablePrice = 99.77,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
            ),
        )
        val resolver =
            PositionGuardianPolicyStopResolver(
                lifecycleStateRepository = repository,
                tpSlConfig = tpSlConfig(preTp1ProfitLockTriggerPercent = 0.30),
                guardianConfig = premiumGuardianConfig(),
            )

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETHEUR",
                        positionAmt = -1.0,
                        entryPrice = 100.0,
                        unrealizedPnl = 0.23,
                        leverage = 5,
                    ),
                marketLatestPrice = 99.77,
            )

        assertThat(stop).isNull()
    }

    @Test
    fun `returns null when lifecycle state is missing`() {
        val resolver = PositionGuardianPolicyStopResolver(InMemoryFuturesLifecycleStateRepository(), tpSlConfig())

        val stop =
            resolver.resolve(
                state = guardianState(side = "LONG", currentStopPrice = 100.25),
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETHEUR",
                        positionAmt = 1.0,
                        entryPrice = 100.0,
                        unrealizedPnl = 1.6,
                        leverage = 3,
                    ),
            )

        assertThat(stop).isNull()
    }

    @Test
    fun `returns null when fresh price is missing`() {
        val repository = InMemoryFuturesLifecycleStateRepository()
        val guardianState = guardianState(side = "LONG", currentStopPrice = 100.25)
        repository.save(
            lifecycleState(
                side = "LONG",
                runnerProtectionActivated = true,
                suggestedStopPrice = 100.25,
                bestFavorablePrice = 101.6,
                entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
            ),
        )
        val resolver = PositionGuardianPolicyStopResolver(repository, tpSlConfig())

        val stop =
            resolver.resolve(
                state = guardianState,
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "ETHEUR",
                        positionAmt = 1.0,
                        entryPrice = 100.0,
                        unrealizedPnl = 1.6,
                        leverage = 3,
                    ),
            )

        assertThat(stop).isNull()
    }

    private fun tpSlConfig(preTp1ProfitLockTriggerPercent: Double = 0.30): FuturesTpSlConfig =
        FuturesTpSlConfig(
            enabled = true,
            mode = FuturesTpSlMode.RUNNER_ONLY,
            tp1TriggerPercent = 1.2,
            preTp1ProfitLockTriggerPercent = preTp1ProfitLockTriggerPercent,
            preTp1ProfitLockStopOffsetPercent = 0.08,
            rangeDriftPreRunnerProfitLockEnabled = true,
        )

    private fun premiumGuardianConfig(): PositionGuardianConfig =
        PositionGuardianConfig(
            enabled = true,
            premiumEarlyProtectionEnabled = true,
            premiumEarlyProtectionTriggerPercent = 0.22,
            premiumEarlyProtectionMinNotional = 900.0,
            premiumEarlyProtectionMinLeverage = 5.0,
        )

    private fun guardianState(
        side: String,
        currentStopPrice: Double,
    ): PositionGuardianState =
        PositionGuardianState(
            guardianId = "guardian-1",
            trackId = "ETHEUR#FUTURES_LIVE",
            symbol = "ETHEUR",
            side = side,
            entryPrice = 100.0,
            quantity = 1.0,
            openedAt = now.minusSeconds(120),
            currentStopPrice = currentStopPrice,
            lastSubmittedStopPrice = currentStopPrice,
            updatedAt = now,
        )

    private fun lifecycleState(
        side: String,
        runnerProtectionActivated: Boolean,
        suggestedStopPrice: Double,
        bestFavorablePrice: Double,
        entryRangeBias: String,
    ): FuturesLifecycleState =
        FuturesLifecycleState(
            trackId = "ETHEUR#FUTURES_LIVE",
            symbol = "ETHEUR",
            side = side,
            entryRegime = MarketRegime.RANGE.name,
            entryRangeBias = entryRangeBias,
            entryPrice = 100.0,
            quantity = if (side == "LONG") 1.0 else -1.0,
            runnerProtectionActivated = runnerProtectionActivated,
            suggestedStopPrice = suggestedStopPrice,
            bestFavorablePrice = bestFavorablePrice,
            openedAt = now.minusSeconds(120),
            updatedAt = now,
        )

    private class InMemoryFuturesLifecycleStateRepository : FuturesLifecycleStateRepository {
        private val states = mutableMapOf<String, FuturesLifecycleState>()

        override fun load(
            trackId: String,
            symbol: String,
        ): FuturesLifecycleState? = states["$trackId:$symbol"]

        override fun save(state: FuturesLifecycleState) {
            states["${state.trackId}:${state.symbol}"] = state
        }

        override fun delete(
            trackId: String,
            symbol: String,
        ) {
            states.remove("$trackId:$symbol")
        }
    }
}
