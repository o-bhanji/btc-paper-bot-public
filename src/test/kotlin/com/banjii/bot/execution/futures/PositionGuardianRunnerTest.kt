package com.banjii.bot.execution.futures

import com.banjii.bot.config.PositionGuardianConfig
import com.banjii.bot.config.PositionGuardianMode
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.PositionOutcome
import com.banjii.bot.persistence.LocalPositionGuardianStateRepository
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.persistence.PositionGuardianStatus
import com.banjii.bot.portfolio.PaperTradeResult
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class PositionGuardianRunnerTest {
    private val now = Instant.parse("2026-07-16T14:30:00Z")

    @Test
    fun `runner evaluates active states against exchange snapshot`() {
        val repository = LocalPositionGuardianStateRepository()
        val state = baseState(currentStopPrice = 1885.37)
        repository.save(state)
        val decisions = mutableListOf<PositionGuardianDecision>()
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = fakeService(basePosition()),
                policyStopResolver = { _, _, _ -> 1882.24 },
                decisionLogger = decisions::add,
            )

        val result = runner.run(config = PositionGuardianConfig(enabled = true), now = now)

        assertThat(result.evaluatedCount).isEqualTo(1)
        assertThat(result.decisions).hasSize(1)
        assertThat(result.decisions.single().action).isEqualTo(PositionGuardianAction.WOULD_IMPROVE_STOP)
        assertThat(decisions).containsExactly(result.decisions.single())
        assertThat(repository.load(state.trackId, state.symbol)?.lastCheckedAt).isEqualTo(now)
    }

    @Test
    fun `runner marks state flat when exchange no longer has matching position`() {
        val repository = LocalPositionGuardianStateRepository()
        val state = baseState()
        repository.save(state)
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = fakeService(),
                policyStopResolver = { _, _, _ -> 1882.24 },
                decisionLogger = {},
            )

        val result = runner.run(config = PositionGuardianConfig(enabled = true), now = now)

        assertThat(result.decisions.single().action).isEqualTo(PositionGuardianAction.NOOP_FLAT)
        assertThat(repository.load(state.trackId, state.symbol)?.status).isEqualTo(PositionGuardianStatus.FLAT)
        assertThat(repository.loadActive()).isEmpty()
    }

    @Test
    fun `runner reactivates stale state when exchange still has matching position`() {
        val repository = LocalPositionGuardianStateRepository()
        val state =
            baseState(currentStopPrice = 1903.22)
                .copy(
                    status = PositionGuardianStatus.STALE,
                    openedAt = now.minusSeconds(7 * 60 * 60),
                )
        repository.save(state)
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = fakeService(basePosition()),
                policyStopResolver = { _, _, _ -> 1882.24 },
                decisionLogger = {},
            )

        val result =
            runner.run(
                config =
                    PositionGuardianConfig(
                        enabled = true,
                        maxActiveMinutes = 360,
                    ),
                now = now,
            )

        val updatedState = repository.load(state.trackId, state.symbol)
        assertThat(result.evaluatedCount).isEqualTo(1)
        assertThat(result.decisions.single().action).isEqualTo(PositionGuardianAction.WOULD_IMPROVE_STOP)
        assertThat(updatedState?.status).isEqualTo(PositionGuardianStatus.ACTIVE)
        assertThat(updatedState?.lastCheckedAt).isEqualTo(now)
    }

    @Test
    fun `runner invokes flat position backfill before retiring active state`() {
        val repository = LocalPositionGuardianStateRepository()
        val state = baseState()
        repository.save(state)
        var backfilledState: PositionGuardianState? = null
        var backfilledAt: Instant? = null
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = fakeService(),
                flatPositionBackfill = { flatState, flatAt ->
                    backfilledState = flatState
                    backfilledAt = flatAt
                    true
                },
                decisionLogger = {},
            )

        val result = runner.run(config = PositionGuardianConfig(enabled = true), now = now)

        assertThat(result.decisions.single().action).isEqualTo(PositionGuardianAction.NOOP_FLAT)
        assertThat(backfilledState?.guardianId).isEqualTo(state.guardianId)
        assertThat(backfilledAt).isEqualTo(now)
        assertThat(repository.load(state.trackId, state.symbol)?.status).isEqualTo(PositionGuardianStatus.FLAT)
    }

    @Test
    fun `runner can scope work to a guardian id`() {
        val repository = LocalPositionGuardianStateRepository()
        val ethState = baseState(symbol = "ETHEUR")
        val solState = baseState(symbol = "SOLEUR").copy(guardianId = "guardian-sol")
        repository.save(ethState)
        repository.save(solState)
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = fakeService(basePosition()),
                policyStopResolver = { _, _, _ -> 1882.24 },
                decisionLogger = {},
            )

        val result =
            runner.run(
                config = PositionGuardianConfig(enabled = true),
                now = now,
                guardianId = ethState.guardianId,
            )

        assertThat(result.evaluatedCount).isEqualTo(1)
        assertThat(result.decisions.single().guardianId).isEqualTo(ethState.guardianId)
    }

    @Test
    fun `runner can match venue product symbols to app symbols`() {
        val repository = LocalPositionGuardianStateRepository()
        val state = baseState(symbol = "SOLEUR")
        repository.save(state)
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService =
                    fakeService(
                        FuturesLiveExecutionService.PositionSnapshot(
                            symbol = "SOL-PERP-INTX",
                            positionAmt = -2.0,
                            entryPrice = 78.20,
                            unrealizedPnl = 0.42,
                            leverage = 3,
                        ),
                    ),
                policyStopResolver = { _, _, _ -> 77.80 },
                decisionLogger = {},
            )

        val result = runner.run(config = PositionGuardianConfig(enabled = true), now = now)

        assertThat(result.decisions.single().action).isEqualTo(PositionGuardianAction.WOULD_IMPROVE_STOP)
    }

    @Test
    fun `runner passes current tick best favorable price into policy resolver`() {
        val repository = LocalPositionGuardianStateRepository()
        val state =
            baseState(
                symbol = "SOLEUR",
                side = "SHORT",
                currentStopPrice = 75.218,
            ).copy(
                entryPrice = 74.55,
                bestFavorablePrice = null,
            )
        repository.save(state)
        var resolverSawBestFavorablePrice: Double? = null
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService =
                    fakeService(
                        FuturesLiveExecutionService.PositionSnapshot(
                            symbol = "SOL-PERP-INTX",
                            positionAmt = -1.331,
                            entryPrice = 74.55,
                            unrealizedPnl = 0.42,
                            leverage = 3,
                        ),
                    ),
                latestPriceProvider = { 74.49 },
                policyStopResolver = { syncedState, _, _ ->
                    resolverSawBestFavorablePrice = syncedState.bestFavorablePrice
                    74.482
                },
                decisionLogger = {},
            )

        val result = runner.run(config = PositionGuardianConfig(enabled = true), now = now)

        assertThat(result.decisions.single().action).isEqualTo(PositionGuardianAction.WOULD_IMPROVE_STOP)
        assertThat(resolverSawBestFavorablePrice).isCloseTo(74.49, org.assertj.core.api.Assertions.offset(0.0001))
        assertThat(repository.load(state.trackId, state.symbol)?.bestFavorablePrice)
            .isCloseTo(74.49, org.assertj.core.api.Assertions.offset(0.0001))
    }

    @Test
    fun `runner keeps market latest price when it is most favorable for best favorable tracking`() {
        val repository = LocalPositionGuardianStateRepository()
        val state =
            baseState(
                symbol = "SOLEUR",
                side = "LONG",
                currentStopPrice = 74.07,
            ).copy(
                entryPrice = 74.63,
                bestFavorablePrice = 74.748,
            )
        repository.save(state)
        var resolverSawBestFavorablePrice: Double? = null
        var resolverSawGuardianLatestPrice: Double? = null
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService =
                    fakeService(
                        FuturesLiveExecutionService.PositionSnapshot(
                            symbol = "SOL-PERP-INTX",
                            positionAmt = 1.339,
                            entryPrice = 74.63,
                            unrealizedPnl = (74.748 - 74.63) * 1.339,
                            leverage = 1,
                        ),
                    ),
                latestPriceProvider = { 74.86 },
                policyStopResolver = { syncedState, _, latestPrice ->
                    resolverSawBestFavorablePrice = syncedState.bestFavorablePrice
                    resolverSawGuardianLatestPrice = latestPrice
                    null
                },
                decisionLogger = {},
            )

        runner.run(config = PositionGuardianConfig(enabled = true), now = now)

        assertThat(resolverSawBestFavorablePrice).isCloseTo(74.86, org.assertj.core.api.Assertions.offset(0.0001))
        assertThat(resolverSawGuardianLatestPrice).isCloseTo(74.86, org.assertj.core.api.Assertions.offset(0.0001))
        assertThat(repository.load(state.trackId, state.symbol)?.bestFavorablePrice)
            .isCloseTo(74.86, org.assertj.core.api.Assertions.offset(0.0001))
    }

    @Test
    fun `runner falls back to candle price when mark price is absent`() {
        val repository = LocalPositionGuardianStateRepository()
        val state =
            baseState(
                symbol = "ETHEUR",
                side = "SHORT",
                currentStopPrice = 1865.66,
            ).copy(
                entryPrice = 1849.89,
                bestFavorablePrice = null,
            )
        repository.save(state)
        val positionSize = 0.5408
        val marketLatestPrice = 1850.62
        var resolverSawBestFavorablePrice: Double? = null
        var resolverSawLatestPrice: Double? = null
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService =
                    fakeService(
                        FuturesLiveExecutionService.PositionSnapshot(
                            symbol = "ETH-PERP-INTX",
                            positionAmt = -positionSize,
                            entryPrice = 1849.89,
                            unrealizedPnl = (1849.89 - 1844.14) * positionSize,
                            leverage = 5,
                        ),
                    ),
                latestPriceProvider = { marketLatestPrice },
                policyStopResolver = { syncedState, _, latestPrice ->
                    resolverSawBestFavorablePrice = syncedState.bestFavorablePrice
                    resolverSawLatestPrice = latestPrice
                    null
                },
                decisionLogger = {},
            )

        runner.run(config = PositionGuardianConfig(enabled = true), now = now)

        assertThat(resolverSawBestFavorablePrice)
            .isCloseTo(marketLatestPrice, org.assertj.core.api.Assertions.offset(0.0001))
        assertThat(resolverSawLatestPrice)
            .isCloseTo(marketLatestPrice, org.assertj.core.api.Assertions.offset(0.0001))
        assertThat(repository.load(state.trackId, state.symbol)?.bestFavorablePrice)
            .isCloseTo(marketLatestPrice, org.assertj.core.api.Assertions.offset(0.0001))
    }

    @Test
    fun `runner prefers exchange mark price over candle price for guardian policy context`() {
        val repository = LocalPositionGuardianStateRepository()
        val state =
            baseState(
                symbol = "ETHEUR",
                side = "SHORT",
                currentStopPrice = 1865.66,
            ).copy(
                entryPrice = 1849.89,
                bestFavorablePrice = null,
            )
        repository.save(state)
        var resolverSawBestFavorablePrice: Double? = null
        var resolverSawLatestPrice: Double? = null
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService =
                    fakeService(
                        FuturesLiveExecutionService.PositionSnapshot(
                            symbol = "ETH-PERP-INTX",
                            positionAmt = -0.5408,
                            entryPrice = 1849.89,
                            unrealizedPnl = (1849.89 - 1846.20) * 0.5408,
                            leverage = 5,
                            markPrice = 1844.40,
                        ),
                    ),
                latestPriceProvider = { 1850.62 },
                policyStopResolver = { syncedState, _, latestPrice ->
                    resolverSawBestFavorablePrice = syncedState.bestFavorablePrice
                    resolverSawLatestPrice = latestPrice
                    null
                },
                decisionLogger = {},
            )

        runner.run(config = PositionGuardianConfig(enabled = true), now = now)

        assertThat(resolverSawLatestPrice).isEqualTo(1844.40)
        assertThat(resolverSawBestFavorablePrice).isEqualTo(1844.40)
        assertThat(repository.load(state.trackId, state.symbol)?.bestFavorablePrice).isEqualTo(1844.40)
    }

    @Test
    fun `runner evaluates against synchronized lifecycle stop instead of stale handoff stop`() {
        val repository = LocalPositionGuardianStateRepository()
        val state =
            baseState(
                side = "LONG",
                currentStopPrice = 1814.86,
            )
        repository.save(state)
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService =
                    fakeService(
                        FuturesLiveExecutionService.PositionSnapshot(
                            symbol = "ETHEUR",
                            positionAmt = 0.1052,
                            entryPrice = 1828.58,
                            unrealizedPnl = 0.52,
                            leverage = 3,
                        ),
                    ),
                policyStopResolver = { syncedState, _, _ -> syncedState.currentStopPrice },
                stateSynchronizer = { staleState ->
                    staleState.copy(
                        currentStopPrice = 1833.00,
                        lastSubmittedStopPrice = 1833.00,
                    )
                },
                decisionLogger = {},
            )

        val result = runner.run(config = PositionGuardianConfig(enabled = true), now = now)

        assertThat(result.decisions.single().action).isEqualTo(PositionGuardianAction.NOOP_STOP_ALREADY_ADEQUATE)
        assertThat(repository.load(state.trackId, state.symbol)?.currentStopPrice).isEqualTo(1833.00)
    }

    @Test
    fun `runner skips work when disabled`() {
        val repository = LocalPositionGuardianStateRepository()
        repository.save(baseState())
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = fakeService(basePosition()),
                policyStopResolver = { _, _, _ -> 1882.24 },
                decisionLogger = {},
            )

        val result = runner.run(config = PositionGuardianConfig(enabled = false), now = now)

        assertThat(result.evaluatedCount).isEqualTo(0)
        assertThat(result.decisions).isEmpty()
        assertThat(repository.loadActive()).hasSize(1)
    }

    @Test
    fun `runner submits stop update in enforce mode and persists submitted stop`() {
        val repository = LocalPositionGuardianStateRepository()
        val state = baseState(currentStopPrice = 1903.22)
        repository.save(state)
        val service = CapturingFuturesLiveExecutionService(basePosition(), stopUpdateSuccess = true)
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = service,
                policyStopResolver = { _, _, _ -> 1882.24 },
                latestPriceProvider = { 1888.88 },
                stopSubmitter = PositionGuardianStopSubmitter(service)::submit,
                decisionLogger = {},
            )

        val result =
            runner.run(
                config =
                    PositionGuardianConfig(
                        enabled = true,
                        mode = PositionGuardianMode.ENFORCE,
                    ),
                now = now,
            )

        val updatedState = repository.load(state.trackId, state.symbol)
        assertThat(result.decisions.single().action).isEqualTo(PositionGuardianAction.WOULD_IMPROVE_STOP)
        assertThat(service.lastRequest?.executionIntent).isEqualTo(FuturesExecutionIntent.TRAIL_UPDATE)
        assertThat(service.lastRequest?.latestPrice).isEqualTo(1888.88)
        assertThat(service.lastRequest?.stopTriggerPrice).isEqualTo(1882.24)
        assertThat(updatedState?.currentStopPrice).isEqualTo(1882.24)
        assertThat(updatedState?.lastSubmittedStopPrice).isEqualTo(1882.24)
        assertThat(updatedState?.updateCount).isEqualTo(1)
        assertThat(updatedState?.status).isEqualTo(PositionGuardianStatus.ACTIVE)
        assertThat(updatedState?.errorCooldownUntil).isNull()
    }

    @Test
    fun `runner submits short stop update from persisted side when snapshot amount sign disagrees`() {
        val repository = LocalPositionGuardianStateRepository()
        val state = baseState(side = "SHORT", currentStopPrice = 1903.22)
        repository.save(state)
        val service =
            CapturingFuturesLiveExecutionService(
                FuturesLiveExecutionService.PositionSnapshot(
                    symbol = "ETHEUR",
                    positionAmt = 0.1052,
                    entryPrice = 1886.88,
                    unrealizedPnl = 0.41,
                    leverage = 3,
                    markPrice = 1880.58,
                ),
                stopUpdateSuccess = true,
            )
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = service,
                policyStopResolver = { _, _, _ -> 1882.24 },
                stopSubmitter = PositionGuardianStopSubmitter(service)::submit,
                decisionLogger = {},
            )

        runner.run(
            config =
                PositionGuardianConfig(
                    enabled = true,
                    mode = PositionGuardianMode.ENFORCE,
                ),
            now = now,
        )

        assertThat(service.lastRequest?.signal).isEqualTo(com.banjii.bot.model.TradeSignal.WOULD_BUY)
        assertThat(service.lastRequest?.latestPrice).isEqualTo(1880.58)
    }

    @Test
    fun `runner enters cooldown when enforced stop update fails`() {
        val repository = LocalPositionGuardianStateRepository()
        val state = baseState(currentStopPrice = 1903.22)
        repository.save(state)
        val service = CapturingFuturesLiveExecutionService(basePosition(), stopUpdateSuccess = false)
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = service,
                policyStopResolver = { _, _, _ -> 1882.24 },
                stopSubmitter = PositionGuardianStopSubmitter(service)::submit,
                decisionLogger = {},
            )

        runner.run(
            config =
                PositionGuardianConfig(
                    enabled = true,
                    mode = PositionGuardianMode.ENFORCE,
                    errorCooldownSeconds = 90,
                ),
            now = now,
        )

        val updatedState = repository.load(state.trackId, state.symbol)
        assertThat(updatedState?.currentStopPrice).isEqualTo(1903.22)
        assertThat(updatedState?.lastSubmittedStopPrice).isEqualTo(1903.22)
        assertThat(updatedState?.updateCount).isZero()
        assertThat(updatedState?.status).isEqualTo(PositionGuardianStatus.ERROR_COOLDOWN)
        assertThat(updatedState?.errorCooldownUntil).isEqualTo(now.plusSeconds(90))
    }

    @Test
    fun `runner reevaluates expired cooldown state and restores active status`() {
        val repository = LocalPositionGuardianStateRepository()
        val state =
            baseState(currentStopPrice = 1903.22)
                .copy(
                    status = PositionGuardianStatus.ERROR_COOLDOWN,
                    errorCooldownUntil = now.minusSeconds(1),
                )
        repository.save(state)
        val service = CapturingFuturesLiveExecutionService(basePosition(), stopUpdateSuccess = true)
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = service,
                policyStopResolver = { _, _, _ -> null },
                decisionLogger = {},
            )

        val result =
            runner.run(
                config =
                    PositionGuardianConfig(
                        enabled = true,
                        mode = PositionGuardianMode.ENFORCE,
                    ),
                now = now,
            )

        val updatedState = repository.load(state.trackId, state.symbol)
        assertThat(result.evaluatedCount).isEqualTo(1)
        assertThat(result.decisions.single().action).isEqualTo(PositionGuardianAction.NOOP_NO_POLICY_STOP)
        assertThat(updatedState?.status).isEqualTo(PositionGuardianStatus.ACTIVE)
        assertThat(updatedState?.errorCooldownUntil).isNull()
    }

    @Test
    fun `stop submitter resolves execution service from guardian state`() {
        val ethService = CapturingFuturesLiveExecutionService(basePosition(), stopUpdateSuccess = true)
        val solService =
            CapturingFuturesLiveExecutionService(
                FuturesLiveExecutionService.PositionSnapshot(
                    symbol = "SOLEUR",
                    positionAmt = 6.67,
                    entryPrice = 74.63,
                    unrealizedPnl = 0.0,
                    leverage = 3,
                ),
                stopUpdateSuccess = true,
            )
        val submitter =
            PositionGuardianStopSubmitter { state ->
                if (state.symbol == "SOLEUR") solService else ethService
            }
        val state = baseState(symbol = "SOLEUR", side = "LONG", currentStopPrice = 75.006304)
        val decision =
            PositionGuardianDecision(
                guardianId = state.guardianId,
                trackId = state.trackId,
                symbol = state.symbol,
                action = PositionGuardianAction.WOULD_IMPROVE_STOP,
                mode = PositionGuardianMode.ENFORCE,
                currentStopPrice = 75.006304,
                recommendedStopPrice = 75.052166,
                improvementPercent = 0.0611,
                reason = "recommended stop improves protection",
                wouldSubmit = true,
            )

        val submitted =
            submitter.submit(
                state = state,
                position = solService.fetchAccountSnapshot().positions.single(),
                accountSnapshot = solService.fetchAccountSnapshot(),
                decision = decision,
                marketLatestPrice = 75.278,
            )

        assertThat(submitted).isEqualTo(PositionGuardianStopSubmissionResult.Submitted)
        assertThat(solService.lastRequest?.symbol).isEqualTo("SOLEUR")
        assertThat(solService.lastRequest?.stopTriggerPrice).isEqualTo(75.052166)
        assertThat(ethService.lastRequest).isNull()
    }

    @Test
    fun `stop submitter refuses to submit when fresh price is missing`() {
        val service = CapturingFuturesLiveExecutionService(basePosition(), stopUpdateSuccess = true)
        val submitter = PositionGuardianStopSubmitter(service)
        val state = baseState()
        val decision =
            PositionGuardianDecision(
                guardianId = state.guardianId,
                trackId = state.trackId,
                symbol = state.symbol,
                action = PositionGuardianAction.WOULD_IMPROVE_STOP,
                mode = PositionGuardianMode.ENFORCE,
                currentStopPrice = 1903.22,
                recommendedStopPrice = 1882.24,
                improvementPercent = 1.16,
                reason = "recommended stop improves protection",
                wouldSubmit = true,
            )

        val submitted =
            submitter.submit(
                state = state,
                position = service.fetchAccountSnapshot().positions.single(),
                accountSnapshot = service.fetchAccountSnapshot(),
                decision = decision,
                marketLatestPrice = null,
            )

        assertThat(submitted).isEqualTo(PositionGuardianStopSubmissionResult.NotAttempted)
        assertThat(service.lastRequest).isNull()
    }

    /**
     * A refusal is the guardian working, not failing.
     *
     * `submitFailed` was `wouldSubmit && !stopSubmitted`, so a refusal returning false would send the
     * guardian into an error cooldown — disabling it for correctly declining to weaken a stop, which
     * is worse than the bug the refusal exists to prevent.
     */
    @Test
    fun `a refused stop update adopts the venue price and does not trigger a cooldown`() {
        val repository = LocalPositionGuardianStateRepository()
        val state = baseState(currentStopPrice = 1903.22)
        repository.save(state)
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = fakeService(basePosition()),
                policyStopResolver = { _, _, _ -> 1890.0 },
                stopSubmitter = { _, _, _, _, _ ->
                    PositionGuardianStopSubmissionResult.RefusedVenueStopBetter(1880.93)
                },
                decisionLogger = {},
            )

        runner.run(
            config = PositionGuardianConfig(enabled = true, mode = PositionGuardianMode.ENFORCE),
            now = now,
        )

        val updated = repository.load(state.trackId, state.symbol)
        assertThat(updated?.status).isEqualTo(PositionGuardianStatus.ACTIVE)
        assertThat(updated?.errorCooldownUntil).isNull()
        // Adopted, so the stale belief that caused the refusal is gone and it is not retaken forever.
        assertThat(updated?.currentStopPrice).isEqualTo(1880.93)
        assertThat(updated?.lastSubmittedStopPrice).isEqualTo(1880.93)
        assertThat(updated?.updateCount).describedAs("nothing was submitted").isZero()
    }

    @Test
    fun `a failed stop update still triggers a cooldown`() {
        val repository = LocalPositionGuardianStateRepository()
        val state = baseState(currentStopPrice = 1903.22)
        repository.save(state)
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = fakeService(basePosition()),
                policyStopResolver = { _, _, _ -> 1890.0 },
                stopSubmitter = { _, _, _, _, _ -> PositionGuardianStopSubmissionResult.Failed },
                decisionLogger = {},
            )

        runner.run(
            config = PositionGuardianConfig(enabled = true, mode = PositionGuardianMode.ENFORCE),
            now = now,
        )

        val updated = repository.load(state.trackId, state.symbol)
        assertThat(updated?.status).isEqualTo(PositionGuardianStatus.ERROR_COOLDOWN)
        assertThat(updated?.errorCooldownUntil).isNotNull()
        assertThat(updated?.currentStopPrice).describedAs("belief unchanged").isEqualTo(1903.22)
    }

    /**
     * The guardian is the only component that ever knows a position's peak, and it forgets on the
     * next trade. This is the one moment the record can be taken.
     */
    @Test
    fun `a position going flat is recorded once, with its peak and final stop`() {
        val repository = LocalPositionGuardianStateRepository()
        repository.save(baseState(currentStopPrice = 1885.37).copy(bestFavorablePrice = 1870.0, updateCount = 3))
        val recorded = mutableListOf<PositionOutcome>()
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = fakeService(),
                policyStopResolver = { _, _, _ -> null },
                positionOutcomeRecorder = recorded::add,
                decisionLogger = {},
            )

        runner.run(config = PositionGuardianConfig(enabled = true), now = now)

        val outcome = recorded.single()
        assertThat(outcome.outcomeId).isEqualTo("guardian-1")
        assertThat(outcome.symbol).isEqualTo("ETHEUR")
        assertThat(outcome.side).isEqualTo("SHORT")
        assertThat(outcome.entryPrice).isEqualTo(1886.88)
        assertThat(outcome.bestFavorablePrice).isEqualTo(1870.0)
        assertThat(outcome.finalStopPrice).isEqualTo(1885.37)
        assertThat(outcome.stopUpdateCount).isEqualTo(3)
        assertThat(outcome.closedAt).isEqualTo(now.toString())
    }

    @Test
    fun `a position still open records nothing`() {
        val repository = LocalPositionGuardianStateRepository()
        repository.save(baseState(currentStopPrice = 1885.37))
        val recorded = mutableListOf<PositionOutcome>()
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = fakeService(basePosition()),
                policyStopResolver = { _, _, _ -> 1882.24 },
                positionOutcomeRecorder = recorded::add,
                decisionLogger = {},
            )

        runner.run(config = PositionGuardianConfig(enabled = true), now = now)

        assertThat(recorded).isEmpty()
    }

    /** Measurement attached to the path that protects live money must never be able to break it. */
    @Test
    fun `a recorder that throws does not stop the guardian marking the position flat`() {
        val repository = LocalPositionGuardianStateRepository()
        val state = baseState()
        repository.save(state)
        val runner =
            PositionGuardianRunner(
                stateRepository = repository,
                futuresLiveExecutionService = fakeService(),
                policyStopResolver = { _, _, _ -> 1882.24 },
                positionOutcomeRecorder = { error("dynamo unavailable") },
                decisionLogger = {},
            )

        val result = runner.run(config = PositionGuardianConfig(enabled = true), now = now)

        assertThat(result.decisions.single().action).isEqualTo(PositionGuardianAction.NOOP_FLAT)
        assertThat(repository.load(state.trackId, state.symbol)?.status).isEqualTo(PositionGuardianStatus.FLAT)
    }

    private fun baseState(
        symbol: String = "ETHEUR",
        side: String = "SHORT",
        currentStopPrice: Double? = 1903.22,
    ) = PositionGuardianState(
        guardianId = "guardian-1",
        trackId = "$symbol#FUTURES_LIVE",
        symbol = symbol,
        side = side,
        entryPrice = 1886.88,
        quantity = 0.1052,
        openedAt = Instant.parse("2026-07-16T14:08:33Z"),
        sourceOrderId = "order-1",
        currentStopPrice = currentStopPrice,
        lastSubmittedStopPrice = currentStopPrice,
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

    private fun fakeService(vararg positions: FuturesLiveExecutionService.PositionSnapshot) =
        object : FuturesLiveExecutionService {
            override fun fetchAccountSnapshot() =
                FuturesLiveExecutionService.AccountSnapshot(
                    totalWalletBalance = 395.61,
                    availableBalance = 350.0,
                    positions = positions.toList(),
                )

            override fun applySignal(request: FuturesLiveExecutionService.Request): PaperTradeResult {
                error("position guardian runner must not submit futures signals")
            }
        }

    private class CapturingFuturesLiveExecutionService(
        private val position: FuturesLiveExecutionService.PositionSnapshot,
        private val stopUpdateSuccess: Boolean,
    ) : FuturesLiveExecutionService {
        var lastRequest: FuturesLiveExecutionService.Request? = null

        override fun fetchAccountSnapshot(): FuturesLiveExecutionService.AccountSnapshot =
            FuturesLiveExecutionService.AccountSnapshot(
                totalWalletBalance = 395.61,
                availableBalance = 350.0,
                positions = listOf(position),
            )

        override fun applySignal(request: FuturesLiveExecutionService.Request): PaperTradeResult {
            lastRequest = request
            return PaperTradeResult(
                portfolio = request.portfolio,
                futuresProtectiveStopUpdated = stopUpdateSuccess,
            )
        }
    }
}
