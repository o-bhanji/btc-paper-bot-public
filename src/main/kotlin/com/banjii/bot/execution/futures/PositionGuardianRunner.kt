package com.banjii.bot.execution.futures

import com.banjii.bot.config.PositionGuardianConfig
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.PositionOutcome
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.persistence.PositionGuardianStateRepository
import com.banjii.bot.persistence.PositionGuardianStatus
import java.time.Duration
import java.time.Instant

/**
 * What came of an attempt to replace a protective stop.
 *
 * Deliberately not a `Boolean`. The runner treats "wanted to submit and did not" as a failure and
 * puts the guardian into an error cooldown — correct for a venue rejection, badly wrong for a
 * refusal, which is the guardian working exactly as intended. Collapsing the two would disable the
 * guardian for a cooldown every time it correctly declined to weaken a stop.
 */
sealed interface PositionGuardianStopSubmissionResult {
    /** The stop was replaced. */
    data object Submitted : PositionGuardianStopSubmissionResult

    /** Nothing was attempted: not in enforce mode, or no recommendation to act on. */
    data object NotAttempted : PositionGuardianStopSubmissionResult

    /**
     * The venue already held a better stop than the one about to replace it, so it was left alone.
     *
     * [venueStopPrice] is adopted into guardian state. Refusing without adopting would leave the
     * stale belief that caused the refusal, and the same decision would repeat every minute forever.
     */
    data class RefusedVenueStopBetter(val venueStopPrice: Double) : PositionGuardianStopSubmissionResult

    /** The submission was attempted and failed. */
    data object Failed : PositionGuardianStopSubmissionResult
}

typealias PositionGuardianStopSubmission =
    (
        PositionGuardianState,
        FuturesLiveExecutionService.PositionSnapshot,
        FuturesLiveExecutionService.AccountSnapshot,
        PositionGuardianDecision,
        Double?,
    ) -> PositionGuardianStopSubmissionResult

typealias PositionGuardianFlatPositionBackfill =
    (
        PositionGuardianState,
        Instant,
    ) -> Boolean

private data class GuardianPriceContext(
    val marketLatestPrice: Double?,
    val markPrice: Double?,
    val guardianLatestPrice: Double?,
    val bestFavorablePrice: Double?,
)

class PositionGuardianRunner(
    private val stateRepository: PositionGuardianStateRepository,
    private val futuresLiveExecutionService: FuturesLiveExecutionService,
    private val guardianService: PositionGuardianService = PositionGuardianService(),
    private val policyStopResolver: (PositionGuardianState, FuturesLiveExecutionService.PositionSnapshot?, Double?) -> Double? =
        { _, _, _ -> null },
    private val stateSynchronizer: (PositionGuardianState) -> PositionGuardianState = { it },
    private val latestPriceProvider: (PositionGuardianState) -> Double? = { null },
    private val stopSubmitter: PositionGuardianStopSubmission =
        { _, _, _, _, _ -> PositionGuardianStopSubmissionResult.NotAttempted },
    private val flatPositionBackfill: PositionGuardianFlatPositionBackfill = { _, _ -> false },
    /**
     * Keeps what the guardian learned about a position, at the one moment it still knows it.
     *
     * The peak price is tracked tick by tick and then lost: guardian state holds one row per track
     * and symbol, overwritten by the next trade. So "how much of a favourable move do we give back?"
     * — the question behind whether to trail stops on the archetype doing most of the trading — has
     * no stored answer. This is where it gets one, and it changes no trading behaviour.
     */
    private val positionOutcomeRecorder: (PositionOutcome) -> Unit = { },
    private val decisionLogger: (PositionGuardianDecision) -> Unit = ::logDecision,
) {
    data class RunResult(
        val evaluatedCount: Int,
        val decisions: List<PositionGuardianDecision>,
    )

    fun run(
        config: PositionGuardianConfig,
        now: Instant = Instant.now(),
        guardianId: String? = null,
    ): RunResult {
        if (!config.enabled) {
            BotLogger.info("POSITION_GUARDIAN runner skipped: enabled=false")
            return RunResult(evaluatedCount = 0, decisions = emptyList())
        }

        val activeStates =
            stateRepository
                .loadActive()
                .filter { guardianId == null || it.guardianId == guardianId }
        if (activeStates.isEmpty()) {
            BotLogger.info("POSITION_GUARDIAN runner found no active states: guardianId=${guardianId ?: "all"}")
            return RunResult(evaluatedCount = 0, decisions = emptyList())
        }

        val snapshot = futuresLiveExecutionService.fetchAccountSnapshot()
        val decisions =
            activeStates.map { state ->
                evaluateState(
                    state = state,
                    snapshot = snapshot,
                    config = config,
                    now = now,
                )
            }

        return RunResult(
            evaluatedCount = decisions.size,
            decisions = decisions,
        )
    }

    private fun evaluateState(
        state: PositionGuardianState,
        snapshot: FuturesLiveExecutionService.AccountSnapshot,
        config: PositionGuardianConfig,
        now: Instant,
    ): PositionGuardianDecision {
        val syncedState = stateSynchronizer(state)
        val position = snapshot.positions.firstOrNull { symbolsMatch(it.symbol, syncedState.symbol) }
        val priceContext = guardianPriceContext(syncedState, position)
        val policyState =
            syncedState.copy(
                bestFavorablePrice = priceContext.bestFavorablePrice,
            )
        logEvaluationContext(
            state = policyState,
            priceContext = priceContext,
        )
        val event =
            PositionGuardianEvent(
                guardianId = policyState.guardianId,
                trackId = policyState.trackId,
                symbol = policyState.symbol,
                triggeredAt = now,
            )
        val decision =
            guardianService.evaluate(
                PositionGuardianService.EvaluateRequest(
                    event = event,
                    state = policyState,
                    position = position,
                    policyRecommendedStopPrice = policyStopResolver(policyState, position, priceContext.guardianLatestPrice),
                    config = config,
                    now = now,
                ),
            )

        decisionLogger(decision)
        val submission =
            if (decision.wouldSubmit && position != null) {
                stopSubmitter(policyState, position, snapshot, decision, priceContext.guardianLatestPrice)
            } else {
                PositionGuardianStopSubmissionResult.NotAttempted
            }
        val flatBackfilled =
            if (decision.action == PositionGuardianAction.NOOP_FLAT) {
                // Record before the backfill and before the state is written back: this tick is the
                // last one holding the peak and the stop that were true while the position existed.
                recordOutcome(policyState, priceContext, now)
                flatPositionBackfill(policyState, now)
            } else {
                false
            }
        persistPostCheckState(
            state = policyState,
            decision = decision,
            submission = submission,
            flatBackfilled = flatBackfilled,
            priceContext = priceContext,
            errorCooldownSeconds = config.errorCooldownSeconds,
            now = now,
        )
        return decision
    }

    /**
     * Writes the closed position's record, and never lets doing so disturb the guardian.
     *
     * This is measurement attached to the path that protects live money. A failure here must cost a
     * row in a report, never a tick of the guardian, so everything is swallowed — the same rule the
     * equity snapshot follows.
     */
    private fun recordOutcome(
        state: PositionGuardianState,
        priceContext: GuardianPriceContext,
        now: Instant,
    ) {
        runCatching {
            positionOutcomeRecorder(
                PositionOutcome(
                    outcomeId = state.guardianId,
                    trackId = state.trackId,
                    symbol = state.symbol,
                    side = state.side,
                    entryPrice = state.entryPrice,
                    quantity = state.quantity,
                    bestFavorablePrice = state.bestFavorablePrice ?: priceContext.bestFavorablePrice,
                    finalStopPrice = state.currentStopPrice ?: state.lastSubmittedStopPrice,
                    lastObservedPrice = priceContext.markPrice ?: priceContext.marketLatestPrice,
                    stopUpdateCount = state.updateCount,
                    openedAt = state.openedAt.toString(),
                    closedAt = now.toString(),
                ),
            )
        }.onFailure {
            BotLogger.error(
                "POSITION_GUARDIAN outcome not recorded: guardianId=${state.guardianId} (${it.message}). " +
                    "The position closed normally; only the giveback measurement is short one row.",
            )
        }
    }

    private fun persistPostCheckState(
        state: PositionGuardianState,
        decision: PositionGuardianDecision,
        submission: PositionGuardianStopSubmissionResult,
        flatBackfilled: Boolean,
        priceContext: GuardianPriceContext,
        errorCooldownSeconds: Long,
        now: Instant,
    ) {
        val nextStatus =
            when (decision.action) {
                PositionGuardianAction.NOOP_FLAT -> PositionGuardianStatus.FLAT
                PositionGuardianAction.NOOP_ERROR_COOLDOWN -> PositionGuardianStatus.ERROR_COOLDOWN
                else -> PositionGuardianStatus.ACTIVE
            }
        val stopSubmitted = submission is PositionGuardianStopSubmissionResult.Submitted
        val refusedStop = submission as? PositionGuardianStopSubmissionResult.RefusedVenueStopBetter
        // Preserves the original rule — "wanted to submit and did not" is a failure, including
        // causes like a missing fresh price — and carves out exactly one exception. A refusal is the
        // guardian working, not failing; counting it would put the guardian into an error cooldown
        // for correctly declining to weaken a stop.
        val submitFailed = decision.wouldSubmit && !stopSubmitted && refusedStop == null
        val cooldownExpired =
            state.status == PositionGuardianStatus.ERROR_COOLDOWN &&
                state.errorCooldownUntil?.isAfter(now) != true
        stateRepository.save(
            state.copy(
                status =
                    when {
                        submitFailed -> PositionGuardianStatus.ERROR_COOLDOWN
                        stopSubmitted -> PositionGuardianStatus.ACTIVE
                        cooldownExpired -> PositionGuardianStatus.ACTIVE
                        else -> nextStatus
                    },
                // On a refusal the venue's stop is adopted, so the stale belief that caused the
                // refusal is replaced and the same decision is not retaken every minute.
                currentStopPrice =
                    decision.recommendedStopPrice.takeIf { stopSubmitted }
                        ?: refusedStop?.venueStopPrice
                        ?: state.currentStopPrice,
                lastSubmittedStopPrice =
                    decision.recommendedStopPrice.takeIf { stopSubmitted }
                        ?: refusedStop?.venueStopPrice
                        ?: state.lastSubmittedStopPrice,
                bestFavorablePrice =
                    bestFavorablePrice(
                        state = state,
                        marketLatestPrice = priceContext.marketLatestPrice,
                        markPrice = priceContext.markPrice,
                    ),
                updateCount = if (stopSubmitted) state.updateCount + 1 else state.updateCount,
                errorCooldownUntil =
                    when {
                        submitFailed -> now.plus(Duration.ofSeconds(errorCooldownSeconds))
                        stopSubmitted -> null
                        cooldownExpired -> null
                        else -> state.errorCooldownUntil
                    },
                lastCheckedAt = now,
                updatedAt = now,
            ),
        )
        if (flatBackfilled) {
            BotLogger.info(
                "POSITION_GUARDIAN flat close backfilled: guardianId=${state.guardianId}, " +
                    "track=${state.trackId}, symbol=${state.symbol}",
            )
        }
    }

    private fun symbolsMatch(
        positionSymbol: String,
        stateSymbol: String,
    ): Boolean =
        positionSymbol.equals(stateSymbol, ignoreCase = true) ||
            normalizeSymbol(positionSymbol) == normalizeSymbol(stateSymbol)

    private fun normalizeSymbol(symbol: String): String =
        symbol
            .uppercase()
            .replace("-", "")
            .replace("_", "")
            .removeSuffix("PERPINTX")
            .removeSuffix("PERP")
            .removeSuffix("USDC")
            .removeSuffix("USD")
            .removeSuffix("EUR")

    private fun guardianPriceContext(
        state: PositionGuardianState,
        position: FuturesLiveExecutionService.PositionSnapshot?,
    ): GuardianPriceContext {
        val marketLatestPrice =
            latestPriceProvider(state)
                ?.takeIf { it.isFinite() && it > 0.0 }
        val markPrice = position?.markPrice.validPrice()
        return GuardianPriceContext(
            marketLatestPrice = marketLatestPrice,
            markPrice = markPrice,
            guardianLatestPrice = markPrice ?: marketLatestPrice,
            bestFavorablePrice =
                bestFavorablePrice(
                    state = state,
                    marketLatestPrice = marketLatestPrice,
                    markPrice = markPrice,
                ),
        )
    }
}

private fun bestFavorablePrice(
    state: PositionGuardianState,
    marketLatestPrice: Double? = null,
    markPrice: Double? = null,
): Double? {
    val candidates =
        listOfNotNull(state.bestFavorablePrice, marketLatestPrice, markPrice)
            .filter { it.isFinite() && it > 0.0 }
    if (candidates.isEmpty()) return state.bestFavorablePrice
    return when {
        state.side.equals("LONG", ignoreCase = true) -> candidates.maxOrNull()
        state.side.equals("SHORT", ignoreCase = true) -> candidates.minOrNull()
        else -> state.bestFavorablePrice ?: markPrice ?: marketLatestPrice
    }
}

private fun Double?.validPrice(): Double? = this?.takeIf { it.isFinite() && it > 0.0 }

private fun logEvaluationContext(
    state: PositionGuardianState,
    priceContext: GuardianPriceContext,
) {
    BotLogger.info(
        "POSITION_GUARDIAN context: guardianId=${state.guardianId}, track=${state.trackId}, " +
            "symbol=${state.symbol}, side=${state.side}, entry=${state.entryPrice}, " +
            "marketLatest=${priceContext.marketLatestPrice}, markPrice=${priceContext.markPrice}, " +
            "guardianLatest=${priceContext.guardianLatestPrice}, " +
            "bestFavorable=${state.bestFavorablePrice}, currentStop=${state.currentStopPrice}, " +
            "lastSubmittedStop=${state.lastSubmittedStopPrice}",
    )
}

private fun logDecision(decision: PositionGuardianDecision) {
    BotLogger.info(
        "POSITION_GUARDIAN decision: guardianId=${decision.guardianId}, track=${decision.trackId}, " +
            "symbol=${decision.symbol}, mode=${decision.mode}, action=${decision.action}, " +
            "currentStop=${decision.currentStopPrice}, recommendedStop=${decision.recommendedStopPrice}, " +
            "improvementPct=${decision.improvementPercent}, wouldSubmit=${decision.wouldSubmit}, " +
            "reason=${decision.reason}",
    )
}
