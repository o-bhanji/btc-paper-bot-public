package com.banjii.bot.persistence

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import tools.jackson.databind.node.ObjectNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant

class LocalDecisionRepository(
    private val historyFile: Path = Path.of("decision-history.jsonl"),
) : DecisionRepository {
    private val objectMapper = jacksonObjectMapper()

    override fun save(record: DecisionRecord) {
        val jsonLine = objectMapper.writeValueAsString(record) + System.lineSeparator()

        Files.writeString(
            historyFile,
            jsonLine,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND,
        )
    }

    override fun findAll(): List<DecisionRecord> {
        if (Files.notExists(historyFile)) {
            return emptyList()
        }

        return Files.readAllLines(historyFile)
            .filter { it.isNotBlank() }
            .map { line ->
                val node = objectMapper.readTree(line) as ObjectNode
                if (!node.has("strategyVersion")) {
                    node.put("strategyVersion", LEGACY_STRATEGY_VERSION)
                }
                objectMapper.treeToValue(node, DecisionRecord::class.java)
            }
    }

    override fun findAll(symbol: String): List<DecisionRecord> = findAll().filter { it.symbol == symbol }

    override fun findLatestApprovedBuy(symbol: String): DecisionRecord? =
        findLatestApprovedSignal(symbol = symbol, signal = TradeSignal.WOULD_BUY)

    override fun findLatestApprovedTrendUpBuy(symbol: String): DecisionRecord? =
        findAll(symbol)
            .filter {
                it.marketRegime == MarketRegime.TREND_UP.name &&
                    it.tradeSignal == TradeSignal.WOULD_BUY.name &&
                    it.riskApproved
            }
            .maxByOrNull { Instant.parse(it.timestamp) }

    override fun findLatestApprovedSell(symbol: String): DecisionRecord? =
        findLatestApprovedSignal(symbol = symbol, signal = TradeSignal.WOULD_SELL)

    private fun findLatestApprovedSignal(
        symbol: String,
        signal: TradeSignal,
    ): DecisionRecord? =
        findAll(symbol)
            .filter {
                it.tradeSignal == signal.name &&
                    it.riskApproved
            }
            .maxByOrNull { Instant.parse(it.timestamp) }

    private companion object {
        const val LEGACY_STRATEGY_VERSION = "legacy"
    }
}
