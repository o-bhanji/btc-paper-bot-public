package com.banjii.bot.execution.futures

import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.OrderSide
import com.banjii.bot.persistence.PositionGuardianStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The guardian loads its state by `trackId` and `symbol`, so the only failure that matters here is
 * the silent one: a key composed differently from the rest of the system writes a row nobody reads,
 * and the logs would show a successful handoff while the position went untrailed — the exact defect
 * this code exists to fix, wearing a disguise.
 *
 * The expected ids below illustrate the format: `ETHEUR#FUTURES_LIVE` as the track, and
 * `<track>#<symbol>#<orderId>` as the guardian id, matching what the market path writes.
 */
class PassiveEntryGuardianHandoffFactoryTest {
    @Test
    fun `builds the same track and guardian ids the market path uses`() {
        val state = PassiveEntryGuardianHandoffFactory.toGuardianState(handoff(), NOW)

        assertThat(state.trackId).isEqualTo("ETHEUR#FUTURES_LIVE")
        assertThat(state.guardianId).isEqualTo("ETHEUR#FUTURES_LIVE#ETHEUR#$ORDER_ID")
        assertThat(state.symbol).isEqualTo("ETHEUR")
        assertThat(state.sourceOrderId).isEqualTo(ORDER_ID)
    }

    @Test
    fun `carries the venue fill price and the submitted stop`() {
        val state = PassiveEntryGuardianHandoffFactory.toGuardianState(handoff(), NOW)

        assertThat(state.entryPrice).isEqualTo(2000.00)
        assertThat(state.quantity).isEqualTo(0.5000)
        assertThat(state.currentStopPrice).isEqualTo(2020.00)
        assertThat(state.lastSubmittedStopPrice).isEqualTo(2020.00)
    }

    @Test
    fun `the position is active from the moment it is handed over`() {
        val state = PassiveEntryGuardianHandoffFactory.toGuardianState(handoff(), NOW)

        assertThat(state.status).isEqualTo(PositionGuardianStatus.ACTIVE)
        assertThat(state.openedAt).isEqualTo(NOW)
        assertThat(state.updatedAt).isEqualTo(NOW)
        assertThat(state.updateCount).isZero()
    }

    /** A sell from flat opens a short; the guardian trails in the opposite direction for each. */
    @Test
    fun `a sell becomes a short and a buy becomes a long`() {
        assertThat(PassiveEntryGuardianHandoffFactory.toGuardianState(handoff(OrderSide.SELL), NOW).side)
            .isEqualTo("SHORT")
        assertThat(PassiveEntryGuardianHandoffFactory.toGuardianState(handoff(OrderSide.BUY), NOW).side)
            .isEqualTo("LONG")
    }

    /** Quantity is a magnitude in guardian state; direction is carried by [side]. */
    @Test
    fun `a negative quantity is stored as a magnitude`() {
        val state = PassiveEntryGuardianHandoffFactory.toGuardianState(handoff(quantity = -0.5000), NOW)

        assertThat(state.quantity).isEqualTo(0.5000)
    }

    private fun handoff(
        side: OrderSide = OrderSide.SELL,
        quantity: Double = 0.5000,
    ) = PassiveEntryCoordinator.GuardianHandoff(
        intent = intent(side),
        orderId = ORDER_ID,
        entryPrice = 2000.00,
        quantity = quantity,
        stopPrice = 2020.00,
    )

    private fun intent(side: OrderSide) =
        OrderIntent(
            intentId = "ETHEUR#2025-01-01T00:00:00Z#${side.name}",
            sourceDecisionTimestamp = "2025-01-01T00:00:00Z",
            symbol = "ETHEUR",
            strategyVersion = "C02",
            experimentName = "eth-perp-readiness-v1",
            executionMode = ExecutionMode.FUTURES_LIVE,
            side = side,
            estimatedPrice = 1999.00,
            requestedTradeAllocationPercent = 20.0,
            estimatedNotionalEur = 1000.0,
            estimatedQuantityBtc = 0.5000,
            riskApproved = true,
            strategyReason = "test",
            riskReason = "test",
            status = OrderIntentStatus.FILLED,
            statusReason = "test",
            createdAt = "2025-01-01T00:00:00Z",
            updatedAt = "2025-01-01T00:05:00Z",
            venueOrderId = ORDER_ID,
            attachedStopPrice = 2020.00,
        )

    private companion object {
        const val ORDER_ID = "00000000-0000-4000-8000-000000000001"
        val NOW: Instant = Instant.parse("2025-01-01T00:05:00Z")
    }
}
