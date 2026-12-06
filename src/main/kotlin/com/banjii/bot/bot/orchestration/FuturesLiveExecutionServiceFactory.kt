package com.banjii.bot.bot.orchestration

import com.banjii.bot.config.AppConfig
import com.banjii.bot.config.CoinbaseConfig
import com.banjii.bot.config.ExecutionConfig
import com.banjii.bot.exchange.coinbase.CoinbaseIntxAllocationAdapter
import com.banjii.bot.exchange.coinbase.CoinbaseIntxMarketRulesAdapter
import com.banjii.bot.exchange.coinbase.CoinbaseIntxOrderSubmissionAdapter
import com.banjii.bot.exchange.coinbase.CoinbaseIntxSnapshotAdapterPort
import com.banjii.bot.exchange.coinbase.CoinbaseOrderExecutionClient
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.execution.futures.CoinbaseIntxPerpFuturesLiveExecutionService
import com.banjii.bot.execution.futures.DisabledFuturesLiveExecutionService
import com.banjii.bot.execution.futures.FuturesLiveExecutionService
import com.banjii.bot.persistence.Repositories

object FuturesLiveExecutionServiceFactory {
    fun create(
        appConfig: AppConfig,
        executionConfig: ExecutionConfig,
        coinbaseConfig: CoinbaseConfig,
        repositories: Repositories,
    ): FuturesLiveExecutionService =
        when {
            !executionConfig.futuresLiveEnabled ||
                !executionConfig.futuresLiveExecutionEnabled ->
                DisabledFuturesLiveExecutionService()
            !executionConfig.futuresLiveProvider.equals("COINBASE_PERP_INTX", ignoreCase = true) ->
                DisabledFuturesLiveExecutionService()
            else ->
                buildCoinbaseIntxService(
                    appConfig = appConfig,
                    executionConfig = executionConfig,
                    coinbaseConfig = coinbaseConfig,
                    repositories = repositories,
                )
        }

    private fun buildCoinbaseIntxService(
        appConfig: AppConfig,
        executionConfig: ExecutionConfig,
        coinbaseConfig: CoinbaseConfig,
        repositories: Repositories,
    ): FuturesLiveExecutionService {
        val readOnlyClient =
            CoinbaseReadOnlyClient(
                apiKey = coinbaseConfig.apiKey,
                rawSecret = coinbaseConfig.apiSecret,
                baseUrl = coinbaseConfig.baseUrl,
            )
        val orderExecutionClient =
            CoinbaseOrderExecutionClient(
                apiKey = coinbaseConfig.apiKey,
                rawSecret = coinbaseConfig.apiSecret,
                baseUrl = coinbaseConfig.baseUrl,
            )
        return CoinbaseIntxPerpFuturesLiveExecutionService(
            readOnlyClient = readOnlyClient,
            intxProductId = appConfig.futuresProductId,
            orderSubmitEnabled = executionConfig.futuresLiveOrderSubmitEnabled,
            orderExecutionClient = orderExecutionClient,
            orderIntentRepository = repositories.orderIntentRepository,
            realExecutionCostRepository = repositories.realExecutionCostRepository,
            realCostCaptureEnabled = executionConfig.futuresRealCostCaptureEnabled,
            intxPortfolioUuid = executionConfig.intxPortfolioUuid,
            intxAllocateEnabled = executionConfig.intxAllocateEnabled,
            intxAllocateCurrency = executionConfig.intxAllocateCurrency,
            snapshotPort =
                executionConfig.intxPortfolioUuid?.takeIf { it.isNotBlank() }?.let { portfolioUuid ->
                    CoinbaseIntxSnapshotAdapterPort(
                        readOnlyClient = readOnlyClient,
                        portfolioUuid = portfolioUuid,
                    )
                },
            marketRulesPort = CoinbaseIntxMarketRulesAdapter(readOnlyClient),
            orderSubmissionPort = CoinbaseIntxOrderSubmissionAdapter(orderExecutionClient),
            allocationPort = CoinbaseIntxAllocationAdapter(orderExecutionClient),
            multiAssetExposureAllocatorConfig = executionConfig.futuresMultiAssetExposureAllocatorConfig,
            passiveEntryWaitMinutes = executionConfig.passiveEntryWaitMinutes,
            // Only supplied when the guardian is running. With it disabled there is nothing to hand
            // off to, and writing state a disabled guardian never reads would be misleading rather
            // than harmless — the row would sit there looking like protection.
            positionGuardianStateRepository =
                repositories.positionGuardianStateRepository
                    .takeIf { appConfig.positionGuardianRuntimeConfig.enabled },
        )
    }
}
