package com.banjii.bot.execution.futures

import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.RealExecutionCostRepository
import java.time.Instant
import java.time.temporal.ChronoUnit

internal class CoinbaseIntxRealCostCoordinator(
    private val enabled: Boolean,
    private val captureService: CoinbaseIntxRealExecutionCostCaptureService,
    private val orderIntentRepository: OrderIntentRepository?,
    private val realExecutionCostRepository: RealExecutionCostRepository?,
) {
    fun captureSubmittedOrder(
        intent: OrderIntent,
        executionIntent: FuturesExecutionIntent,
        orderId: String?,
    ) {
        captureService.capture(
            intent = intent,
            executionIntent = executionIntent,
            orderId = orderId,
        )
    }

    fun retryDeferredRealCostCapture(symbol: String) {
        if (!enabled) return
        val intentRepository = orderIntentRepository ?: return
        val costRepository = realExecutionCostRepository ?: return
        val recentSubmittedFuturesIntents = recentSubmittedFuturesIntents(intentRepository, symbol)
        if (recentSubmittedFuturesIntents.isEmpty()) return

        var checked = 0
        var captured = 0
        var deferred = 0
        var skippedExisting = 0

        recentSubmittedFuturesIntents.forEach { intent ->
            val orderId =
                intent.venueOrderId?.takeIf { it.isNotBlank() }
                    ?: extractOrderId(intent.statusReason)
                    ?: return@forEach
            if (costRepository.findByOrderId(orderId) != null) {
                skippedExisting++
                return@forEach
            }
            checked++
            when (
                captureService.capture(
                    intent = intent,
                    executionIntent = inferLifecycleStage(intent),
                    orderId = orderId,
                    emitLogs = false,
                )
            ) {
                CoinbaseIntxRealExecutionCostCaptureService.CaptureOutcome.CAPTURED -> captured++
                CoinbaseIntxRealExecutionCostCaptureService.CaptureOutcome.DEFERRED -> deferred++
                CoinbaseIntxRealExecutionCostCaptureService.CaptureOutcome.SKIPPED -> Unit
            }
        }
        if (checked == 0 && skippedExisting == 0) return
        BotLogger.info(
            "FUTURES_LIVE(COINBASE_PERP_INTX) real-cost retry summary: " +
                "checked=$checked, captured=$captured, deferred=$deferred, skippedExisting=$skippedExisting",
        )
    }

    private fun recentSubmittedFuturesIntents(
        intentRepository: OrderIntentRepository,
        symbol: String,
    ): List<OrderIntent> {
        val lookbackCutoff = Instant.now().minus(REAL_COST_CAPTURE_LOOKBACK_HOURS, ChronoUnit.HOURS)
        return intentRepository.findAll(symbol)
            .asSequence()
            .filter { it.executionMode == ExecutionMode.FUTURES_LIVE }
            // A passive entry never passes through SUBMITTED — it goes RESTING then FILLED — so
            // filtering on SUBMITTED alone made every resting fill invisible to this retry, and the
            // maker fee the experiment exists to measure would never have been recorded. Passive
            // fills are identified by carrying a venue order id.
            .filter { it.status == OrderIntentStatus.SUBMITTED || it.isResolvedPassiveFill() }
            .filter { runCatching { Instant.parse(it.createdAt) }.getOrNull()?.isAfter(lookbackCutoff) == true }
            .sortedByDescending { it.createdAt }
            .take(REAL_COST_CAPTURE_MAX_RETRY_PER_CYCLE)
            .toList()
    }

    /**
     * A resting entry that reached the book and then filled, wholly or in part. Recognised by the
     * venue order id, which only the passive path writes.
     */
    private fun OrderIntent.isResolvedPassiveFill(): Boolean =
        !venueOrderId.isNullOrBlank() &&
            (status == OrderIntentStatus.FILLED || status == OrderIntentStatus.PARTIALLY_FILLED)

    private fun inferLifecycleStage(intent: OrderIntent): FuturesExecutionIntent {
        return when {
            intent.strategyReason.contains("protective stop update", ignoreCase = true) -> FuturesExecutionIntent.STOP_UPDATE
            intent.strategyReason.contains("lifecycle close", ignoreCase = true) ||
                intent.riskReason.contains("lifecycle close", ignoreCase = true) -> FuturesExecutionIntent.LIFECYCLE_CLOSE
            else -> FuturesExecutionIntent.NORMAL_ENTRY
        }
    }

    private fun extractOrderId(statusReason: String): String? {
        return ORDER_ID_REGEX.find(statusReason)?.groupValues?.getOrNull(1)
    }

    private companion object {
        const val REAL_COST_CAPTURE_LOOKBACK_HOURS = 48L
        const val REAL_COST_CAPTURE_MAX_RETRY_PER_CYCLE = 50
        val ORDER_ID_REGEX = Regex("orderId=([a-zA-Z0-9\\-]+)")
    }
}
