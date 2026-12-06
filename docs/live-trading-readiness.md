# Live Trading Readiness

Status: planning and scaffolding only, no real Binance execution

## Current Position

The bot remains paper-only.

* no real Binance order placement
* no real money exposure
* C02 canary is still paper mode
* execution mode + kill switch flags are already present in config and reports

## Readiness Phases

### Phase 1 - Safe Scaffolding (now)

Goal: prepare architecture with zero behavior change to paper trading.

Checklist:

* keep `EXECUTION_MODE=PAPER` as default
* keep `TRADING_ENABLED=false`
* keep `KILL_SWITCH_ENABLED=true`
* maintain `OrderIntent` model lifecycle for approved decisions
* expose intent attribution in reports

Pass gate:

* no change in paper trade behavior
* test suite green
* canary/cloud reports stable

### Phase 2 - Private API Integration (still not live)

Goal: add Binance private API plumbing behind mode flags.

Checklist:

* signed client for account and order endpoints
* testnet/live endpoint routing by mode
* symbol filter checks (`exchangeInfo`) before submit
* idempotent `clientOrderId` generation

Pass gate:

* integration works in test environment without enabling live mode

### Phase 3 - Testnet Operational Validation

Goal: run end-to-end trade submission on Binance testnet only.

Checklist:

* submit / status / cancel flows
* reconciliation with remote balances
* intent status transitions (`CREATED -> SUBMITTED -> FILLED/FAILED`)
* alerting and report stability

Pass gate:

* stable testnet run over multiple days without persistence gaps

### Phase 4 - Controls Audit

Goal: prove operational safety.

Checklist:

* kill switch tested
* fast rollback tested
* hard limits enforced (max order, max trades/day, daily loss, exposure)
* CloudWatch + DynamoDB error handling verified

Pass gate:

* all emergency controls validated in drills

### Phase 5 - Live Go/No-Go Review

Goal: final decision point, not automatic deployment.

Checklist:

* paper + canary + testnet evidence reviewed together
* execution realism assumptions documented
* rollback runbook confirmed

Pass gate:

* explicit human approval to switch to `LIVE`

## Required Flags By Mode

Paper default:

```text
EXECUTION_MODE=PAPER
TRADING_ENABLED=false
KILL_SWITCH_ENABLED=true
```

Future testnet integration:

```text
EXECUTION_MODE=BINANCE_TESTNET
TRADING_ENABLED=true
KILL_SWITCH_ENABLED=false
```

Future live (only after review):

```text
EXECUTION_MODE=LIVE
TRADING_ENABLED=true
KILL_SWITCH_ENABLED=false
```

## Current Scope Boundaries

Not in scope yet:

* real Binance execution
* live API secret rollout
* leverage/margin/futures
* automated capital scaling

This keeps the project safe while we build readiness incrementally.
