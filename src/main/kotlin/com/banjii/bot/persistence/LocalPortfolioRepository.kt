package com.banjii.bot.persistence

import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.portfolio.PaperPortfolioService
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.nio.file.Files
import java.nio.file.Path

class LocalPortfolioRepository(
    private val portfolioFile: Path = Path.of("paper-portfolio.json"),
    private val paperPortfolioService: PaperPortfolioService = PaperPortfolioService(),
) : PortfolioRepository {
    private val objectMapper = jacksonObjectMapper()

    override fun loadOrCreate(
        initialEurBalance: Double,
        latestPrice: Double,
        portfolioId: String,
    ): PaperPortfolio {
        val resolvedPortfolioFile = portfolioFileFor(portfolioId)
        if (Files.notExists(resolvedPortfolioFile)) {
            return paperPortfolioService.createInitialPortfolio(
                initialEurBalance = initialEurBalance,
                latestPrice = latestPrice,
            )
        }

        return objectMapper.readValue(resolvedPortfolioFile.toFile())
    }

    override fun save(
        portfolio: PaperPortfolio,
        portfolioId: String,
    ) {
        val resolvedPortfolioFile = portfolioFileFor(portfolioId)
        objectMapper
            .writerWithDefaultPrettyPrinter()
            .writeValue(resolvedPortfolioFile.toFile(), portfolio)
    }

    private fun portfolioFileFor(portfolioId: String): Path {
        if (portfolioId == PortfolioRepository.DEFAULT_PORTFOLIO_ID) {
            return portfolioFile
        }

        val safeId =
            portfolioId
                .replace(Regex("[^A-Za-z0-9._-]"), "-")
                .takeIf { it.isNotBlank() }
                ?: PortfolioRepository.DEFAULT_PORTFOLIO_ID
        val baseName = portfolioFile.fileName.toString()
        val stem = baseName.substringBeforeLast('.')
        val extension = baseName.substringAfterLast('.', missingDelimiterValue = "")
        val scopedFileName =
            if (extension.isBlank()) {
                "$stem-$safeId"
            } else {
                "$stem-$safeId.$extension"
            }

        return portfolioFile.resolveSibling(scopedFileName)
    }
}
