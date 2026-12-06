package com.banjii.bot.persistence

import com.banjii.bot.model.PaperPortfolio
import com.banjii.bot.portfolio.PaperPortfolioService
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest

class DynamoDbPortfolioRepository(
    private val dynamoDbClient: DynamoDbClient = DynamoDbClient.create(),
    private val paperPortfolioService: PaperPortfolioService = PaperPortfolioService(),
    private val tableName: String = "paper-bot-portfolio",
) : PortfolioRepository {
    override fun loadOrCreate(
        initialEurBalance: Double,
        latestPrice: Double,
        portfolioId: String,
    ): PaperPortfolio {
        val response =
            dynamoDbClient.getItem(
                GetItemRequest.builder()
                    .tableName(tableName)
                    .key(mapOf("portfolioId" to stringValue(portfolioId)))
                    .build(),
            )

        if (!response.hasItem() || response.item().isEmpty()) {
            return paperPortfolioService.createInitialPortfolio(
                initialEurBalance = initialEurBalance,
                latestPrice = latestPrice,
            )
        }

        return response.item().toPortfolio()
    }

    override fun save(
        portfolio: PaperPortfolio,
        portfolioId: String,
    ) {
        dynamoDbClient.putItem(
            PutItemRequest.builder()
                .tableName(tableName)
                .item(portfolio.toItem(portfolioId))
                .build(),
        )
    }

    private fun PaperPortfolio.toItem(portfolioId: String): Map<String, AttributeValue> =
        mapOf(
            "portfolioId" to stringValue(portfolioId),
            "eurBalance" to numberValue(eurBalance),
            "btcBalance" to numberValue(btcBalance),
            "initialEurBalance" to numberValue(initialEurBalance),
            "lastPrice" to numberValue(lastPrice),
            "portfolioValue" to numberValue(portfolioValue),
            "pnl" to numberValue(pnl),
        )

    private fun Map<String, AttributeValue>.toPortfolio(): PaperPortfolio =
        PaperPortfolio(
            eurBalance = number("eurBalance"),
            btcBalance = number("btcBalance"),
            initialEurBalance = number("initialEurBalance"),
            lastPrice = number("lastPrice"),
            portfolioValue = number("portfolioValue"),
            pnl = number("pnl"),
        )

    private fun Map<String, AttributeValue>.number(name: String): Double = getValue(name).n().toDouble()

    private fun stringValue(value: String): AttributeValue = AttributeValue.builder().s(value).build()

    private fun numberValue(value: Double): AttributeValue = AttributeValue.builder().n(value.toString()).build()
}
