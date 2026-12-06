# Config Improvement Plan

This document describes how we will improve configuration ergonomics and safety without breaking current runtime behavior.

## Goals

- Reduce operational mistakes from missing/misaligned env vars.
- Make local/report commands short and repeatable.
- Keep strong typed config classes.
- Preserve production compatibility while migrating incrementally.

## Non-Goals

- No sudden removal of existing env-var support.
- No immediate replacement of Terraform/Lambda environment wiring.
- No secrets committed to repository files.

## Current Pain Points

- Large number of required env vars for local/report tasks.
- Runtime defaults and mode assumptions are spread across many settings.
- Difficult to quickly verify which source produced final runtime config.
- High cognitive overhead during live operations.

## Proposed Design

### 1) Keep typed config classes, but group by domain

- `MarketConfig`
- `ExecutionConfig`
- `RiskConfig`
- `CampaignConfig`
- `ReportingConfig`
- `PersistenceConfig`

`AppConfig` remains a top-level aggregate.

### 2) Add profile-based config source (non-secret)

Introduce profile files for common workflows (example names):

- `config/profiles/local-paper.json`
- `config/profiles/local-live-report.json`
- `config/profiles/lambda-live.json` (non-secret defaults only)

Each profile carries non-sensitive defaults. Secrets still come from env/Secrets Manager.

### 3) Preserve env vars as override layer

Resolution order:

1. Built-in defaults
2. Selected profile file
3. Environment variables (highest priority)

This keeps production behavior unchanged and allows phased migration.

### 4) Mode-aware validation

After config resolution, run strict validation by `EXECUTION_MODE`:

- `LIVE`: requires live execution key refs, reconciliation requirements, and live-specific thresholds.
- `BINANCE_TESTNET`: requires testnet credentials and testnet mode gates.
- `PAPER`: can skip execution credentials.
- Report-only commands may use relaxed execution constraints.

### 5) Startup config provenance

Log a sanitized startup summary including:

- selected profile (if any)
- execution mode
- validation mode
- key feature toggles

Never log secrets.

## Migration Phases

### Phase 1 (safe foundation)

- Add profile loader and merge logic.
- Keep current env behavior fully functional.
- Add provenance logging.

### Phase 2 (validation hardening)

- Add mode-specific validation rules.
- Add clear error messages with actionable fixes.

### Phase 3 (command simplification)

- Update Gradle run tasks/docs to use `-Pprofile=<name>` for local/report flows.
- Keep env-only path for CI/Lambda.

### Phase 4 (cleanup)

- Remove duplicated parsing paths.
- Consolidate env key mapping in one place.
- Add tests for profile/env merge and validation.

## Testing Strategy

- Unit tests:
  - profile parsing
  - merge precedence
  - mode validations
- Smoke checks:
  - `runLivePerformanceReport`
  - `runTestnetPerformanceReport`
  - `runCloudPerformanceReport`
- Regression checks for live path with current Lambda env model.

## Risks and Mitigations

- Risk: behavior drift in live mode.
  - Mitigation: env overrides remain highest priority; add snapshot logs and targeted tests.
- Risk: profile misuse in production.
  - Mitigation: production entrypoints keep explicit env-based configuration path.
- Risk: hidden default changes.
  - Mitigation: explicit profile docs + validation output.

## Deliverables

1. Profile loader + merge engine.
2. Domain-grouped config composition.
3. Mode-aware validation rules.
4. Updated runbook examples.
5. Test coverage for precedence and validation.

## Checkpoint Status (2026-05-14)

Completed:

- YAML profile support added via `CONFIG_PROFILE`.
- Merge precedence implemented: profile defaults, then env overrides.
- Initial profile file added:
  - `config/profiles/local-live-report.yml`
- Mode-aware validation added in `ConfigLoader`:
  - `LIVE`
  - `BINANCE_TESTNET`
  - `PAPER` / `DRY_RUN`
- Validation test coverage added:
  - `src/test/kotlin/com/banjii/bot/config/ConfigLoaderValidationTest.kt`

Still pending:

- Split `ConfigLoader` into separate classes/components (`ProfileLoader`, `ConfigValidator`, `ConfigMerge`, etc.).
- Add more profile presets (`local-paper`, `local-testnet-report`, optional `local-backtest`).
- Add richer config provenance logging (source/profile visibility at startup).
- Expand test coverage for profile/env precedence edge cases.

Newly completed since checkpoint:

- `ConfigLoader` refactored into smaller internal domain loaders (`loadCoreConfig`, `loadExecutionAndExchangeConfig`, `loadRiskAndStrategyConfig`, etc.) while preserving behavior.
- Gradle `JavaExec` tasks now bridge `-Pprofile=<name>` to `CONFIG_PROFILE` automatically, so command-line profile usage is shorter and consistent.

## Example Future Usage

Local report flow:

```bash
./gradlew runLivePerformanceReport -Pprofile=local-live-report
```

Production/Lambda:

- Continue using Terraform-provided env vars + Secrets Manager.
