package com.banjii.bot.execution.futures

import com.banjii.bot.exchange.coinbase.CoinbaseProductRules
import com.banjii.bot.model.OrderSide
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class CoinbaseIntxProtectiveStopPlannerTest {
    private val planner =
        CoinbaseIntxProtectiveStopPlanner(
            stopLimitOffsetPercent = 0.10,
            percentBase = 100.0,
            defaultQuoteIncrement = BigDecimal("0.1"),
        )

    @Test
    fun `plan for long position builds sell stop down with lower limit`() {
        val planned =
            planner.plan(
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "BTC-PERP-INTX",
                        positionAmt = 0.0002,
                        entryPrice = 75000.0,
                        unrealizedPnl = 0.0,
                        leverage = 1,
                    ),
                stopTriggerPrice = 73860.32,
                latestPrice = 74985.1,
                productRules = rules(),
            )

        assertThat(planned).isNotNull
        assertThat(planned!!.side).isEqualTo(OrderSide.SELL)
        assertThat(planned.stopDirection).isEqualTo("STOP_DIRECTION_STOP_DOWN")
        assertThat(planned.normalizedQuantity).isEqualTo(0.0002)
        assertThat(planned.normalizedLimitPrice).isLessThan(planned.normalizedStopPrice)
    }

    @Test
    fun `plan for short position builds buy stop up with higher limit`() {
        val planned =
            planner.plan(
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "BTC-PERP-INTX",
                        positionAmt = -0.0002,
                        entryPrice = 75000.0,
                        unrealizedPnl = 0.0,
                        leverage = 1,
                    ),
                stopTriggerPrice = 76000.0,
                latestPrice = 74900.0,
                productRules = rules(),
            )

        assertThat(planned).isNotNull
        assertThat(planned!!.side).isEqualTo(OrderSide.BUY)
        assertThat(planned.stopDirection).isEqualTo("STOP_DIRECTION_STOP_UP")
        assertThat(planned.normalizedQuantity).isEqualTo(0.0002)
        assertThat(planned.normalizedLimitPrice).isGreaterThan(planned.normalizedStopPrice)
    }

    @Test
    fun `plan returns null when size normalization is non-positive`() {
        val planned =
            planner.plan(
                position =
                    FuturesLiveExecutionService.PositionSnapshot(
                        symbol = "BTC-PERP-INTX",
                        positionAmt = 0.0,
                        entryPrice = 75000.0,
                        unrealizedPnl = 0.0,
                        leverage = 1,
                    ),
                stopTriggerPrice = 74000.0,
                latestPrice = 75000.0,
                productRules = rules(),
            )

        assertThat(planned).isNull()
    }

    private fun rules() =
        CoinbaseProductRules(
            productId = "BTC-PERP-INTX",
            baseCurrencyId = "BTC",
            quoteCurrencyId = "USDC",
            baseIncrement = "0.0001",
            quoteIncrement = "0.1",
            quoteMinSize = "10",
            quoteMaxSize = null,
            baseMinSize = "0.0001",
            baseMaxSize = null,
            status = "ONLINE",
        )
}
