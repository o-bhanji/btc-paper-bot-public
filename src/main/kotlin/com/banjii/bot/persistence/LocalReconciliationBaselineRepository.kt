package com.banjii.bot.persistence

import com.banjii.bot.model.ExecutionMode

class LocalReconciliationBaselineRepository : ReconciliationBaselineRepository {
    private val baselines = mutableMapOf<String, ReconciliationBaseline>()

    override fun load(
        executionMode: ExecutionMode,
        symbol: String,
    ): ReconciliationBaseline? = baselines["${executionMode.name}:$symbol"]

    override fun save(baseline: ReconciliationBaseline) {
        baselines["${baseline.executionMode.name}:${baseline.symbol}"] = baseline
    }
}
