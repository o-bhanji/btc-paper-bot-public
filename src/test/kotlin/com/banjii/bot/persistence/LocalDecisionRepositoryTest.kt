package com.banjii.bot.persistence

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.TradeSignal
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.nio.file.Files

class LocalDecisionRepositoryTest {
    @Test
    fun `find recent returns latest records in chronological order`() {
        val historyFile = Files.createTempFile("decision-history", ".jsonl")
        val repository = LocalDecisionRepository(historyFile)

        (1..5).forEach { index ->
            repository.save(recordAt(minute = index))
        }

        val records = repository.findRecent(symbol = "BTCEUR", limit = 3)

        assertThat(records.map { it.timestamp }).containsExactly(
            "2026-07-09T00:03:00Z",
            "2026-07-09T00:04:00Z",
            "2026-07-09T00:05:00Z",
        )
    }

    @Test
    fun `find recent rejects non positive limits`() {
        val historyFile = Files.createTempFile("decision-history", ".jsonl")
        val repository = LocalDecisionRepository(historyFile)

        assertThatThrownBy {
            repository.findRecent(symbol = "BTCEUR", limit = 0)
        }.isInstanceOf(IllegalArgumentException::class.java)
    }

    private fun recordAt(minute: Int): DecisionRecord =
        DecisionRecord(
            timestamp = "2026-07-09T00:0$minute:00Z",
            symbol = "BTCEUR",
            latestPrice = 100.0 + minute,
            sma20 = 100.0,
            volatilityPercent = 1.0,
            recentHigh = 110.0,
            recentLow = 90.0,
            marketRegime = MarketRegime.RANGE.name,
            tradeSignal = TradeSignal.HOLD.name,
            riskApproved = false,
            riskReason = "test",
            eurBalance = 1000.0,
            btcBalance = 0.0,
            portfolioValue = 1000.0,
            pnl = 0.0,
        )
}
