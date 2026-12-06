# Coinbase Integration Plan (Phased, Low-Risk)

## Objective
Integrate Coinbase as a second supported exchange adapter without disrupting current Binance live operations.

## Current Baseline
- Production flow: Binance LIVE (BTC/EUR single-symbol).
- Architecture: exchange execution client + reconciliation + intent pipeline.
- Priority: reliability, deterministic reconciliation, conservative rollout.

## Non-Goals (Initial)
- No immediate full cutover from Binance.
- No simultaneous multi-exchange order routing at launch.
- No leverage/derivatives scope.
- No strategy behavior changes (C02 logic unchanged).

## Phase 0 - Contract Readiness
1. Confirm current exchange interface boundaries are adapter-friendly:
   - account snapshot
   - symbol trading rules
   - market order submit
   - order status
   - open orders
2. Add explicit capability flags if needed (e.g., quote-order support differences).

Deliverable:
- Interface compatibility checklist and any small contract adjustments.

## Phase 1 - Read-Only Coinbase Adapter
1. Add Coinbase API client for:
   - account balances
   - product metadata / trading increments
   - ticker/candle retrieval (if needed by current flow)
2. Add config support:
   - `COINBASE_API_KEY`
   - `COINBASE_API_SECRET`
   - `COINBASE_PASSPHRASE` (if required by chosen Coinbase API flavor)
   - execution mode selector extension (e.g. `COINBASE_PAPER`/`COINBASE_LIVE` later)
3. Add read-only diagnostics command:
   - connectivity check
   - balance snapshot
   - product rules snapshot for `BTCEUR`

Gates:
- Connectivity stable across repeated runs.
- Parsed balances and rules validated against raw API responses.

## Phase 2 - Reconciliation Shadow Path
1. Implement Coinbase-compatible reconciliation source using same baseline model.
2. Add bootstrap + reconciliation check commands for Coinbase (read-only/no trading).
3. Verify baseline upsert + drift calculations against manual checks.

Gates:
- Reconciliation passes consistently for unchanged balances.
- External deposit workflow documented and verified.

## Phase 3 - Execution Adapter (Disabled by Default)
1. Implement Coinbase execution client adapter:
   - normalize quantity/notional using Coinbase increments/min size rules.
   - order submission + status polling.
2. Reuse shared order normalization patterns where possible.
3. Add intent-service tests mirroring Binance test coverage (buy/sell precision, min notional, status transitions).

Gates:
- Full unit test parity for execution path.
- No regressions in existing Binance tests.
- No production flag enabled yet.

## Phase 4 - Shadow Live Validation (No Real Orders)
1. Run bot in Coinbase mode with trading disabled.
2. Persist decisions/intents in shadow context only.
3. Compare expected behavior against Binance production decisions.

Gates:
- Strategy decisions consistent for same market inputs.
- Reconciliation remains stable.
- No unexpected adapter exceptions.

## Phase 5 - Tiny Live Rollout
1. Enable Coinbase live execution for very small notional only.
2. Tight operational guardrails:
   - kill switch ready
   - reconciliation must pass before execution
   - max daily trade count cap
3. Observe for fixed validation window (e.g., 2-4 weeks).

Gates:
- Zero critical execution failures.
- Reconciliation drift within tolerance.
- Operational runbook proven.

## Phase 6 - Decision Point
Options after successful tiny rollout:
- Keep Binance primary, Coinbase as fallback.
- Dual deployment by environment (not same strategy account path).
- Evaluate controlled multi-venue routing later (separate project).

## Risk Controls
- One variable change per rollout step.
- Mandatory rollback path at each phase.
- Separate credentials/secrets per environment.
- Logging and failure classification parity with Binance path.

## Suggested Implementation Order (Code)
1. Config + mode enums/extensions.
2. Coinbase read-only API client.
3. Connectivity + rules CLI checks.
4. Reconciliation bootstrap/check path.
5. Execution adapter + tests.
6. Shadow runtime integration.
7. Tiny live enablement flags.

## Exit Criteria
- Coinbase adapter is production-safe behind flags.
- Existing Binance production behavior unchanged.
- Coinbase can run read-only, reconcile, and execute tiny live trades reliably.
