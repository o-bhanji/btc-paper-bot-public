# C02 Safety-First Architecture Cleanup Plan

## Purpose
Keep behavior stable while improving codebase boundaries and long-term maintainability. No strategy math changes, no execution-mode changes, and no report metric changes are part of this phase.

## Scope
- Preserve C02 and V1.2 behavior exactly.
- Paper-mode remains the default runtime.
- Refactor boundaries only (package organization, signatures, typed config) with compatibility in mind.
- Keep deployment safety and rollback options intact.

## Guiding Principles
- Small, reversible changes.
- No behavior change unless explicitly requested.
- Prefer package re-layout over rewriting strategy internals.
- Keep tests green and maintainable throughout.
- Avoid large one-shot edits.

## Phase 1 — Execution boundary split (highest priority)
**Objective:** Make `execution/` responsibilities explicit and reduce coupling without changing runtime behavior.

### Tasks
1. Introduce execution sub-packages/subfolders:
   - `execution/intent/` for intent creation/lifecycle orchestration.
   - `execution/executor/` for concrete execution backends.
   - `execution/reconciliation/` for pre-trade/runtime balance reconciliation.
2. Move/alias (or wrap) existing execution classes into clearer modules while preserving public behavior.
3. Keep method contracts stable where possible.

### Candidate classes
- Intent/re-use path: `TestnetOrderIntentExecutionService`, `LiveOrderIntentExecutionService`
- Reconciliation path: `BalanceReconciliationService`, `TestnetPreTradeReconciliationGuard`, `LivePreTradeReconciliationGuard`
- Execution backend abstraction now lives directly in intent/reconciliation flow; dedicated `execution/executor/` abstraction was not needed and has been removed.

### Success criteria
- Behavior unchanged for paper mode and C02 canary.
- No change in trading frequency, risk decisions, or report metrics.
- Existing canary report and shadow report still run.

### Status
- ✅ Implemented in-code folder split:
  - `execution/intent/` (`LiveOrderIntentExecutionService`, `TestnetOrderIntentExecutionService`)
  - `execution/reconciliation/` (reconciliation helpers and guards, balance sources)
- ✅ Updated `BotRunner` and `TestnetReconciliationMain` imports to new packages.
- ✅ Moved execution tests to matching packages:
  - `src/test/kotlin/com/banjii/bot/execution/intent/`
  - `src/test/kotlin/com/banjii/bot/execution/reconciliation/`
- ✅ Removed now-unused `execution/executor/` classes (`TradeExecutor`, `BinanceTradeExecutor`) to avoid dead abstractions.
- ⏸️ No behavior changes or logic edits in this phase.

---

## Phase 2 — RiskEngine API cleanup
**Objective:** Reduce parameter complexity while preserving logic.

### Tasks
1. Add typed context/config objects for risk validation:
   - `RiskValidationContext`
   - `RiskConfig`/`RiskThresholdConfig` split if useful
2. Refactor:
   - from `validate(signal, ..., many args)`
   - to `validate(signal, context, config)`
3. Keep decision output shape and rejection reasons unchanged.

### Status
- ✅ Risk validation now accepts a typed `RiskValidationContext` + `RiskEngineConfig`.
- ✅ Existing callsites keep compatibility through overload wiring.
- ✅ Decision reasons and core logic unchanged.

### Success criteria
- Same signal outcomes on identical inputs.
- No changes to existing rejection semantics.
- No C02 threshold edits.

### Status
- ✅ Completed.

---

## Phase 3 — Config group decomposition
**Objective:** Reduce `AppConfig` sprawl and improve clarity.

### Tasks
1. Introduce typed sections gradually:
   - `StrategyConfig`
   - `RiskConfig`
   - `CampaignConfig`
   - `ExecutionConfig`
   - `ShadowConfig`
   - `ReportingConfig`
   - `BinanceConfig`
2. Keep `ConfigLoader` backwards-compatible so existing env vars still parse.
3. Add minimal migration notes for old/new field naming where needed.

### Success criteria
- No breaking env-var behavior.
- Cleaner callsites over time, no flag regressions.

### Status
- ✅ Partially complete:
  - `StrategyConfig`, `ExecutionConfig`, `TradingCostConfig`, `CampaignConfig`, and `ShadowConfig` are introduced and mapped from `AppConfig`.
  - `ConfigLoader` still uses `AppConfig` as the primary config envelope for backwards compatibility.
  - `ReportingConfig` is now introduced and used by canary report window/threshold reporting parameters.
- ✅ Added `RiskConfig` and wired it through `AppConfig.riskConfig()`, with `riskEngineConfig()` delegating for compatibility.
- ✅ Remaining work for this phase:
  - ✅ `BinanceConfig` is introduced (`BinanceConfig.kt`) and is now used via `AppConfig.binanceConfig()`.
    - `BinanceConfig` is consumed in runtime paths via `ConfigLoader` + `binanceConfig()` access.
    - `ConfigLoader` still preserves env compatibility by reading existing API-related variables into `AppConfig` as a stable migration path.
- ✅ Phase 3 is now complete.

---

## Phase 4 — Package layout hardening (non-functional)
**Objective:** Optional readability improvement only after Phases 1–3 are stable.

### Tasks
- Consider splitting `market/` into:
  - market-data concerns (e.g., `BinanceClient`)
  - execution/exchange concerns (execution clients)
- Do not force rename until behavior is fully stable.

### Success criteria
- No new cross-boundary dependencies.
- No runtime behavior changes.

### Status
- ✅ Completed.
- ✅ Moved execution/private exchange classes to new package `com.banjii.bot.exchange`:
  - `BinanceExecutionClient` (interface + DTOs)
  - `BinanceExecutionClientFactory`
  - `BinanceSignedRequestSigner`
  - `BinanceTestnetExecutionClient`
  - `BinanceLiveExecutionClient`
  - `DisabledBinanceExecutionClient`
  - `BinanceApi` (shared Binance endpoint constants)
- ✅ Updated callsites to import exchange package for execution/private-path clients.
- ✅ Updated unit tests:
  - Moved exchange unit tests to `src/test/kotlin/com/banjii/bot/exchange`.
- ✅ `BinanceClient` now depends on `com.banjii.bot.exchange.BinanceApi` for endpoint constants.
- ✅ Build remains green: `./gradlew test`.

---

## Guardrails
- Do not alter:
  - C02 campaign logic
  - risk thresholds
  - kill-switch semantics
  - execution enablement defaults
  - report logic outputs
- Do not enable live execution until explicit approval.

## Validation checklist
For each phase, run at least:
- `./gradlew test`
- `./gradlew runCanaryMonitoringReport -PwindowHours=240`
- `./gradlew runCloudPerformanceReport`
- `./gradlew runShadowComparisonReport`
- `./gradlew runTestnetConnectivityCheck`

If any command fails, pause and fix before continuing to next phase.

## Rollout approach
- One phase at a time.
- Commit each completed phase separately.
- Keep a short “before/after” note per phase for traceability.

## Decision log (for next sessions)
- Track: started, blocked, reverted, passed.
- Record any unexpected coupling discovered.
