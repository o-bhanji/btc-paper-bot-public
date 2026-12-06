package com.banjii.bot.execution.futures

import com.banjii.bot.persistence.FuturesLifecycleState
import com.banjii.bot.persistence.FuturesLifecycleStateRepository
import com.banjii.bot.persistence.LocalPositionGuardianStateRepository
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.persistence.PositionGuardianStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class PositionGuardianLifecycleStateAdopterTest {
    private val now = Instant.parse("2026-07-26T15:30:00Z")

    @Test
    fun `adopts lifecycle open position when guardian state is missing`() {
        val lifecycleState = lifecycleState()
        val lifecycleRepository = InMemoryFuturesLifecycleStateRepository(lifecycleState)
        val guardianRepository = LocalPositionGuardianStateRepository()
        val adopter =
            PositionGuardianLifecycleStateAdopter(
                lifecycleStateRepository = lifecycleRepository,
                guardianStateRepository = guardianRepository,
            )

        val adopted =
            adopter.adoptOpenLifecyclePositions(
                snapshot = accountSnapshot(positionAmt = 1.327),
                now = now,
            )

        val state = guardianRepository.load(lifecycleState.trackId, lifecycleState.symbol)
        assertThat(adopted).isEqualTo(1)
        assertThat(state?.status).isEqualTo(PositionGuardianStatus.ACTIVE)
        assertThat(state?.side).isEqualTo("LONG")
        assertThat(state?.currentStopPrice).isEqualTo(74.015286)
        assertThat(state?.bestFavorablePrice).isEqualTo(74.272)
    }

    @Test
    fun `reactivates flat guardian state when lifecycle and exchange still show open position`() {
        val lifecycleState = lifecycleState()
        val lifecycleRepository = InMemoryFuturesLifecycleStateRepository(lifecycleState)
        val guardianRepository = LocalPositionGuardianStateRepository()
        guardianRepository.save(
            PositionGuardianState(
                guardianId = "old",
                trackId = lifecycleState.trackId,
                symbol = lifecycleState.symbol,
                side = lifecycleState.side,
                entryPrice = lifecycleState.entryPrice,
                quantity = lifecycleState.quantity,
                openedAt = lifecycleState.openedAt.minusSeconds(60),
                status = PositionGuardianStatus.FLAT,
                updatedAt = now.minusSeconds(60),
            ),
        )
        val adopter =
            PositionGuardianLifecycleStateAdopter(
                lifecycleStateRepository = lifecycleRepository,
                guardianStateRepository = guardianRepository,
            )

        val adopted =
            adopter.adoptOpenLifecyclePositions(
                snapshot = accountSnapshot(positionAmt = 1.327),
                now = now,
            )

        val state = guardianRepository.load(lifecycleState.trackId, lifecycleState.symbol)
        assertThat(adopted).isEqualTo(1)
        assertThat(state?.status).isEqualTo(PositionGuardianStatus.ACTIVE)
        assertThat(state?.openedAt).isEqualTo(lifecycleState.openedAt)
    }

    @Test
    fun `does not adopt lifecycle state when exchange does not show matching open position`() {
        val lifecycleState = lifecycleState()
        val lifecycleRepository = InMemoryFuturesLifecycleStateRepository(lifecycleState)
        val guardianRepository = LocalPositionGuardianStateRepository()
        val adopter =
            PositionGuardianLifecycleStateAdopter(
                lifecycleStateRepository = lifecycleRepository,
                guardianStateRepository = guardianRepository,
            )

        val adopted =
            adopter.adoptOpenLifecyclePositions(
                snapshot = accountSnapshot(positionAmt = 0.0),
                now = now,
            )

        assertThat(adopted).isZero()
        assertThat(guardianRepository.load(lifecycleState.trackId, lifecycleState.symbol)).isNull()
    }

    private fun lifecycleState(): FuturesLifecycleState =
        FuturesLifecycleState(
            trackId = "SOLEUR#FUTURES_LIVE",
            symbol = "SOLEUR",
            side = "LONG",
            entryRegime = "RANGE",
            entryRangeBias = "RANGE_BEARISH_DRIFT",
            entryPrice = 73.736,
            quantity = 1.327,
            bestFavorablePrice = 74.272,
            suggestedStopPrice = 74.015286,
            openedAt = Instant.parse("2026-07-24T20:46:49.229845736Z"),
            updatedAt = Instant.parse("2026-07-25T05:01:49.359223389Z"),
        )

    private fun accountSnapshot(positionAmt: Double): FuturesLiveExecutionService.AccountSnapshot =
        FuturesLiveExecutionService.AccountSnapshot(
            totalWalletBalance = 395.61,
            availableBalance = 350.0,
            positions =
                listOf(
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "SOL-PERP-INTX",
                        positionAmt = positionAmt,
                        entryPrice = 73.736,
                        unrealizedPnl = 0.5,
                        leverage = 3,
                    ),
                ),
        )

    private class InMemoryFuturesLifecycleStateRepository(
        private val state: FuturesLifecycleState,
    ) : FuturesLifecycleStateRepository {
        override fun load(
            trackId: String,
            symbol: String,
        ): FuturesLifecycleState? = state.takeIf { it.trackId == trackId && it.symbol == symbol }

        override fun loadAll(): List<FuturesLifecycleState> = listOf(state)

        override fun save(state: FuturesLifecycleState) {
            error("not needed")
        }

        override fun delete(
            trackId: String,
            symbol: String,
        ) {
            error("not needed")
        }
    }
}
