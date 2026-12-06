package com.banjii.bot.research

import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.logging.BotLogger
import java.time.Instant

/**
 * Records the funding rate of every Coinbase perpetual, hourly, so the carry mechanism can eventually
 * be tested rather than speculated about.
 *
 * Funding is a contractual payment between longs and shorts. Across the 25 most liquid perps the gap
 * between the highest and lowest funders is 0.177% per 24h against a 0.09% cost to open both legs —
 * and unlike the cross-sectional reversal result, that survives liquidity screening. It cannot be
 * backtested: Coinbase publishes only the current value, and the four assets with local history fund
 * within 0.0001% of each other because they are the most arbitraged contracts on the venue.
 *
 * **Every perp is recorded, not a liquid subset.** A filter applied at collection cannot be undone,
 * today's illiquid product may not be illiquid in six weeks, and the liquidity screen is itself the
 * thing under test.
 *
 * **This is research plumbing and touches nothing live.** It reads Coinbase and appends to its own
 * table. It holds no execution service and cannot place an order. If it stops, the only cost is a gap
 * in a series. See `plans/perp-funding-universe-collector-v1.md`.
 */
class PerpFundingUniverseCollector(
    private val client: CoinbaseReadOnlyClient,
    private val repository: PerpFundingUniverseRepository,
    private val clock: () -> Instant = Instant::now,
) {
    data class Result(
        val listed: Int,
        val recorded: Int,
        val failed: Int,
    )

    fun collect(): Result {
        val perps =
            runCatching {
                client.listProductSummaries(
                    limit = PRODUCT_LIMIT,
                    productType = FUTURE_PRODUCT_TYPE,
                    contractExpiryType = PERPETUAL_EXPIRY_TYPE,
                )
            }.getOrElse { error ->
                BotLogger.error("PERP_FUNDING_COLLECTOR: product listing failed: ${error.message}")
                return Result(listed = 0, recorded = 0, failed = 0)
            }.map { it.productId }.filter { it.endsWith(PERP_SUFFIX) }

        val now = clock()
        val capturedAt = now.toString()
        // One row per product per hour. The hour bucket is the partition key, so ranking the whole
        // universe at a given hour — the core operation of the study — is one query rather than a
        // scan of the entire table, and a retried invocation inside the same hour is a no-op.
        val hourBucket = capturedAt.substring(0, HOUR_BUCKET_LENGTH)
        var recorded = 0
        var failed = 0
        perps.forEach { productId ->
            // One product failing must not cost the other 150 their observation for this hour, so
            // each is isolated and the failure count is reported rather than thrown. The first
            // failure's cause is logged: a bare "failed=151" says nothing, which is exactly what
            // happened on the first live invocation when the table was missing from the IAM policy.
            runCatching {
                val snapshot = client.fetchFuturesFundingSnapshot(productId)
                repository.save(
                    PerpFundingObservation(
                        hourBucket = hourBucket,
                        productId = productId,
                        capturedAt = capturedAt,
                        fundingRatePercentPerHour = snapshot.fundingRatePercentPerHour,
                        rawFundingRate = snapshot.rawFundingRate,
                        fundingTime = snapshot.fundingTime,
                        openInterest = snapshot.openInterest,
                        markPrice = snapshot.markPrice,
                        indexPrice = snapshot.indexPrice,
                    ),
                )
                recorded++
            }.onFailure { error ->
                if (failed == 0) {
                    BotLogger.error("PERP_FUNDING_COLLECTOR: first failure on $productId: ${error.message}")
                }
                failed++
            }
        }

        BotLogger.info(
            "PERP_FUNDING_COLLECTOR: listed=${perps.size}, recorded=$recorded, failed=$failed, capturedAt=$capturedAt",
        )
        return Result(listed = perps.size, recorded = recorded, failed = failed)
    }

    private companion object {
        const val PRODUCT_LIMIT = 500
        const val PERP_SUFFIX = "-PERP-INTX"
        const val FUTURE_PRODUCT_TYPE = "FUTURE"
        const val PERPETUAL_EXPIRY_TYPE = "PERPETUAL"
        const val HOUR_BUCKET_LENGTH = 13
    }
}

/** One product's funding state at one moment. Mark and index are kept so basis is recoverable later. */
data class PerpFundingObservation(
    /** `2026-08-15T12` — partition key, so one query returns the whole cross-section for that hour. */
    val hourBucket: String,
    val productId: String,
    val capturedAt: String,
    val fundingRatePercentPerHour: Double,
    val rawFundingRate: String,
    val fundingTime: String?,
    val openInterest: String?,
    val markPrice: Double?,
    val indexPrice: Double?,
)

interface PerpFundingUniverseRepository {
    fun save(observation: PerpFundingObservation)
}
