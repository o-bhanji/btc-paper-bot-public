package com.banjii.bot.persistence

import com.banjii.bot.model.RealExecutionCostRecord

class NoOpRealExecutionCostRepository : RealExecutionCostRepository {
    override fun save(record: RealExecutionCostRecord) = Unit

    override fun findByOrderId(orderId: String): RealExecutionCostRecord? = null

    override fun findByIntentId(intentId: String): RealExecutionCostRecord? = null
}
