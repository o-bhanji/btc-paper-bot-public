package com.banjii.bot.execution.futures

import com.banjii.bot.logging.BotLogger
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

class CoinbaseIntxSnapshotAdapter {
    interface Source {
        fun fetchPortfolioRaw(): String

        fun fetchPositionsRaw(): String
    }

    private val objectMapper = jacksonObjectMapper()

    fun fetchAccountSnapshot(source: Source): FuturesLiveExecutionService.AccountSnapshot {
        val portfolioNode = objectMapper.readTree(source.fetchPortfolioRaw())
        val positionsNode = objectMapper.readTree(source.fetchPositionsRaw())

        val summaryNode = portfolioNode["summary"]
        val totalWalletBalance =
            summaryNode?.valueAt("total_balance", "value")
                ?: summaryNode?.valueAt("buying_power", "value")
                ?: 0.0
        val availableBalance =
            summaryNode?.valueAt("buying_power", "value")
                ?: summaryNode?.valueAt("max_withdrawal_amount", "value")
                ?: 0.0

        val positions =
            positionsNode["positions"]
                ?.mapNotNull { position ->
                    val rawNetSize = position["net_size"]?.asString()?.toDoubleOrNull() ?: 0.0
                    val normalizedNetSize = normalizeNetSize(position = position, rawNetSize = rawNetSize)
                    if (normalizedNetSize == 0.0) {
                        null
                    } else {
                        FuturesLiveExecutionService.PositionSnapshot(
                            symbol = position["symbol"]?.asString().orEmpty(),
                            positionAmt = normalizedNetSize,
                            entryPrice = position.valueAt("entry_vwap", "value") ?: 0.0,
                            unrealizedPnl = position.valueAt("unrealized_pnl", "value") ?: 0.0,
                            leverage = position["leverage"]?.asString()?.toDoubleOrNull()?.toInt() ?: 0,
                            markPrice = position.valueAt("mark_price", "value") ?: position.valueAt("mark_price"),
                        )
                    }
                } ?: emptyList()

        return FuturesLiveExecutionService.AccountSnapshot(
            totalWalletBalance = totalWalletBalance,
            availableBalance = availableBalance,
            positions = positions,
        )
    }

    private fun normalizeNetSize(
        position: JsonNode,
        rawNetSize: Double,
    ): Double {
        val side = parsePositionSide(position)
        if (side == null) {
            logMissingSideMetadata(position = position, rawNetSize = rawNetSize)
            return rawNetSize
        }
        val normalizedAbs = abs(rawNetSize)
        if (normalizedAbs == 0.0) return 0.0
        val normalizedBySide =
            when (side) {
                PositionSide.LONG -> normalizedAbs
                PositionSide.SHORT -> -normalizedAbs
            }
        if (rawNetSize != 0.0 && rawNetSize != normalizedBySide) {
            val symbol = position["symbol"]?.asString().orEmpty()
            val dedupeKey = "normalized:$symbol:${side.name}:$rawNetSize->$normalizedBySide"
            if (NORMALIZATION_LOG_KEYS.add(dedupeKey)) {
                BotLogger.info(
                    "FUTURES_LIVE(COINBASE_PERP_INTX) position sign normalized from side metadata: " +
                        "symbol=$symbol, rawNetSize=$rawNetSize, side=${side.name}, normalizedNetSize=$normalizedBySide",
                )
            }
        }
        return normalizedBySide
    }

    private fun parsePositionSide(position: JsonNode): PositionSide? {
        val sideToken =
            position.textAt("side")
                ?: position.textAt("position_side")
                ?: position.textAt("positionSide")
                ?: position.textAt("direction")
                ?: position.textAt("asset_side")
                ?: position.textAt("position", "side")
                ?: position.textAt("position", "position_side")
                ?: position.textAt("details", "side")
                ?: position.textAt("details", "position_side")
                ?: return null

        return when (sideToken.trim().uppercase()) {
            "LONG", "BUY", "NET_LONG", "LONG_POSITION", "SIDE_LONG", "POSITION_SIDE_LONG" -> PositionSide.LONG
            "SHORT", "SELL", "NET_SHORT", "SHORT_POSITION", "SIDE_SHORT", "POSITION_SIDE_SHORT" -> PositionSide.SHORT
            else -> null
        }
    }

    private fun logMissingSideMetadata(
        position: JsonNode,
        rawNetSize: Double,
    ) {
        if (rawNetSize == 0.0) return
        val symbol = position["symbol"]?.asString().orEmpty()
        val knownSideFields =
            listOf(
                "side" to position["side"]?.asString(),
                "position_side" to position["position_side"]?.asString(),
                "positionSide" to position["positionSide"]?.asString(),
                "direction" to position["direction"]?.asString(),
                "asset_side" to position["asset_side"]?.asString(),
                "position.side" to position["position"]?.get("side")?.asString(),
                "position.position_side" to position["position"]?.get("position_side")?.asString(),
                "details.side" to position["details"]?.get("side")?.asString(),
                "details.position_side" to position["details"]?.get("position_side")?.asString(),
            ).joinToString(", ") { (key, value) -> "$key=${value ?: "null"}" }

        val dedupeKey = "missing-side:$symbol:$knownSideFields"
        if (MISSING_SIDE_LOG_KEYS.add(dedupeKey)) {
            BotLogger.info(
                "FUTURES_LIVE(COINBASE_PERP_INTX) side metadata missing; using raw net_size sign: " +
                    "symbol=$symbol, rawNetSize=$rawNetSize, fields={$knownSideFields}",
            )
        }
    }

    private fun JsonNode.valueAt(vararg keys: String): Double? {
        var current: JsonNode = this
        keys.forEach { key ->
            current = current[key] ?: return null
        }
        return current.asString()?.toDoubleOrNull()
    }

    private fun JsonNode.textAt(vararg keys: String): String? {
        var current: JsonNode = this
        keys.forEach { key ->
            current = current[key] ?: return null
        }
        return current.asString()
    }

    private enum class PositionSide {
        LONG,
        SHORT,
    }

    private companion object {
        val NORMALIZATION_LOG_KEYS: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val MISSING_SIDE_LOG_KEYS: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }
}
