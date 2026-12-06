package com.banjii.bot.lambda

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import com.banjii.bot.carry.config.CarryConfig
import com.banjii.bot.carry.config.CarryCredentials
import com.banjii.bot.carry.execution.CarryDustThreshold
import com.banjii.bot.carry.execution.CarryExecutor
import com.banjii.bot.carry.execution.CarryRunner
import com.banjii.bot.carry.execution.CarryVenueFeeds
import com.banjii.bot.carry.execution.CarryVenueGateway
import com.banjii.bot.carry.execution.CarryVenueReader
import com.banjii.bot.carry.persistence.DynamoDbCarryPositionRepository
import com.banjii.bot.carry.signal.CarryFundingSignal
import com.banjii.bot.exchange.coinbase.CoinbaseCarrySpotLegs
import com.banjii.bot.exchange.coinbase.CoinbaseIntxCarryGateway
import com.banjii.bot.exchange.coinbase.CoinbaseOrderExecutionClient
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.exchange.coinbase.CoinbaseSpotClient
import com.banjii.bot.logging.BotLogger

/**
 * Hourly funding-carry strategy.
 *
 * **Reading and trading are built from different clients, and the trading ones only exist when
 * `CARRY_LIVE` is exactly `"true"`.** With the flag off, every client here is a
 * [CoinbaseReadOnlyClient] — which has no order path at all — and [CarryRunner] receives no executor, so
 * the strategy cannot place an order for two independent reasons rather than by convention.
 *
 * With the flag on it builds a [CoinbaseIntxCarryGateway]: spot and both transfers through
 * [CoinbaseCarrySpotLegs], the perp legs through the INTX order path. That gateway **dies on
 * 2026-09-09**; see `plans/carry-live-execution-v1.md` for the swap and the hard unwind deadline.
 *
 * Off unless `CARRY_ENABLED` is exactly `"true"`. The shared zip is deployed to every function in the
 * account, so a handler that started on deployment alone would start in five places.
 */
class CarryLambdaHandler : RequestHandler<Map<String, Any>, String> {
    override fun handleRequest(
        input: Map<String, Any>,
        context: Context,
    ): String {
        val config = CarryConfig.fromEnvironment()
        if (!config.enabled) {
            BotLogger.info("CARRY: disabled (${CarryConfig.ENABLED} is not \"true\")")
            return "disabled"
        }
        val credentials = CarryCredentials.fromEnvironment()
        val intxClient =
            CoinbaseReadOnlyClient(
                apiKey = credentials.perpetualsApiKey,
                rawSecret = credentials.perpetualsApiSecret,
            )
        // The INTX portfolio the Perpetuals key is scoped to. Asked rather than configured: a UUID in an
        // environment variable can drift from the key beside it, and this cannot.
        val portfolioUuid =
            intxClient.fetchKeyPermissions().portfolioUuid
                ?: error("Perpetuals key reports no INTX portfolio; check it was created against Perpetuals")

        val signal = CarryFundingSignal()
        val spotClient =
            CoinbaseReadOnlyClient(
                apiKey = credentials.primaryApiKey,
                rawSecret = credentials.primaryApiSecret,
            )
        val venue =
            CarryVenueReader(
                spotClient = spotClient,
                intxClient = intxClient,
                portfolioUuid = portfolioUuid,
            )
        // One price lookup per held coin per invocation, not per coin in the universe: the threshold
        // is only consulted for assets the venue reports a balance for, and cached within the run.
        val dust =
            CarryDustThreshold(
                config = config,
                priceOf = { asset ->
                    runCatching { spotClient.fetchCurrentPrice("$asset$USDC_PRODUCT_SUFFIX") }.getOrNull()
                },
            )
        val runner =
            CarryRunner(
                config = config,
                repository = DynamoDbCarryPositionRepository(),
                feeds =
                    CarryVenueFeeds(
                        fundingLevels = { signal.levels(signal.universe()) },
                        venueHoldings = venue::read,
                        dustUnits = dust::unitsFor,
                    ),
                executor = executorFor(config, credentials),
            )
        return runner.run().describe()
    }

    /**
     * An executor only when the flag says so — otherwise null, and [CarryRunner] stays a dry run.
     *
     * The order-capable clients are constructed **inside this branch** rather than above it. Building
     * them unconditionally and merely declining to call them would leave a live order path one edit away
     * from firing; this way the deployed dry run holds no object that can trade.
     */
    private fun executorFor(
        config: CarryConfig,
        credentials: CarryCredentials,
    ): CarryExecutor? {
        if (!config.live) return null
        BotLogger.info("CARRY: ${CarryConfig.LIVE}=true — building the INTX order path, this WILL trade")
        val gateway: CarryVenueGateway =
            CoinbaseIntxCarryGateway(
                legs =
                    CoinbaseCarrySpotLegs(
                        // A transfer is signed by the key that owns the source portfolio. One key for
                        // both directions opens cleanly and then cannot retrieve its own collateral.
                        spot =
                            CoinbaseSpotClient(
                                apiKey = credentials.primaryApiKey,
                                rawSecret = credentials.primaryApiSecret,
                            ),
                        perpetuals =
                            CoinbaseSpotClient(
                                apiKey = credentials.perpetualsApiKey,
                                rawSecret = credentials.perpetualsApiSecret,
                            ),
                        // The sell names a quantity, and a quantity finer than the product's increment
                        // is refused. Read with the Primary key, which owns the spot side.
                        spotRules = { product ->
                            runCatching {
                                CoinbaseReadOnlyClient(
                                    apiKey = credentials.primaryApiKey,
                                    rawSecret = credentials.primaryApiSecret,
                                ).fetchProductRules(product)
                            }.getOrNull()
                        },
                    ),
                orders =
                    CoinbaseOrderExecutionClient(
                        apiKey = credentials.perpetualsApiKey,
                        rawSecret = credentials.perpetualsApiSecret,
                    ),
                // Read with the Perpetuals key, which is the one that can see the contract it trades.
                // Fetched per leg rather than cached: three lookups an hour is nothing, and a stale
                // increment would round a size the venue then refuses.
                perpRules = { product ->
                    runCatching {
                        CoinbaseReadOnlyClient(
                            apiKey = credentials.perpetualsApiKey,
                            rawSecret = credentials.perpetualsApiSecret,
                        ).fetchProductRules(product)
                    }.getOrNull()
                },
            )
        return CarryExecutor(gateway, positionUsd = config.positionUsd)
    }

    private companion object {
        /**
         * The product the legs actually trade, so the dust threshold prices what it would have to sell.
         *
         * Both quotes exist — `AERO-USD` and `AERO-USDC` are each online — but four bases in the
         * catalogue carry a USDC pair without a USD one, so pricing against USD can miss a coin the
         * strategy can still trade.
         */
        const val USDC_PRODUCT_SUFFIX = "-USDC"
    }
}
