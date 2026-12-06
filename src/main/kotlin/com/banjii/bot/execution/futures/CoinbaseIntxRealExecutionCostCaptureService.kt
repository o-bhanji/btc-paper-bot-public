package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseOrderExecutionClient
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.FuturesExecutionIntent
import com.banjii.bot.model.OrderIntent
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.RealExecutionCostRecord
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.RealExecutionCostRepository
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant

internal class CoinbaseIntxRealExecutionCostCaptureService(
    private val enabled: Boolean,
    private val orderExecutionClient: CoinbaseOrderExecutionClient?,
    private val orderIntentRepository: OrderIntentRepository?,
    private val realExecutionCostRepository: RealExecutionCostRepository?,
) {
    enum class CaptureOutcome {
        CAPTURED,
        DEFERRED,
        SKIPPED,
    }

    fun capture(
        intent: OrderIntent,
        executionIntent: FuturesExecutionIntent,
        orderId: String?,
        emitLogs: Boolean = true,
    ): CaptureOutcome {
        if (!enabled || orderId.isNullOrBlank()) return CaptureOutcome.SKIPPED
        val executionClient = orderExecutionClient ?: return CaptureOutcome.SKIPPED
        val costRepository = realExecutionCostRepository ?: return CaptureOutcome.SKIPPED
        val orderStatus =
            runCatching { executionClient.getHistoricalOrder(orderId) }
                .getOrElse { error ->
                    if (emitLogs) {
                        BotLogger.error(
                            "FUTURES_LIVE(COINBASE_PERP_INTX) real-cost capture failed: order lookup exception " +
                                "orderId=$orderId, error=${error.message ?: "unknown"}",
                        )
                    }
                    return CaptureOutcome.SKIPPED
                }
        if (!orderStatus.success) {
            if (emitLogs) {
                BotLogger.info(
                    "FUTURES_LIVE(COINBASE_PERP_INTX) real-cost capture skipped: order lookup unsuccessful " +
                        "orderId=$orderId, status=${orderStatus.status ?: "unknown"}",
                )
            }
            return CaptureOutcome.SKIPPED
        }
        if (costRepository.findByOrderId(orderId) != null) {
            return CaptureOutcome.SKIPPED
        }
        val filledSize = orderStatus.filledSize?.toDoubleOrNull() ?: 0.0
        val averageFillPrice = orderStatus.averageFilledPrice?.toDoubleOrNull() ?: 0.0
        if (filledSize <= 0.0 || averageFillPrice <= 0.0) {
            if (emitLogs && orderStatus.status == "OPEN") {
                BotLogger.info(
                    "FUTURES_LIVE(COINBASE_PERP_INTX) real-cost capture deferred: order not filled yet " +
                        "orderId=$orderId, status=${orderStatus.status ?: "unknown"}",
                )
            }
            return CaptureOutcome.DEFERRED
        }
        val feeAmount = orderStatus.totalFees?.toDoubleOrNull() ?: 0.0
        val slippageBps = calculateSlippageBps(referencePrice = intent.estimatedPrice, averageFillPrice = averageFillPrice)
        val effectiveFeePercent =
            calculateEffectiveFeePercent(
                feeAmount = feeAmount,
                averageFillPrice = averageFillPrice,
                filledQuantity = filledSize,
            )
        val allInCostPercent = effectiveFeePercent + slippageBps / BPS_BASE
        val record =
            RealExecutionCostRecord(
                recordId =
                    deterministicRecordId(
                        fingerprint =
                            listOf(
                                orderId,
                                executionIntent.name,
                                intent.side.name,
                                "%.8f".format(filledSize),
                                "%.8f".format(averageFillPrice),
                                "%.8f".format(feeAmount),
                            ).joinToString("|"),
                    ),
                intentId = intent.intentId,
                orderId = orderId,
                symbol = intent.symbol,
                executionMode = intent.executionMode,
                lifecycleStage = executionIntent.name,
                side = intent.side,
                referencePrice = intent.estimatedPrice,
                averageFillPrice = averageFillPrice,
                filledQuantity = filledSize,
                feeAmount = feeAmount,
                feeCurrency = orderStatus.feeCurrency,
                slippageBps = slippageBps,
                effectiveFeePercent = effectiveFeePercent,
                allInCostPercent = allInCostPercent,
                capturedAt = Instant.now().toString(),
                sourceDecisionTimestamp = intent.sourceDecisionTimestamp,
            )
        runCatching { costRepository.save(record) }
            .onFailure { error ->
                if (emitLogs) {
                    BotLogger.error(
                        "FUTURES_LIVE(COINBASE_PERP_INTX) real-cost capture persist failed: " +
                            "orderId=$orderId, error=${error.message ?: "unknown"}",
                    )
                }
                return CaptureOutcome.SKIPPED
            }
        val feeLabel = orderStatus.feeCurrency?.let { " $it" }.orEmpty()
        if (emitLogs) {
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX) real-cost captured: orderId=$orderId, " +
                    "stage=${executionIntent.name}, qty=${"%.8f".format(filledSize)}, " +
                    "fill=${"%.2f".format(averageFillPrice)}, fee=${"%.8f".format(feeAmount)}$feeLabel, " +
                    "slippageBps=${"%.2f".format(slippageBps)}, allInCostPct=${"%.4f".format(allInCostPercent)}",
            )
        }
        updateIntentStatusFromFill(
            intent = intent,
            orderId = orderId,
            filledSize = filledSize,
            averageFillPrice = averageFillPrice,
            emitLogs = emitLogs,
        )
        return CaptureOutcome.CAPTURED
    }

    private fun updateIntentStatusFromFill(
        intent: OrderIntent,
        orderId: String,
        filledSize: Double,
        averageFillPrice: Double,
        emitLogs: Boolean,
    ) {
        val repository = orderIntentRepository ?: return
        val existing = repository.findByIntentId(intent.intentId) ?: intent
        if (existing.status in TERMINAL_FILLED_STATUSES) return

        val targetStatus =
            if (filledSize + SIZE_EPSILON < existing.estimatedQuantityBtc) {
                OrderIntentStatus.PARTIALLY_FILLED
            } else {
                OrderIntentStatus.FILLED
            }
        val updated =
            existing.copy(
                status = targetStatus,
                statusReason =
                    "Filled via real-cost capture. orderId=$orderId, " +
                        "qty=${"%.8f".format(filledSize)}, avgPrice=${"%.2f".format(averageFillPrice)}",
                updatedAt = Instant.now().toString(),
            )
        runCatching { repository.save(updated) }
            .onFailure { error ->
                if (emitLogs) {
                    BotLogger.error(
                        "FUTURES_LIVE(COINBASE_PERP_INTX) intent status update failed after fill " +
                            "intentId=${intent.intentId}, orderId=$orderId, error=${error.message ?: "unknown"}",
                    )
                }
            }
    }

    private fun calculateSlippageBps(
        referencePrice: Double,
        averageFillPrice: Double,
    ): Double {
        if (referencePrice <= 0.0) return 0.0
        return ((averageFillPrice - referencePrice) / referencePrice) * BPS_BASE
    }

    private fun calculateEffectiveFeePercent(
        feeAmount: Double,
        averageFillPrice: Double,
        filledQuantity: Double,
    ): Double {
        val notional = averageFillPrice * filledQuantity
        if (notional <= 0.0) return 0.0
        return (feeAmount / notional) * PERCENT_BASE
    }

    private fun deterministicRecordId(fingerprint: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(fingerprint.toByteArray(StandardCharsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "rec-$hex"
    }

    private companion object {
        const val PERCENT_BASE = 100.0
        const val BPS_BASE = 10_000.0
        const val SIZE_EPSILON = 1e-12
        val TERMINAL_FILLED_STATUSES = setOf(OrderIntentStatus.FILLED, OrderIntentStatus.PARTIALLY_FILLED)
    }
}
