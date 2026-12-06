package com.banjii.bot.execution.futures

import com.banjii.bot.model.EquitySnapshot
import com.banjii.bot.persistence.EquitySnapshotRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The instrument that finally lets this system measure its own profit, so its failure modes matter
 * more than its happy path.
 *
 * Two properties carry everything. **One row per day** — the bot wakes every five minutes across
 * four Lambdas, and without the date key it would write thousands of rows and destroy the series it
 * exists to build. And **never write a bad reading** — this series is sparse, so a single zero would
 * appear on the equity curve as a total loss and be indistinguishable from a real one.
 */
class EquitySnapshotServiceTest {
    @Test
    fun `captures the venue's balance under a date-keyed id`() {
        val repository = RecordingRepository()

        val captured = service(repository).capture(PORTFOLIO)

        assertThat(captured).isTrue()
        val snapshot = repository.saved.single()
        assertThat(snapshot.snapshotId).isEqualTo("EQUITY#FUTURES_LIVE#2026-08-11")
        assertThat(snapshot.date).isEqualTo("2026-08-11")
        assertThat(snapshot.totalBalance).isEqualTo(250.0)
        assertThat(snapshot.unrealizedPnl).isEqualTo(1.25)
        assertThat(snapshot.openPositions).isEqualTo(2)
        assertThat(snapshot.capturedAt).isEqualTo(NOW.toString())
    }

    /** Balance plus open P&L: what the account would be worth if everything closed now. */
    @Test
    fun `equity adds unrealised P&L to the balance`() {
        val repository = RecordingRepository()

        service(repository).capture(PORTFOLIO)

        assertThat(repository.saved.single().equity).isEqualTo(251.25)
    }

    /**
     * 288 invocations a day across four Lambdas all produce the same key, so the store overwrites
     * rather than accumulating. Without this the series would be unusable within a day.
     */
    @Test
    fun `every capture on the same day writes the same id`() {
        val repository = RecordingRepository()
        val service = service(repository)

        repeat(5) { service.capture(PORTFOLIO) }

        assertThat(repository.saved).hasSize(5)
        assertThat(repository.saved.map { it.snapshotId }.distinct()).hasSize(1)
    }

    @Test
    fun `a different day writes a different id`() {
        val repository = RecordingRepository()

        service(repository, now = Instant.parse("2026-08-11T23:59:00Z")).capture(PORTFOLIO)
        service(repository, now = Instant.parse("2026-08-12T00:01:00Z")).capture(PORTFOLIO)

        assertThat(repository.saved.map { it.date }).containsExactly("2026-08-11", "2026-08-12")
    }

    /**
     * A zero balance is far more likely to be a failed read than a real account state, and on a
     * series this sparse one bad row is indistinguishable from a catastrophic loss.
     */
    @Test
    fun `a non-positive balance is refused rather than recorded`() {
        listOf(0.0, -1.0).forEach { balance ->
            val repository = RecordingRepository()

            val captured = service(repository, balance = balance).capture(PORTFOLIO)

            assertThat(captured).describedAs("balance $balance").isFalse()
            assertThat(repository.saved).isEmpty()
        }
    }

    @Test
    fun `an unavailable account reading writes nothing`() {
        val repository = RecordingRepository()

        val captured = EquitySnapshotService(repository, accountReader = { null }, clock = { NOW }).capture(PORTFOLIO)

        assertThat(captured).isFalse()
        assertThat(repository.saved).isEmpty()
    }

    @Test
    fun `a venue read that throws does not propagate into the trading cycle`() {
        val repository = RecordingRepository()

        val captured =
            EquitySnapshotService(
                repository,
                accountReader = { error("venue unreachable") },
                clock = { NOW },
            ).capture(PORTFOLIO)

        assertThat(captured).isFalse()
        assertThat(repository.saved).isEmpty()
    }

    /** Measurement must never be able to stop the bot trading. */
    @Test
    fun `a failing store does not propagate`() {
        val captured =
            EquitySnapshotService(
                repository = ThrowingRepository(),
                accountReader = { EquitySnapshotService.AccountValue(250.0, 1.25, 2) },
                clock = { NOW },
            ).capture(PORTFOLIO)

        assertThat(captured).isFalse()
    }

    @Test
    fun `no repository means no capture and no failure`() {
        val service =
            EquitySnapshotService(
                repository = null,
                accountReader = { error("must not be consulted") },
                clock = { NOW },
            )

        assertThat(service.capture(PORTFOLIO)).isFalse()
    }

    private fun service(
        repository: EquitySnapshotRepository,
        now: Instant = NOW,
        balance: Double = 250.0,
    ) = EquitySnapshotService(
        repository = repository,
        accountReader = { EquitySnapshotService.AccountValue(balance, 1.25, 2) },
        clock = { now },
    )

    private open class RecordingRepository : EquitySnapshotRepository {
        val saved = mutableListOf<EquitySnapshot>()

        override fun save(snapshot: EquitySnapshot) {
            saved += snapshot
        }

        override fun findAll(portfolio: String): List<EquitySnapshot> = saved
    }

    private class ThrowingRepository : RecordingRepository() {
        override fun save(snapshot: EquitySnapshot) = error("dynamo unavailable")
    }

    private companion object {
        const val PORTFOLIO = "FUTURES_LIVE"
        val NOW: Instant = Instant.parse("2026-08-11T22:30:00Z")
    }
}
