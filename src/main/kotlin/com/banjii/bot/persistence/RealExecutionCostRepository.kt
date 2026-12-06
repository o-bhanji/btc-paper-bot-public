package com.banjii.bot.persistence

import com.banjii.bot.model.RealExecutionCostRecord

interface RealExecutionCostRepository {
    fun save(record: RealExecutionCostRecord)

    fun findByOrderId(orderId: String): RealExecutionCostRecord?

    fun findByIntentId(intentId: String): RealExecutionCostRecord?
}
