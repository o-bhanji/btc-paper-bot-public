# Codebase Cleanup Map

Status: cleanup planning, no behavior changes

This document separates active runtime code from research-only code so future cleanup can be done safely.

## Active Runtime Path

These pieces are part of the deployed paper Lambda path and should not be removed casually:

* `bot/BotRunner.kt`
* `lambda/LambdaHandler.kt`
* `market/BinanceClient.kt`
* `indicators/IndicatorCalculator.kt`
* `regime/RegimeDetector.kt`
* `strategy/StrategyEngine.kt`
* `strategy/StrategyRouter.kt`
* `strategy/RangeStrategy.kt`
* `strategy/TrendUpStrategy.kt`
* `strategy/TrendDownStrategy.kt`
* `strategy/HighVolatilityStrategy.kt`
* `strategy/TrendCampaignTracker.kt`
* `risk/RiskEngine.kt`
* `portfolio/PaperPortfolioService.kt`
* `persistence/*Repository.kt`
* `performance/CloudPerformanceReportService.kt`

Current deployed mode:

```text
C02 paper canary enabled
real Binance execution disabled
paper portfolio only
```

## Research-Only Or Historical Experiment Code

These are useful for audit/research, but are not the primary deployed runtime path:

* `position/PositionManager.kt`
* `position/PositionDecision.kt`
* `backtest/BacktestParameterSweepRunner.kt`
* `BacktestParameterSweepMain.kt`
* `backtest/TrendEpisodeTracker.kt`
* `backtest/TrendEpisodeAnalytics.kt`
* trend episode config fields in `AppConfig`
* older trend-up retention config fields from V1.8-V1.10

Do not delete these until we intentionally retire the related Gradle task, tests, and documentation.

## Safe Cleanup Already Done

Generated/local files are ignored:

* Gradle build output
* local paper portfolio file
* local decision history file
* Terraform local state/plan files

## Suggested Cleanup Order

1. Leave active C02 canary code untouched while the canary is running.
2. Keep historical docs intact.
3. Retire old experiment code one branch at a time.
4. After each removal, run:

```bash
./gradlew test
./gradlew runBacktestSuite
```

5. Only deploy after a clean test/backtest pass and a clear rollback path.

## First Candidate For Future Removal

The cleanest future deletion candidate is the V1.5 position-rebalancing branch:

* `position/PositionManager.kt`
* `position/PositionDecision.kt`
* related `positionRebalancingEnabled` config
* related tests and backtest parameters

Reason:

V1.5 was useful diagnostically, but it did not become the selected research path. C02 campaign state replaced it as the leading experiment direction.

Do not remove it during active C02 canary startup unless we specifically choose to retire that historical backtest path.
