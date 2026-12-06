package com.banjii.bot.execution.futures

import com.banjii.bot.config.PositionGuardianConfig
import com.banjii.bot.config.PositionGuardianMode
import com.banjii.bot.persistence.PositionGuardianState
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.offset
import org.junit.jupiter.api.Test
import java.time.Instant

class PositionGuardianServiceTest {
    private val service = PositionGuardianService()
    private val now = Instant.parse("2026-07-16T14:30:00Z")
    private val event =
        PositionGuardianEvent(
            guardianId = "guardian-1",
            trackId = "ETHEUR#FUTURES_LIVE",
            symbol = "ETHEUR",
            triggeredAt = now,
        )

    @Test
    fun `disabled guardian does nothing`() {
        val decision =
            service.evaluate(
                baseRequest(
                    config = PositionGuardianConfig(enabled = false),
                    policyRecommendedStopPrice = 1882.24,
                ),
            )

        assertThat(decision.action).isEqualTo(PositionGuardianAction.NOOP_DISABLED)
        assertThat(decision.wouldSubmit).isFalse()
    }

    @Test
    fun `observe mode identifies missing protective stop without submitting`() {
        val decision =
            service.evaluate(
                baseRequest(
                    state = baseState(currentStopPrice = null, lastSubmittedStopPrice = null),
                    policyRecommendedStopPrice = 1882.24,
                ),
            )

        assertThat(decision.action).isEqualTo(PositionGuardianAction.WOULD_RECREATE_MISSING_STOP)
        assertThat(decision.recommendedStopPrice).isEqualTo(1882.24)
        assertThat(decision.wouldSubmit).isFalse()
    }

    @Test
    fun `observe mode identifies short stop improvement`() {
        val decision =
            service.evaluate(
                baseRequest(
                    state = baseState(currentStopPrice = 1885.37),
                    policyRecommendedStopPrice = 1882.24,
                ),
            )

        assertThat(decision.action).isEqualTo(PositionGuardianAction.WOULD_IMPROVE_STOP)
        assertThat(decision.currentStopPrice).isEqualTo(1885.37)
        assertThat(decision.recommendedStopPrice).isEqualTo(1882.24)
        assertThat(decision.improvementPercent).isCloseTo(0.1660, offset(0.0001))
        assertThat(decision.wouldSubmit).isFalse()
    }

    @Test
    fun `enforce mode marks safe improvement as submittable`() {
        val decision =
            service.evaluate(
                baseRequest(
                    state = baseState(currentStopPrice = 1885.37),
                    policyRecommendedStopPrice = 1882.24,
                    config =
                        PositionGuardianConfig(
                            enabled = true,
                            mode = PositionGuardianMode.ENFORCE,
                        ),
                ),
            )

        assertThat(decision.action).isEqualTo(PositionGuardianAction.WOULD_IMPROVE_STOP)
        assertThat(decision.wouldSubmit).isTrue()
    }

    @Test
    fun `guardian ignores flat exchange position`() {
        val decision =
            service.evaluate(
                baseRequest(
                    position = null,
                    policyRecommendedStopPrice = 1882.24,
                ),
            )

        assertThat(decision.action).isEqualTo(PositionGuardianAction.NOOP_FLAT)
        assertThat(decision.wouldSubmit).isFalse()
    }

    @Test
    fun `guardian does not age out exchange confirmed open position`() {
        val decision =
            service.evaluate(
                baseRequest(
                    state =
                        baseState(currentStopPrice = 1885.37)
                            .copy(openedAt = now.minusSeconds(7 * 60 * 60)),
                    policyRecommendedStopPrice = 1882.24,
                    config =
                        PositionGuardianConfig(
                            enabled = true,
                            maxActiveMinutes = 360,
                        ),
                ),
            )

        assertThat(decision.action).isEqualTo(PositionGuardianAction.WOULD_IMPROVE_STOP)
        assertThat(decision.reason).isEqualTo("recommended stop improves protection")
    }

    @Test
    fun `guardian keeps adequate stop unchanged`() {
        val decision =
            service.evaluate(
                baseRequest(
                    state = baseState(currentStopPrice = 1881.50),
                    policyRecommendedStopPrice = 1882.24,
                ),
            )

        assertThat(decision.action).isEqualTo(PositionGuardianAction.NOOP_STOP_ALREADY_ADEQUATE)
        assertThat(decision.wouldSubmit).isFalse()
    }

    @Test
    fun `no policy stop decision still reports current synced stop`() {
        val decision =
            service.evaluate(
                baseRequest(
                    state = baseState(currentStopPrice = 1881.50),
                    policyRecommendedStopPrice = null,
                ),
            )

        assertThat(decision.action).isEqualTo(PositionGuardianAction.NOOP_NO_POLICY_STOP)
        assertThat(decision.currentStopPrice).isEqualTo(1881.50)
        assertThat(decision.recommendedStopPrice).isNull()
        assertThat(decision.wouldSubmit).isFalse()
    }

    private fun baseRequest(
        state: PositionGuardianState? = baseState(),
        position: FuturesLiveExecutionService.PositionSnapshot? = basePosition(),
        policyRecommendedStopPrice: Double? = null,
        config: PositionGuardianConfig = PositionGuardianConfig(enabled = true),
    ) = PositionGuardianService.EvaluateRequest(
        event = event,
        state = state,
        position = position,
        policyRecommendedStopPrice = policyRecommendedStopPrice,
        config = config,
        now = now,
    )

    private fun baseState(
        currentStopPrice: Double? = 1903.22,
        lastSubmittedStopPrice: Double? = currentStopPrice,
    ) = PositionGuardianState(
        guardianId = "guardian-1",
        trackId = "ETHEUR#FUTURES_LIVE",
        symbol = "ETHEUR",
        side = "SHORT",
        entryPrice = 1886.88,
        quantity = 0.1052,
        openedAt = Instant.parse("2026-07-16T14:08:33Z"),
        sourceOrderId = "order-1",
        currentStopPrice = currentStopPrice,
        lastSubmittedStopPrice = lastSubmittedStopPrice,
        updatedAt = now,
    )

    private fun basePosition() =
        FuturesLiveExecutionService.PositionSnapshot(
            symbol = "ETHEUR",
            positionAmt = -0.1052,
            entryPrice = 1886.88,
            unrealizedPnl = 0.41,
            leverage = 3,
        )
}
