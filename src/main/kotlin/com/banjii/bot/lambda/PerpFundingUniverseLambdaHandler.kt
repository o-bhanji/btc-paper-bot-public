package com.banjii.bot.lambda

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import com.banjii.bot.exchange.coinbase.CoinbaseReadOnlyClient
import com.banjii.bot.logging.BotLogger
import com.banjii.bot.persistence.DynamoDbPerpFundingUniverseRepository
import com.banjii.bot.research.PerpFundingUniverseCollector

/**
 * Hourly research collector for perpetual funding rates.
 *
 * **It cannot trade.** It builds a read-only Coinbase client and a repository pointed at its own
 * table, and holds no execution service, no risk engine and no strategy. That is the isolation the
 * plan promises, expressed as code rather than as a convention.
 *
 * Off unless `PFU_ENABLED` is exactly `"true"`, so deploying the shared zip to every function cannot
 * start it anywhere it was not intended.
 */
class PerpFundingUniverseLambdaHandler : RequestHandler<Map<String, Any>, String> {
    override fun handleRequest(
        input: Map<String, Any>,
        context: Context,
    ): String {
        if (System.getenv(ENABLED_KEY) != ENABLED_VALUE) {
            BotLogger.info("PERP_FUNDING_COLLECTOR: disabled ($ENABLED_KEY is not \"$ENABLED_VALUE\")")
            return "disabled"
        }
        val collector =
            PerpFundingUniverseCollector(
                client =
                    CoinbaseReadOnlyClient(
                        apiKey = requiredEnv("COINBASE_API_KEY"),
                        rawSecret = requiredEnv("COINBASE_API_SECRET"),
                    ),
                repository = DynamoDbPerpFundingUniverseRepository(),
            )
        val result = collector.collect()
        return "listed=${result.listed} recorded=${result.recorded} failed=${result.failed}"
    }

    private fun requiredEnv(name: String): String =
        System.getenv(name)?.takeIf { it.isNotBlank() }
            ?: error("Missing required environment variable: $name")

    private companion object {
        const val ENABLED_KEY = "PFU_ENABLED"
        const val ENABLED_VALUE = "true"
    }
}
