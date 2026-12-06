package com.banjii.bot.persistence

import com.banjii.bot.model.OrderIntent

interface OrderIntentRepository {
    fun save(intent: OrderIntent)

    fun findByIntentId(intentId: String): OrderIntent?

    fun findAll(symbol: String): List<OrderIntent>
}
