package com.banjii.bot.persistence

import com.banjii.bot.model.DecisionRecord

interface DecisionRepository {
    fun save(record: DecisionRecord)

    fun findAll(): List<DecisionRecord>

    fun findAll(symbol: String): List<DecisionRecord>

    fun findRecent(
        symbol: String,
        limit: Int,
    ): List<DecisionRecord> {
        require(limit > 0) { "Decision history recent limit must be positive." }
        return findAll(symbol).takeLast(limit)
    }

    fun findLatestApprovedBuy(symbol: String): DecisionRecord?

    fun findLatestApprovedTrendUpBuy(symbol: String): DecisionRecord?

    fun findLatestApprovedSell(symbol: String): DecisionRecord?
}
