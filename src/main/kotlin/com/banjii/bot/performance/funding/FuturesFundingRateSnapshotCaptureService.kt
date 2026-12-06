package com.banjii.bot.performance.funding

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.FuturesFundingRateSnapshotRecord
import com.banjii.bot.persistence.FuturesFundingRateSnapshotRepository
import java.time.Instant
import java.util.Locale
import java.util.UUID

class FuturesFundingRateSnapshotCaptureService(
    private val enabled: Boolean,
    private val readOnlyClient: CoinbaseReadOnlyClient,
    private val repository: FuturesFundingRateSnapshotRepository,
) {
    fun capture(
        symbol: String,
        productId: String,
        executionMode: ExecutionMode,
        capturedAt: Instant = Instant.now(),
    ): CaptureOutcome {
        if (!enabled || executionMode != ExecutionMode.FUTURES_LIVE) return CaptureOutcome.SKIPPED

        return runCatching {
            val snapshot = readOnlyClient.fetchFuturesFundingSnapshot(productId)
            repository.save(
                FuturesFundingRateSnapshotRecord(
                    snapshotId = "$productId:$capturedAt:funding:${UUID.randomUUID()}",
                    symbol = symbol,
                    productId = snapshot.productId,
                    executionMode = executionMode,
                    fundingRatePercentPerHour = snapshot.fundingRatePercentPerHour,
                    rawFundingRate = snapshot.rawFundingRate,
                    fundingTime = snapshot.fundingTime,
                    fundingInterval = snapshot.fundingInterval,
                    openInterest = snapshot.openInterest,
                    indexPrice = snapshot.indexPrice,
                    markPrice = snapshot.markPrice,
                    capturedAt = capturedAt.toString(),
                ),
            )
            BotLogger.info(
                "Captured futures funding snapshot: symbol=$symbol, productId=${snapshot.productId}, " +
                    "fundingRate=${snapshot.fundingRatePercentPerHour.toFixedPercent()}/h, " +
                    "rawFundingRate=${snapshot.rawFundingRate}, " +
                    "fundingTime=${snapshot.fundingTime ?: "UNKNOWN"}",
            )
            CaptureOutcome.CAPTURED
        }.getOrElse { error ->
            BotLogger.error(
                "Futures funding snapshot capture failed for symbol=$symbol productId=$productId: " +
                    (error.message ?: error::class.simpleName),
            )
            CaptureOutcome.FAILED
        }
    }

    enum class CaptureOutcome {
        CAPTURED,
        FAILED,
        SKIPPED,
    }

    private fun Double.toFixedPercent(): String = String.format(Locale.US, "%.6f%%", this)
}
