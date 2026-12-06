package com.banjii.bot.model

data class PaperPortfolio(
    val eurBalance: Double,
    val btcBalance: Double,
    val initialEurBalance: Double,
    val lastPrice: Double,
    val portfolioValue: Double,
    val pnl: Double,
)
