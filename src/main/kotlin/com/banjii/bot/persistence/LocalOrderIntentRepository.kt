package com.banjii.bot.persistence

import com.banjii.bot.model.OrderIntent
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

class LocalOrderIntentRepository(
    private val historyFile: Path = Path.of("order-intent-history.jsonl"),
) : OrderIntentRepository {
    private val objectMapper = jacksonObjectMapper()

    override fun save(intent: OrderIntent) {
        val jsonLine = objectMapper.writeValueAsString(intent) + System.lineSeparator()
        Files.writeString(
            historyFile,
            jsonLine,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND,
        )
    }

    override fun findByIntentId(intentId: String): OrderIntent? =
        findAll(symbol = "")
            .lastOrNull { it.intentId == intentId }

    override fun findAll(symbol: String): List<OrderIntent> {
        if (Files.notExists(historyFile)) {
            return emptyList()
        }

        val intents =
            Files.readAllLines(historyFile)
                .filter { it.isNotBlank() }
                .map { line -> objectMapper.readValue(line, OrderIntent::class.java) }

        return if (symbol.isBlank()) intents else intents.filter { it.symbol == symbol }
    }
}
