package com.banjii.bot.persistence

import com.banjii.bot.model.RealExecutionCostRecord
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

class LocalRealExecutionCostRepository(
    private val historyFile: Path = Path.of("real-execution-cost-history.jsonl"),
) : RealExecutionCostRepository {
    private val objectMapper = jacksonObjectMapper()

    override fun save(record: RealExecutionCostRecord) {
        val jsonLine = objectMapper.writeValueAsString(record) + System.lineSeparator()
        Files.writeString(
            historyFile,
            jsonLine,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND,
        )
    }

    override fun findByOrderId(orderId: String): RealExecutionCostRecord? {
        if (Files.notExists(historyFile)) return null
        return Files.readAllLines(historyFile)
            .asSequence()
            .filter { it.isNotBlank() }
            .map { line -> objectMapper.readValue(line, RealExecutionCostRecord::class.java) }
            .lastOrNull { it.orderId == orderId }
    }

    override fun findByIntentId(intentId: String): RealExecutionCostRecord? {
        if (Files.notExists(historyFile)) return null
        return Files.readAllLines(historyFile)
            .asSequence()
            .filter { it.isNotBlank() }
            .map { line -> objectMapper.readValue(line, RealExecutionCostRecord::class.java) }
            .lastOrNull { it.intentId == intentId }
    }
}
