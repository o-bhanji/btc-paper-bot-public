package com.banjii.bot

import com.banjii.bot.config.ConfigLoader
import com.banjii.bot.execution.futures.OrderIntentStatusBackfillService
import com.banjii.bot.persistence.RepositoryFactory

fun main() {
    val config = ConfigLoader().load()
    val repositories = RepositoryFactory().create(config)
    val dryRun = System.getProperty("dryRun")?.toBooleanStrictOrNull() ?: true
    val symbol = System.getProperty("symbol")?.takeIf { it.isNotBlank() } ?: config.symbol

    val service =
        OrderIntentStatusBackfillService(
            orderIntentRepository = repositories.orderIntentRepository,
            realExecutionCostRepository = repositories.realExecutionCostRepository,
        )
    val report = service.run(symbol = symbol, dryRun = dryRun)

    println("Order Intent Status Backfill Complete")
    println("Symbol: $symbol")
    println("DryRun: ${report.dryRun}")
    println("Scanned: ${report.scanned}")
    println("Updated: ${report.updated}")
    println("SkippedNoCost: ${report.skippedNoCost}")
    println("SkippedTerminal: ${report.skippedTerminal}")
}
