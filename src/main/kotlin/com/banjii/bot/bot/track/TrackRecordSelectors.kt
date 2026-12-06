package com.banjii.bot.bot.track

import com.banjii.bot.model.DecisionRecord
import com.banjii.bot.model.ExecutionMode
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.model.OrderIntentStatus
import com.banjii.bot.model.TradeSignal
import com.banjii.bot.persistence.OrderIntentRepository
import com.banjii.bot.strategy.TrendEpisodeReasons

object TrackRecordSelectors {
    fun latestApprovedTrendCampaignBuy(records: List<DecisionRecord>): DecisionRecord? =
        records.lastOrNull { isApprovedTrendCampaignBuy(it) }

    fun latestApprovedBuy(records: List<DecisionRecord>): DecisionRecord? =
        records.lastOrNull { it.tradeSignal == TradeSignal.WOULD_BUY.name && it.riskApproved }

    fun latestApprovedTrendUpBuy(records: List<DecisionRecord>): DecisionRecord? =
        records.lastOrNull {
            it.tradeSignal == TradeSignal.WOULD_BUY.name &&
                it.riskApproved &&
                it.marketRegime == MarketRegime.TREND_UP.name
        }

    fun latestApprovedSell(records: List<DecisionRecord>): DecisionRecord? =
        records.lastOrNull { it.tradeSignal == TradeSignal.WOULD_SELL.name && it.riskApproved }

    fun cooldownRecords(
        records: List<DecisionRecord>,
        executionMode: ExecutionMode,
        symbol: String,
        orderIntentRepository: OrderIntentRepository,
    ): List<DecisionRecord> {
        val symbolRecords = records.filter { it.symbol == symbol }

        if (executionMode == ExecutionMode.PAPER || executionMode == ExecutionMode.DRY_RUN) {
            return symbolRecords
        }

        val successfulDecisionTimestamps =
            orderIntentRepository.findAll(symbol)
                .asSequence()
                .filter { it.executionMode == executionMode }
                .filter { it.status == OrderIntentStatus.FILLED || it.status == OrderIntentStatus.PARTIALLY_FILLED }
                .map { it.sourceDecisionTimestamp }
                .toSet()

        return symbolRecords.filter { it.timestamp in successfulDecisionTimestamps }
    }

    fun isApprovedTrendCampaignBuy(record: DecisionRecord): Boolean =
        record.marketRegime == MarketRegime.TREND_UP.name &&
            record.tradeSignal == TradeSignal.WOULD_BUY.name &&
            record.riskApproved &&
            record.strategyReason == TrendEpisodeReasons.CAMPAIGN_INITIAL_ACCUMULATION
}
