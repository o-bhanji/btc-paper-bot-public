package com.banjii.bot.persistence

import com.banjii.bot.model.PaperPortfolio

interface PortfolioRepository {
    fun loadOrCreate(
        initialEurBalance: Double,
        latestPrice: Double,
        portfolioId: String = DEFAULT_PORTFOLIO_ID,
    ): PaperPortfolio

    fun save(
        portfolio: PaperPortfolio,
        portfolioId: String = DEFAULT_PORTFOLIO_ID,
    )

    companion object {
        const val DEFAULT_PORTFOLIO_ID = "main"
    }
}
