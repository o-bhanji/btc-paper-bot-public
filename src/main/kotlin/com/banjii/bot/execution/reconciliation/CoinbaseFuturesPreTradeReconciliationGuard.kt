package com.banjii.bot.execution.reconciliation

import com.banjii.bot.config.SymbolConfig
import com.banjii.bot.execution.futures.FuturesLiveExecutionService
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.ReconciliationBaseline
import java.time.Instant
import kotlin.math.abs

class CoinbaseFuturesPreTradeReconciliationGuard(
    private val orderIntentRepository: OrderIntentRepository,
    private val futuresExecutionService: FuturesLiveExecutionService,
    private val maxEurDrift: Double = DEFAULT_MAX_QUOTE_DRIFT,
    private val maxBtcDrift: Double = DEFAULT_MAX_BASE_EXPOSURE_DRIFT,
    private val initialEurBalance: Double? = null,
    private val initialBtcBalance: Double? = null,
    private val baselineCapturedAt: Instant? = null,
    private val persistedBaseline: ReconciliationBaseline? = null,
) {
    fun check(
        symbol: String,
        symbolConfig: SymbolConfig? = null,
    ): CoinbaseFuturesPreTradeReconciliationOutcome {
        val resolvedSymbol = symbolConfig?.symbol ?: symbol
        val baseline = persistedBaseline
        val expectedResolution =
            CoinbaseFuturesOrderIntentExpectedBalanceSource(
                symbol = resolvedSymbol,
                initialEurBalance = baseline?.eurBalance ?: initialEurBalance,
                initialBtcBalance = baseline?.btcBalance ?: initialBtcBalance,
                baselineCapturedAt = baseline?.capturedAt ?: baselineCapturedAt,
                orderIntentRepository = orderIntentRepository,
                symbolConfig = symbolConfig,
            )
        val (expected, expectedReason) = expectedResolution.resolveFuturesBalances()
        val expectedBalances =
            expected ?: return CoinbaseFuturesPreTradeReconciliationOutcome(
                passed = false,
                reason = expectedReason ?: "Expected Coinbase INTX futures baseline not initialized.",
            )

        val snapshot = futuresExecutionService.fetchAccountSnapshot()
        val actualQuoteBalance = snapshot.totalWalletBalance
        val actualBaseExposure = snapshot.positions.filter { it.symbol == resolvedSymbol }.sumOf { it.positionAmt }
        val quoteDrift = actualQuoteBalance - expectedBalances.quoteBalance
        val baseDrift = actualBaseExposure - expectedBalances.baseExposure
        val passed = abs(quoteDrift) <= maxEurDrift && abs(baseDrift) <= maxBtcDrift

        val reason =
            if (passed) {
                "Coinbase INTX futures pre-trade reconciliation passed"
            } else {
                "Coinbase INTX futures drift exceeded threshold " +
                    "(expected${expectedBalances.quoteCurrency}=${expectedBalances.quoteBalance}, " +
                    "actual${expectedBalances.quoteCurrency}=$actualQuoteBalance, " +
                    "quoteDrift=$quoteDrift, maxQuoteDrift=$maxEurDrift; " +
                    "expected${expectedBalances.baseAsset}=${expectedBalances.baseExposure}, " +
                    "actual${expectedBalances.baseAsset}=$actualBaseExposure, " +
                    "baseDrift=$baseDrift, maxBaseDrift=$maxBtcDrift)"
            }
        return CoinbaseFuturesPreTradeReconciliationOutcome(
            passed = passed,
            reason = reason,
        )
    }

    companion object {
        const val DEFAULT_MAX_QUOTE_DRIFT = 5.0
        const val DEFAULT_MAX_BASE_EXPOSURE_DRIFT = 0.0001
    }
}

data class CoinbaseFuturesPreTradeReconciliationOutcome(
    val passed: Boolean,
    val reason: String,
)
