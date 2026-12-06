package com.banjii.bot.persistence

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class PositionGuardianStateRepositoryTest {
    @Test
    fun `local repository saves loads and deletes guardian state`() {
        val repository = LocalPositionGuardianStateRepository()
        val now = Instant.parse("2026-07-16T14:08:33Z")
        val state =
            PositionGuardianState(
                guardianId = "guardian-1",
                trackId = "ETHEUR#FUTURES_LIVE",
                symbol = "ETHEUR",
                side = "SHORT",
                entryPrice = 1886.88,
                quantity = 0.1052,
                openedAt = now,
                sourceOrderId = "order-1",
                currentStopPrice = 1903.22,
                updatedAt = now,
            )

        repository.save(state)

        assertThat(repository.load("ETHEUR#FUTURES_LIVE", "ETHEUR")).isEqualTo(state)
        assertThat(repository.loadActive()).containsExactly(state)

        repository.delete("ETHEUR#FUTURES_LIVE", "ETHEUR")

        assertThat(repository.load("ETHEUR#FUTURES_LIVE", "ETHEUR")).isNull()
        assertThat(repository.loadActive()).isEmpty()
    }

    @Test
    fun `local repository returns active and error cooldown states for guardian evaluation`() {
        val repository = LocalPositionGuardianStateRepository()
        val now = Instant.parse("2026-07-16T14:08:33Z")
        val active =
            PositionGuardianState(
                guardianId = "guardian-active",
                trackId = "ETHEUR#FUTURES_LIVE",
                symbol = "ETHEUR",
                side = "SHORT",
                entryPrice = 1886.88,
                quantity = 0.1052,
                openedAt = now,
                status = PositionGuardianStatus.ACTIVE,
                updatedAt = now,
            )
        val cooldown =
            active.copy(
                guardianId = "guardian-cooldown",
                trackId = "SOLEUR#FUTURES_LIVE",
                symbol = "SOLEUR",
                status = PositionGuardianStatus.ERROR_COOLDOWN,
            )
        val flat =
            active.copy(
                guardianId = "guardian-flat",
                trackId = "BTCEUR#FUTURES_LIVE",
                symbol = "BTCEUR",
                status = PositionGuardianStatus.FLAT,
            )

        repository.save(active)
        repository.save(cooldown)
        repository.save(flat)

        assertThat(repository.loadActive()).containsExactlyInAnyOrder(active, cooldown)
    }

    @Test
    fun `no op repository ignores guardian state`() {
        val repository = NoOpPositionGuardianStateRepository()
        val now = Instant.parse("2026-07-16T14:08:33Z")

        repository.save(
            PositionGuardianState(
                guardianId = "guardian-1",
                trackId = "ETHEUR#FUTURES_LIVE",
                symbol = "ETHEUR",
                side = "SHORT",
                entryPrice = 1886.88,
                quantity = 0.1052,
                openedAt = now,
                updatedAt = now,
            ),
        )

        assertThat(repository.load("ETHEUR#FUTURES_LIVE", "ETHEUR")).isNull()
        assertThat(repository.loadActive()).isEmpty()
    }
}
