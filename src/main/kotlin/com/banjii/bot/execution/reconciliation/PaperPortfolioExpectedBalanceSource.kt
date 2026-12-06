package com.banjii.bot.execution.reconciliation

import com.banjii.bot.model.PaperPortfolio

class PaperPortfolioExpectedBalanceSource(
    private val portfolio: PaperPortfolio,
) : ExpectedBalanceSource {
    override fun resolve(): ExpectedBalanceResolution =
        ExpectedBalanceResolution(
            balances =
                ExpectedBalances(
                    eur = portfolio.eurBalance,
                    btc = portfolio.btcBalance,
                    source = "paper-portfolio",
                ),
        )
}
