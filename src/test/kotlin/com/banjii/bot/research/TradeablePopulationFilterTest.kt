package com.banjii.bot.research

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import java.time.Instant

class TradeablePopulationFilterTest {
    private data class Candidate(val symbol: String, val at: Instant)

    private fun at(minute: Int) = Instant.parse("2026-08-09T12:00:00Z").plusSeconds(minute * 60L)

    private fun filter(
        candidates: List<Candidate>,
        positions: List<TradeablePopulationFilter.PositionInterval>,
    ) = TradeablePopulationFilter.filter(
        candidates = candidates,
        positions = positions,
        symbolOf = { it.symbol },
        timeOf = { it.at },
    )

    @Test
    fun `a candidate raised while a position is open is not tradeable`() {
        val result =
            filter(
                candidates = listOf(Candidate("BTCEUR", at(30))),
                positions = listOf(TradeablePopulationFilter.PositionInterval("BTCEUR", at(0), at(60))),
            )

        assertAll(
            { assertThat(result.tradeable).isEmpty() },
            { assertThat(result.excluded).hasSize(1) },
            { assertThat(result.contaminationPercent).isEqualTo(100.0) },
        )
    }

    @Test
    fun `a candidate raised between positions is tradeable`() {
        val result =
            filter(
                candidates = listOf(Candidate("BTCEUR", at(90))),
                positions =
                    listOf(
                        TradeablePopulationFilter.PositionInterval("BTCEUR", at(0), at(60)),
                        TradeablePopulationFilter.PositionInterval("BTCEUR", at(120), at(180)),
                    ),
            )

        assertThat(result.tradeable).hasSize(1)
    }

    @Test
    fun `an open-ended position contaminates everything after it`() {
        // closedAt == null means the position was still open at the end of the data, so later
        // candidates must not be treated as tradeable just because no close was recorded.
        val result =
            filter(
                candidates = listOf(Candidate("BTCEUR", at(30)), Candidate("BTCEUR", at(6000))),
                positions = listOf(TradeablePopulationFilter.PositionInterval("BTCEUR", at(0), null)),
            )

        assertThat(result.excluded).hasSize(2)
    }

    @Test
    fun `a position on one symbol does not contaminate another`() {
        val result =
            filter(
                candidates = listOf(Candidate("ETHEUR", at(30))),
                positions = listOf(TradeablePopulationFilter.PositionInterval("BTCEUR", at(0), at(60))),
            )

        assertThat(result.tradeable).hasSize(1)
    }

    @Test
    fun `the close instant itself is tradeable again`() {
        // Half-open interval: a position closing at T frees T. Getting this wrong would drop a
        // legitimate re-entry on every single close.
        val result =
            filter(
                candidates = listOf(Candidate("BTCEUR", at(60))),
                positions = listOf(TradeablePopulationFilter.PositionInterval("BTCEUR", at(0), at(60))),
            )

        assertThat(result.tradeable).hasSize(1)
    }

    @Test
    fun `the open instant is already contaminated`() {
        val result =
            filter(
                candidates = listOf(Candidate("BTCEUR", at(0))),
                positions = listOf(TradeablePopulationFilter.PositionInterval("BTCEUR", at(0), at(60))),
            )

        assertThat(result.excluded).hasSize(1)
    }

    @Test
    fun `reports what it dropped per symbol, not only what it kept`() {
        // A filter that silently shrinks a population is how the original defect went unnoticed.
        val result =
            filter(
                candidates =
                    listOf(
                        Candidate("BTCEUR", at(30)),
                        Candidate("BTCEUR", at(90)),
                        Candidate("ETHEUR", at(30)),
                    ),
                positions =
                    listOf(
                        TradeablePopulationFilter.PositionInterval("BTCEUR", at(0), at(60)),
                        TradeablePopulationFilter.PositionInterval("ETHEUR", at(0), at(60)),
                    ),
            )

        assertAll(
            { assertThat(result.excludedBySymbol).containsEntry("BTCEUR", 1).containsEntry("ETHEUR", 1) },
            { assertThat(result.totalBySymbol).containsEntry("BTCEUR", 2).containsEntry("ETHEUR", 1) },
            { assertThat(result.describe()).contains("BTCEUR").contains("ETHEUR") },
        )
    }

    @Test
    fun `no positions means nothing is contaminated`() {
        val result = filter(listOf(Candidate("BTCEUR", at(30))), emptyList())

        assertAll(
            { assertThat(result.tradeable).hasSize(1) },
            { assertThat(result.contaminationPercent).isEqualTo(0.0) },
        )
    }
}
