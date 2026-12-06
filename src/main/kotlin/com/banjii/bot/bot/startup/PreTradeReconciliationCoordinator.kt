package com.banjii.bot.bot.startup

import com.banjii.bot.config.AppConfig
import com.banjii.bot.config.ExecutionConfig
import com.banjii.bot.config.SymbolConfig
import com.banjii.bot.execution.futures.FuturesLiveExecutionService
import com.banjii.bot.execution.reconciliation.CoinbaseFuturesPreTradeReconciliationGuard
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.persistence.ReconciliationBaselineRepository
import java.time.Instant
import kotlin.math.abs

object PreTradeReconciliationCoordinator {
    data class Request(
        val executionMode: ExecutionMode,
        val executionConfig: ExecutionConfig,
        val config: AppConfig,
        val symbolConfig: SymbolConfig,
        val orderIntentRepository: OrderIntentRepository,
        val reconciliationBaselineRepository: ReconciliationBaselineRepository,
        val futuresLiveExecutionService: FuturesLiveExecutionService? = null,
    )

    fun run(request: Request) {
        if (!request.executionConfig.tradingEnabled || request.executionConfig.killSwitchEnabled) return
        if (
            request.executionMode == ExecutionMode.FUTURES_LIVE &&
            request.config.futuresLiveProvider.uppercase() in SUPPORTED_COINBASE_FUTURES_RECONCILIATION_PROVIDERS &&
            request.config.coinbaseFuturesReconciliationRequired
        ) {
            val reconciliationSymbol = request.config.futuresProductId
            val persistedBaseline =
                request.reconciliationBaselineRepository.load(
                    executionMode = ExecutionMode.FUTURES_LIVE,
                    symbol = reconciliationSymbol,
                )
            val futuresService =
                request.futuresLiveExecutionService
                    ?: throw IllegalStateException("FUTURES_LIVE reconciliation requires futures live execution service.")
            val initialOutcome =
                buildGuard(
                    orderIntentRepository = request.orderIntentRepository,
                    futuresExecutionService = futuresService,
                    maxEurDrift = request.config.coinbaseFuturesMaxEurDrift,
                    maxBtcDrift = request.config.coinbaseFuturesMaxBtcDrift,
                    initialEurBalance = request.config.coinbaseFuturesExpectedEurBalance,
                    initialBtcBalance = request.config.coinbaseFuturesExpectedBtcBalance,
                    baselineCapturedAt = request.config.coinbaseFuturesExpectedBaselineAt?.let { parseInstantOrNull(it) },
                    persistedBaseline = persistedBaseline,
                ).check(
                    symbol = reconciliationSymbol,
                    symbolConfig = null,
                )
            val reconciliationOutcome =
                if (initialOutcome.passed) {
                    initialOutcome
                } else {
                    val refreshedBaseline = captureLiveBaseline(futuresService, reconciliationSymbol)
                    request.reconciliationBaselineRepository.save(refreshedBaseline)
                    BotLogger.info(
                        "Coinbase INTX futures reconciliation baseline refreshed from live snapshot " +
                            "after initial mismatch: reason=${initialOutcome.reason}",
                    )
                    buildGuard(
                        orderIntentRepository = request.orderIntentRepository,
                        futuresExecutionService = futuresService,
                        maxEurDrift = request.config.coinbaseFuturesMaxEurDrift,
                        maxBtcDrift = request.config.coinbaseFuturesMaxBtcDrift,
                        initialEurBalance = request.config.coinbaseFuturesExpectedEurBalance,
                        initialBtcBalance = request.config.coinbaseFuturesExpectedBtcBalance,
                        baselineCapturedAt = request.config.coinbaseFuturesExpectedBaselineAt?.let { parseInstantOrNull(it) },
                        persistedBaseline = refreshedBaseline,
                    ).check(
                        symbol = reconciliationSymbol,
                        symbolConfig = null,
                    )
                }
            require(reconciliationOutcome.passed) {
                "Coinbase INTX futures pre-trade reconciliation failed after baseline refresh: ${reconciliationOutcome.reason}"
            }
            BotLogger.info(
                "Coinbase INTX futures pre-trade reconciliation passed for provider=${request.config.futuresLiveProvider.uppercase()}.",
            )
        }
    }

    private fun buildGuard(
        orderIntentRepository: OrderIntentRepository,
        futuresExecutionService: FuturesLiveExecutionService,
        maxEurDrift: Double,
        maxBtcDrift: Double,
        initialEurBalance: Double?,
        initialBtcBalance: Double?,
        baselineCapturedAt: Instant?,
        persistedBaseline: com.banjii.bot.persistence.ReconciliationBaseline?,
    ) = CoinbaseFuturesPreTradeReconciliationGuard(
        orderIntentRepository = orderIntentRepository,
        futuresExecutionService = futuresExecutionService,
        maxEurDrift = maxEurDrift,
        maxBtcDrift = maxBtcDrift,
        initialEurBalance = initialEurBalance,
        initialBtcBalance = initialBtcBalance,
        baselineCapturedAt = baselineCapturedAt,
        persistedBaseline = persistedBaseline,
    )

    private fun captureLiveBaseline(
        futuresService: FuturesLiveExecutionService,
        symbol: String,
    ): com.banjii.bot.persistence.ReconciliationBaseline {
        val snapshot = futuresService.fetchAccountSnapshot()
        val baseExposure =
            snapshot.positions
                .filter { it.symbol == symbol && abs(it.positionAmt) > 0.0 }
                .sumOf { it.positionAmt }
        return com.banjii.bot.persistence.ReconciliationBaseline(
            executionMode = ExecutionMode.FUTURES_LIVE,
            symbol = symbol,
            eurBalance = snapshot.totalWalletBalance,
            btcBalance = baseExposure,
            capturedAt = Instant.now(),
        )
    }

    private fun parseInstantOrNull(value: String): Instant? = runCatching { Instant.parse(value) }.getOrNull()

    private val SUPPORTED_COINBASE_FUTURES_RECONCILIATION_PROVIDERS =
        setOf("COINBASE_PERP_INTX")
}
