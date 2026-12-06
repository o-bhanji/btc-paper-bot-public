package com.banjii.bot.risk

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.FuturesOverlayExitReason
import com.banjii.bot.model.MarketRegime
import java.time.Instant

object TradeFailureMemoryEvaluator {
    fun latest(records: List<DecisionRecord>): TradeFailureMemory? =
        records
            .asReversed()
            .firstNotNullOfOrNull(::classify)

    fun classify(record: DecisionRecord): TradeFailureMemory? {
        val exitRegime = MarketRegime.entries.firstOrNull { it.name == record.marketRegime }
        val closedAt = runCatching { Instant.parse(record.timestamp) }.getOrNull()
        val failureType =
            if (isFilledRegimeInvalidationClose(record) && exitRegime != null) {
                failureTypeFor(exitRegime)
            } else {
                null
            }

        return if (failureType != null && exitRegime != null && closedAt != null) {
            TradeFailureMemory(
                type = failureType,
                closedAt = closedAt,
                exitRegime = exitRegime,
                exitReason = record.futuresLifecycleExitReason.orEmpty(),
                sourceDecisionTimestamp = record.timestamp,
            )
        } else {
            null
        }
    }

    private fun isFilledRegimeInvalidationClose(record: DecisionRecord): Boolean =
        (record.futuresLifecycleCloseExecutedQty ?: 0.0) > 0.0 &&
            record.futuresLifecycleExitReason == FuturesOverlayExitReason.REGIME_INVALIDATION.name

    private fun failureTypeFor(exitRegime: MarketRegime): TradeFailureType? =
        when (exitRegime) {
            MarketRegime.TREND_DOWN -> TradeFailureType.FAILED_LONG_THESIS
            MarketRegime.TREND_UP -> TradeFailureType.FAILED_SHORT_THESIS
            else -> null
        }
}
