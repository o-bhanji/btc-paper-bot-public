package com.banjii.bot.config

import com.banjii.bot.model.Asset

enum class CoinbaseIntxFuturesInstrument(
    val internalSymbol: String,
    val productId: String,
    val baseAsset: Asset,
    val quoteAsset: Asset,
) {
    BTC_PERP(
        internalSymbol = "BTCEUR",
        productId = "BTC-PERP-INTX",
        baseAsset = Asset.BTC,
        quoteAsset = Asset.EUR,
    ),
    ETH_PERP(
        internalSymbol = "ETHEUR",
        productId = "ETH-PERP-INTX",
        baseAsset = Asset.ETH,
        quoteAsset = Asset.EUR,
    ),
    SOL_PERP(
        internalSymbol = "SOLEUR",
        productId = "SOL-PERP-INTX",
        baseAsset = Asset.SOL,
        quoteAsset = Asset.EUR,
    ),
    XRP_PERP(
        internalSymbol = "XRPEUR",
        productId = "XRP-PERP-INTX",
        baseAsset = Asset.XRP,
        quoteAsset = Asset.EUR,
    ),
    ;

    companion object {
        fun resolve(
            symbol: String,
            productId: String,
        ): CoinbaseIntxFuturesInstrument {
            val byProduct =
                entries.firstOrNull { it.productId.equals(productId, ignoreCase = true) }
                    ?: throw IllegalArgumentException(
                        "Unsupported Coinbase INTX futures product: FUTURES_PRODUCT_ID='$productId'.",
                    )
            val bySymbol =
                entries.firstOrNull { it.internalSymbol.equals(symbol, ignoreCase = true) }
                    ?: throw IllegalArgumentException(
                        "Unsupported Coinbase INTX futures symbol: SYMBOL='$symbol'.",
                    )
            if (byProduct != bySymbol) {
                throw IllegalArgumentException(
                    "Configured SYMBOL='$symbol' does not match FUTURES_PRODUCT_ID='$productId'. " +
                        "Expected SYMBOL='${byProduct.internalSymbol}'.",
                )
            }
            return byProduct
        }

        fun resolveProductId(productId: String): CoinbaseIntxFuturesInstrument? =
            entries.firstOrNull { it.productId.equals(productId, ignoreCase = true) }
    }
}
