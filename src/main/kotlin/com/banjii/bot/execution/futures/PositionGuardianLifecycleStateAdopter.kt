package com.banjii.bot.execution.futures

import com.banjii.bot.logging.BotLogger
import com.banjii.bot.persistence.FuturesLifecycleState
import com.banjii.bot.persistence.FuturesLifecycleStateRepository
import com.banjii.bot.persistence.PositionGuardianState
import com.banjii.bot.persistence.PositionGuardianStateRepository
import com.banjii.bot.persistence.PositionGuardianStatus
import java.time.Instant

class PositionGuardianLifecycleStateAdopter(
    private val lifecycleStateRepository: FuturesLifecycleStateRepository,
    private val guardianStateRepository: PositionGuardianStateRepository,
) {
    fun adoptOpenLifecyclePositions(
        snapshot: FuturesLiveExecutionService.AccountSnapshot,
        now: Instant,
    ): Int {
        var adopted = 0
        lifecycleStateRepository.loadAll().forEach { lifecycleState ->
            val position =
                snapshot.positions.firstOrNull {
                    symbolsMatch(it.symbol, lifecycleState.symbol) && it.positionAmt != 0.0
                } ?: return@forEach
            if (!sideMatches(lifecycleState, position)) {
                logSideMismatch(lifecycleState, position)
                return@forEach
            }
            if (saveGuardianStateIfNeeded(lifecycleState, now)) {
                adopted += 1
            }
        }
        if (adopted > 0) {
            BotLogger.info("POSITION_GUARDIAN adopted open lifecycle positions: count=$adopted")
        }
        return adopted
    }

    private fun saveGuardianStateIfNeeded(
        lifecycleState: FuturesLifecycleState,
        now: Instant,
    ): Boolean {
        val existing = guardianStateRepository.load(lifecycleState.trackId, lifecycleState.symbol)
        if (existing != null && existing.status == PositionGuardianStatus.ACTIVE) return false
        val shouldAdopt =
            existing == null ||
                existing.status != PositionGuardianStatus.ERROR_COOLDOWN ||
                existing.openedAt != lifecycleState.openedAt
        if (!shouldAdopt) return false
        val stopPrice =
            lifecycleState.suggestedStopPrice
                ?: lifecycleState.preTp1ProfitLockStopPrice
        val guardianState =
            PositionGuardianState(
                guardianId =
                    listOf(
                        lifecycleState.trackId,
                        lifecycleState.symbol,
                        "lifecycle",
                        lifecycleState.openedAt.toString(),
                    ).joinToString(separator = "#"),
                trackId = lifecycleState.trackId,
                symbol = lifecycleState.symbol,
                side = lifecycleState.side,
                entryPrice = lifecycleState.entryPrice,
                quantity = kotlin.math.abs(lifecycleState.quantity),
                openedAt = lifecycleState.openedAt,
                currentStopPrice = stopPrice,
                lastSubmittedStopPrice = stopPrice,
                bestFavorablePrice = lifecycleState.bestFavorablePrice,
                status = PositionGuardianStatus.ACTIVE,
                updatedAt = now,
            )
        guardianStateRepository.save(guardianState)
        BotLogger.info(
            "POSITION_GUARDIAN adopted lifecycle state: guardianId=${guardianState.guardianId}, " +
                "track=${guardianState.trackId}, symbol=${guardianState.symbol}, side=${guardianState.side}, " +
                "entry=${guardianState.entryPrice}, qty=${guardianState.quantity}, stop=${stopPrice ?: "unknown"}",
        )
        return true
    }

    private fun sideMatches(
        lifecycleState: FuturesLifecycleState,
        position: FuturesLiveExecutionService.PositionSnapshot,
    ): Boolean =
        when (lifecycleState.side.uppercase()) {
            "LONG" -> position.positionAmt > 0.0
            "SHORT" -> position.positionAmt < 0.0
            else -> false
        }

    private fun logSideMismatch(
        lifecycleState: FuturesLifecycleState,
        position: FuturesLiveExecutionService.PositionSnapshot,
    ) {
        BotLogger.info(
            "POSITION_GUARDIAN lifecycle adoption skipped side mismatch: " +
                "track=${lifecycleState.trackId}, symbol=${lifecycleState.symbol}, " +
                "lifecycleSide=${lifecycleState.side}, positionAmt=${position.positionAmt}",
        )
    }

    private fun symbolsMatch(
        positionSymbol: String,
        lifecycleSymbol: String,
    ): Boolean =
        positionSymbol.equals(lifecycleSymbol, ignoreCase = true) ||
            normalizeSymbol(positionSymbol) == normalizeSymbol(lifecycleSymbol)

    private fun normalizeSymbol(symbol: String): String =
        symbol
            .uppercase()
            .replace("-", "")
            .replace("_", "")
            .removeSuffix("PERPINTX")
            .removeSuffix("PERP")
            .removeSuffix("USDC")
            .removeSuffix("USD")
            .removeSuffix("EUR")
}
