package com.banjii.bot.persistence

import com.banjii.bot.config.AppConfig

class RepositoryFactory {
    fun create(config: AppConfig): Repositories =
        when (config.persistenceMode.uppercase()) {
            "LOCAL" ->
                Repositories(
                    portfolioRepository = LocalPortfolioRepository(),
                    decisionRepository = LocalDecisionRepository(),
                    orderIntentRepository = LocalOrderIntentRepository(),
                    realExecutionCostRepository = LocalRealExecutionCostRepository(),
                    equitySnapshotRepository = NoOpEquitySnapshotRepository(),
                    positionOutcomeRepository = NoOpPositionOutcomeRepository(),
                    futuresFundingRateSnapshotRepository = LocalFuturesFundingRateSnapshotRepository(),
                    reconciliationBaselineRepository = LocalReconciliationBaselineRepository(),
                    futuresLifecycleStateRepository = NoOpFuturesLifecycleStateRepository(),
                    positionGuardianStateRepository = LocalPositionGuardianStateRepository(),
                    entryConfidenceShadowEventRepository = NoOpEntryConfidenceShadowEventRepository(),
                )
            "DYNAMODB" ->
                Repositories(
                    portfolioRepository = DynamoDbPortfolioRepository(),
                    decisionRepository =
                        DynamoDbDecisionRepository(
                            defaultSymbol = config.symbol,
                        ),
                    orderIntentRepository = DynamoDbOrderIntentRepository(),
                    realExecutionCostRepository = DynamoDbRealExecutionCostRepository(),
                    equitySnapshotRepository = DynamoDbEquitySnapshotRepository(),
                    positionOutcomeRepository = DynamoDbPositionOutcomeRepository(),
                    futuresFundingRateSnapshotRepository = DynamoDbFuturesFundingRateSnapshotRepository(),
                    reconciliationBaselineRepository = DynamoDbReconciliationBaselineRepository(),
                    futuresLifecycleStateRepository = DynamoDbFuturesLifecycleStateRepository(),
                    positionGuardianStateRepository = DynamoDbPositionGuardianStateRepository(),
                    entryConfidenceShadowEventRepository =
                        if (config.entryConfidenceShadowPersistEnabled) {
                            DynamoDbEntryConfidenceShadowEventRepository()
                        } else {
                            NoOpEntryConfidenceShadowEventRepository()
                        },
                )
            else -> throw IllegalArgumentException(
                "Unsupported persistenceMode '${config.persistenceMode}'. Supported values are LOCAL and DYNAMODB.",
            )
        }
}

data class Repositories(
    val portfolioRepository: PortfolioRepository,
    val decisionRepository: DecisionRepository,
    val orderIntentRepository: OrderIntentRepository,
    val realExecutionCostRepository: RealExecutionCostRepository,
    val futuresFundingRateSnapshotRepository: FuturesFundingRateSnapshotRepository,
    val reconciliationBaselineRepository: ReconciliationBaselineRepository,
    val futuresLifecycleStateRepository: FuturesLifecycleStateRepository,
    val positionGuardianStateRepository: PositionGuardianStateRepository,
    val entryConfidenceShadowEventRepository: EntryConfidenceShadowEventRepository,
    /** Daily account value from the venue — the only P&L instrument a withdrawal cannot corrupt. */
    val equitySnapshotRepository: EquitySnapshotRepository = NoOpEquitySnapshotRepository(),
    /** One row per closed position, keeping the peak the guardian would otherwise overwrite. */
    val positionOutcomeRepository: PositionOutcomeRepository = NoOpPositionOutcomeRepository(),
)
