package com.banjii.bot.execution.futures

import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.RealExecutionCostRepository
import java.time.Instant

class OrderIntentStatusBackfillService(
    private val orderIntentRepository: OrderIntentRepository,
    private val realExecutionCostRepository: RealExecutionCostRepository,
) {
    fun run(
        symbol: String,
        dryRun: Boolean,
    ): Report {
        val intents = orderIntentRepository.findAll(symbol)
        var updated = 0
        var skippedNoCost = 0
        var skippedTerminal = 0

        intents.forEach { intent ->
            if (intent.status in TERMINAL_FILLED_STATUSES) {
                skippedTerminal += 1
                return@forEach
            }
            val costRecord = realExecutionCostRepository.findByIntentId(intent.intentId)
            if (costRecord == null) {
                skippedNoCost += 1
                return@forEach
            }
            val targetStatus =
                if (costRecord.filledQuantity + SIZE_EPSILON < intent.estimatedQuantityBtc) {
                    OrderIntentStatus.PARTIALLY_FILLED
                } else {
                    OrderIntentStatus.FILLED
                }
            if (intent.status == targetStatus) {
                return@forEach
            }

            updated += 1
            if (!dryRun) {
                orderIntentRepository.save(
                    intent.copy(
                        status = targetStatus,
                        statusReason =
                            "Backfilled from real execution costs. " +
                                "orderId=${costRecord.orderId}, qty=${"%.8f".format(costRecord.filledQuantity)}, " +
                                "avgPrice=${"%.2f".format(costRecord.averageFillPrice)}",
                        updatedAt = Instant.now().toString(),
                    ),
                )
            }
        }

        return Report(
            scanned = intents.size,
            updated = updated,
            skippedNoCost = skippedNoCost,
            skippedTerminal = skippedTerminal,
            dryRun = dryRun,
        )
    }

    data class Report(
        val scanned: Int,
        val updated: Int,
        val skippedNoCost: Int,
        val skippedTerminal: Int,
        val dryRun: Boolean,
    )

    private companion object {
        const val SIZE_EPSILON = 1e-12
        val TERMINAL_FILLED_STATUSES = setOf(OrderIntentStatus.FILLED, OrderIntentStatus.PARTIALLY_FILLED)
    }
}
