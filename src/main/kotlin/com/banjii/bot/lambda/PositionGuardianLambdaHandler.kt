package com.banjii.bot.lambda

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import com.banjii.bot.bot.orchestration.FuturesLiveExecutionServiceFactory
import com.banjii.bot.config.AppConfig
import com.banjii.bot.config.CoinbaseIntxFuturesInstrument
import com.banjii.bot.config.ConfigLoader
import com.banjii.bot.config.ExecutionConfig
import com.banjii.bot.execution.futures.FuturesLiveExecutionService
import com.banjii.bot.execution.futures.PositionGuardianFlatCloseBackfillCapable
import com.banjii.bot.execution.futures.PositionGuardianLifecycleStateAdopter
import com.banjii.bot.execution.futures.PositionGuardianLifecycleStopSynchronizer
import com.banjii.bot.execution.futures.PositionGuardianMarketPriceProvider
import com.banjii.bot.execution.futures.PositionGuardianPolicyStopResolver
import com.banjii.bot.execution.futures.PositionGuardianRunner
import com.banjii.bot.execution.futures.PositionGuardianStopSubmitter
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.model.PositionOutcome
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.persistence.Repositories
import com.banjii.bot.persistence.RepositoryFactory
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant

class PositionGuardianLambdaHandler : RequestHandler<Map<String, Any>, String> {
    private val objectMapper = jacksonObjectMapper()

    override fun handleRequest(
        input: Map<String, Any>,
        context: Context,
    ): String {
        val configLoader = ConfigLoader()
        val config = configLoader.load()
        val executionConfig = config.executionConfig()
        val repositories = RepositoryFactory().create(config)
        val futuresLiveExecutionService =
            FuturesLiveExecutionServiceFactory.create(
                appConfig = config,
                executionConfig = executionConfig,
                coinbaseConfig = config.coinbaseConfig(),
                repositories = repositories,
            )
        val guardianConfig = executionConfig.positionGuardianConfig
        val lifecycleStopSynchronizer =
            PositionGuardianLifecycleStopSynchronizer(
                lifecycleStateRepository = repositories.futuresLifecycleStateRepository,
            )
        val marketPriceProvider =
            PositionGuardianMarketPriceProvider(
                executionConfig = executionConfig,
                coinbaseConfig = config.coinbaseConfig(),
                interval = config.interval,
                candleLimit = config.candleLimit,
            )
        val productServiceResolver =
            PositionGuardianProductServiceResolver(
                baseConfig = config,
                executionConfig = executionConfig,
                repositories = repositories,
                defaultService = futuresLiveExecutionService,
            )
        val stopSubmitter =
            PositionGuardianStopSubmitter { state ->
                productServiceResolver.resolve(state)
            }
        val runner =
            PositionGuardianRunner(
                stateRepository = repositories.positionGuardianStateRepository,
                futuresLiveExecutionService = futuresLiveExecutionService,
                policyStopResolver =
                    PositionGuardianPolicyStopResolver(
                        lifecycleStateRepository = repositories.futuresLifecycleStateRepository,
                        tpSlConfig = executionConfig.futuresTpSlConfig,
                        guardianConfig = guardianConfig,
                    )::resolve,
                stateSynchronizer = lifecycleStopSynchronizer::sync,
                latestPriceProvider = marketPriceProvider::latestPrice,
                stopSubmitter = stopSubmitter::submit,
                flatPositionBackfill = { state, flatAt ->
                    val service = productServiceResolver.resolve(state)
                    if (service is PositionGuardianFlatCloseBackfillCapable) {
                        service.backfillFlatClose(state = state, now = flatAt)
                    } else {
                        false
                    }
                },
                positionOutcomeRecorder = { outcome: PositionOutcome ->
                    repositories.positionOutcomeRepository.save(outcome)
                    BotLogger.info(
                        "POSITION_OUTCOME recorded: id=${outcome.outcomeId}, symbol=${outcome.symbol}, " +
                            "side=${outcome.side}, peak=${percent(outcome.favorableExcursionPercent)}, " +
                            "stop=${percent(outcome.stopPercentFromEntry)}, " +
                            "giveback=${percent(outcome.givebackPercent)}, updates=${outcome.stopUpdateCount}",
                    )
                },
            )
        val now = Instant.now()
        PositionGuardianLifecycleStateAdopter(
            lifecycleStateRepository = repositories.futuresLifecycleStateRepository,
            guardianStateRepository = repositories.positionGuardianStateRepository,
        ).adoptOpenLifecyclePositions(
            snapshot = futuresLiveExecutionService.fetchAccountSnapshot(),
            now = now,
        )
        val result = runner.run(config = guardianConfig, now = now)
        BotLogger.info(
            "POSITION_GUARDIAN lambda completed: trigger=scheduled, evaluated=${result.evaluatedCount}",
        )
        return objectMapper.writeValueAsString(
            mapOf(
                "trigger" to "scheduled",
                "evaluated" to result.evaluatedCount,
            ),
        )
    }

    private class PositionGuardianProductServiceResolver(
        private val baseConfig: AppConfig,
        private val executionConfig: ExecutionConfig,
        private val repositories: Repositories,
        private val defaultService: FuturesLiveExecutionService,
    ) {
        private val cache = mutableMapOf(baseConfig.futuresProductId to defaultService)

        fun resolve(state: PositionGuardianState): FuturesLiveExecutionService {
            val instrument = resolveInstrument(state) ?: return defaultService
            return cache.getOrPut(instrument.productId) {
                FuturesLiveExecutionServiceFactory.create(
                    appConfig =
                        baseConfig.copy(
                            symbol = instrument.internalSymbol,
                            activeSymbols = listOf(instrument.internalSymbol),
                            futuresProductId = instrument.productId,
                        ),
                    executionConfig = executionConfig,
                    coinbaseConfig = baseConfig.coinbaseConfig(),
                    repositories = repositories,
                )
            }
        }

        private fun resolveInstrument(state: PositionGuardianState): CoinbaseIntxFuturesInstrument? =
            CoinbaseIntxFuturesInstrument.entries
                .firstOrNull { it.internalSymbol.equals(state.symbol, ignoreCase = true) }
                ?: run {
                    BotLogger.error(
                        "POSITION_GUARDIAN stop submit using default product: unsupported symbol=${state.symbol}",
                    )
                    null
                }
    }
}

/** Percentages read in logs, so an unknown prints as such rather than as a plausible zero. */
private fun percent(value: Double?): String = value?.let { "%+.3f%%".format(it) } ?: "unknown"
