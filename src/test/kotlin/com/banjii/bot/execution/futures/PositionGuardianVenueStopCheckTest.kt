package com.banjii.bot.execution.futures

import com.banjii.bot.config.PositionGuardianMode
import com.banjii.bot.model.OrderSide
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.portfolio.PaperTradeResult
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The guardian decides from its own memory of what it submitted, and replaces a stop by cancelling
 * the one that is there. When something outside the system has tightened that stop — the account
 * holder, by hand — the memory is stale and the replacement is a downgrade, silently.
 *
 * The check is deliberately **fail-open**: an execution service that cannot report the venue's stop
 * submits exactly as it always did. That is what lets this run unconditionally — it can only ever
 * add protection, never withhold a stop improvement that would have happened before.
 */
class PositionGuardianVenueStopCheckTest {
    /** A short is closed by buying above it, so a lower buy stop is the tighter one. */
    @Test
    fun `a tighter stop at the venue is left alone and adopted`() {
        val service = readableService(venueStop = 1880.93)

        val result = submit(service, side = "SHORT", recommendedStop = 1890.0)

        assertThat(result).isEqualTo(PositionGuardianStopSubmissionResult.RefusedVenueStopBetter(1880.93))
        assertThat(service.lastRequest).describedAs("must not have replaced the stop").isNull()
    }

    @Test
    fun `a looser stop at the venue is replaced as normal`() {
        val service = readableService(venueStop = 1899.0)

        val result = submit(service, side = "SHORT", recommendedStop = 1890.0)

        assertThat(result).isEqualTo(PositionGuardianStopSubmissionResult.Submitted)
        assertThat(service.lastRequest?.stopTriggerPrice).isEqualTo(1890.0)
    }

    /** Equal is not better; refusing here would stall the guardian on its own previous work. */
    @Test
    fun `an identical stop at the venue still submits`() {
        val service = readableService(venueStop = 1890.0)

        val result = submit(service, side = "SHORT", recommendedStop = 1890.0)

        assertThat(result).isEqualTo(PositionGuardianStopSubmissionResult.Submitted)
    }

    /** A long is closed by selling below it, so the comparison inverts. */
    @Test
    fun `for a long, a higher stop at the venue is the better one`() {
        val refused = readableService(venueStop = 75.20)
        val submitted = readableService(venueStop = 74.10)

        assertThat(submit(refused, side = "LONG", recommendedStop = 75.05))
            .isEqualTo(PositionGuardianStopSubmissionResult.RefusedVenueStopBetter(75.20))
        assertThat(submit(submitted, side = "LONG", recommendedStop = 75.05))
            .isEqualTo(PositionGuardianStopSubmissionResult.Submitted)
    }

    /**
     * Fail-open. An unreadable venue must never suppress a stop improvement, or a venue outage would
     * quietly cost the trailing this whole component exists to provide.
     */
    @Test
    fun `an unknown venue stop submits exactly as before`() {
        val service = readableService(venueStop = null)

        val result = submit(service, side = "SHORT", recommendedStop = 1890.0)

        assertThat(result).isEqualTo(PositionGuardianStopSubmissionResult.Submitted)
        assertThat(service.lastRequest?.stopTriggerPrice).isEqualTo(1890.0)
    }

    /** An execution service with no venue-reading capability keeps the old behaviour. */
    @Test
    fun `a service that cannot report the venue stop submits as before`() {
        val service = PlainService(stopUpdateSuccess = true)

        val result = submit(service, side = "SHORT", recommendedStop = 1890.0)

        assertThat(result).isEqualTo(PositionGuardianStopSubmissionResult.Submitted)
    }

    @Test
    fun `a rejected submission is a failure, not a refusal`() {
        val service = readableService(venueStop = 1899.0, stopUpdateSuccess = false)

        val result = submit(service, side = "SHORT", recommendedStop = 1890.0)

        assertThat(result).isEqualTo(PositionGuardianStopSubmissionResult.Failed)
    }

    @Test
    fun `the venue is not consulted when there is nothing to submit`() {
        val service = readableService(venueStop = 1880.93)

        val result = submit(service, side = "SHORT", recommendedStop = 1890.0, wouldSubmit = false)

        assertThat(result).isEqualTo(PositionGuardianStopSubmissionResult.NotAttempted)
        assertThat(service.venueReads).isZero()
    }

    @Test
    fun `the venue is not consulted in observe mode`() {
        val service = readableService(venueStop = 1880.93)

        val result = submit(service, side = "SHORT", recommendedStop = 1890.0, mode = PositionGuardianMode.OBSERVE)

        assertThat(result).isEqualTo(PositionGuardianStopSubmissionResult.NotAttempted)
        assertThat(service.venueReads).isZero()
    }

    private fun submit(
        service: FuturesLiveExecutionService,
        side: String,
        recommendedStop: Double,
        wouldSubmit: Boolean = true,
        mode: PositionGuardianMode = PositionGuardianMode.ENFORCE,
    ): PositionGuardianStopSubmissionResult {
        val state = state(side)
        val snapshot = service.fetchAccountSnapshot()
        return PositionGuardianStopSubmitter(service).submit(
            state = state,
            position = snapshot.positions.single(),
            accountSnapshot = snapshot,
            decision =
                PositionGuardianDecision(
                    guardianId = state.guardianId,
                    trackId = state.trackId,
                    symbol = state.symbol,
                    action = PositionGuardianAction.WOULD_IMPROVE_STOP,
                    mode = mode,
                    currentStopPrice = 1899.18,
                    recommendedStopPrice = recommendedStop,
                    improvementPercent = 0.43,
                    reason = "recommended stop improves protection",
                    wouldSubmit = wouldSubmit,
                ),
            marketLatestPrice = 1881.0,
        )
    }

    private fun state(side: String) =
        PositionGuardianState(
            guardianId = "ETHEUR#FUTURES_LIVE#ETHEUR#order-1",
            trackId = "ETHEUR#FUTURES_LIVE",
            symbol = "ETHEUR",
            side = side,
            entryPrice = 1882.32,
            quantity = 0.5000,
            openedAt = Instant.parse("2026-08-12T00:01:52Z"),
            currentStopPrice = 1899.18,
            lastSubmittedStopPrice = 1899.18,
            updatedAt = Instant.parse("2026-08-12T00:10:00Z"),
        )

    private fun readableService(
        venueStop: Double?,
        stopUpdateSuccess: Boolean = true,
    ) = ReadableService(venueStop, stopUpdateSuccess)

    private open class PlainService(
        private val stopUpdateSuccess: Boolean,
    ) : FuturesLiveExecutionService {
        var lastRequest: FuturesLiveExecutionService.Request? = null

        override fun fetchAccountSnapshot(): FuturesLiveExecutionService.AccountSnapshot =
            FuturesLiveExecutionService.AccountSnapshot(
                totalWalletBalance = 395.61,
                availableBalance = 350.0,
                positions =
                    listOf(
                        FuturesLiveExecutionService.PositionSnapshot(
                            symbol = "ETHEUR",
                            positionAmt = -0.5000,
                            entryPrice = 1882.32,
                            unrealizedPnl = 0.2,
                            leverage = 5,
                        ),
                    ),
            )

        override fun applySignal(request: FuturesLiveExecutionService.Request): PaperTradeResult {
            lastRequest = request
            return PaperTradeResult(portfolio = request.portfolio, futuresProtectiveStopUpdated = stopUpdateSuccess)
        }
    }

    private class ReadableService(
        private val venueStop: Double?,
        stopUpdateSuccess: Boolean,
    ) : PlainService(stopUpdateSuccess), VenueProtectiveStopReadable {
        var venueReads = 0
            private set

        override fun liveProtectiveStopPrice(side: OrderSide): Double? {
            venueReads++
            return venueStop
        }
    }
}
