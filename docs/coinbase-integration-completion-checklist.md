# Coinbase Integration Completion Checklist

## Purpose
This document tracks Coinbase integration status and the remaining implementation steps,
using Binance execution patterns as the reference standard.

---

## Current Status

### Completed
- [x] Coinbase credentials + base URL wiring in config and infra
- [x] Coinbase JWT signer and authenticated REST client setup
- [x] Read-only client endpoints for:
  - key permissions
  - accounts
  - product rules
  - INTX portfolio
  - INTX positions
- [x] Futures live provider wiring in `BotRunner` (`COINBASE_PERP_INTX`)
- [x] Create order client for market IOC quote-size orders
- [x] Futures execution guardrails:
  - executable signal check
  - leverage bounds
  - positive notional
  - estimated margin check
  - min quote-size check
  - risk-approval gate
  - dry-run / submit mode gate
- [x] Canary tuning deployed for trend-stability + router path
- [x] Create-order request parameter spec documented
  - See: `docs/coinbase-create-order-parameter-spec.md`

### Not Yet Completed
- [x] Coinbase execution failure classification (typed, retryability-aware)
- [x] Retry wrapper/backoff for Coinbase order submission
- [x] Coinbase order lifecycle persistence (`CREATED -> SUBMITTED -> terminal`)
- [x] Post-submit order status confirmation/finalization path
- [x] Coinbase-specific reconciliation expected-balance replay + pre-trade guard
- [x] Min-size policy mode support (`SKIP` vs `AUTO_UPSIZE_WITH_RISK_RECHECK`)
- [ ] Extended tests mirroring Binance intent execution/reconciliation depth

---

## Implementation Plan (Execution Order)

### Phase 1: Submission Robustness
- [x] Add `CoinbaseExecutionFailureClassifier`
  - map key Coinbase error patterns to normalized reasons
  - expose `isRetryable(reason)` behavior
- [x] Add retry wrapper around `createMarketOrder` submit
  - bounded attempts
  - exponential backoff
  - log attempt + reason

### Phase 2: Intent Lifecycle
- [x] Introduce Coinbase intent lifecycle inside Coinbase futures execution service
  - persist `CREATED`
  - persist `SUBMITTED` with order id
  - fetch status (`Get Order`)
  - persist terminal state (`FILLED`/`FAILED`) where available
- [x] Integrate lifecycle persistence into runtime orchestration path for Coinbase futures mode

### Phase 3: Reconciliation Parity
- [x] Add Coinbase expected-balance source from intent replay
- [x] Add Coinbase pre-trade reconciliation guard
- [x] Wire reconciliation requirement to Coinbase futures execution mode flags
- [x] Add Coinbase futures baseline bootstrap task (`bootstrapCoinbaseFuturesBaseline`)

### Phase 4: Policy + Safety Expansion
- [x] Add configurable min-size policy mode:
  - default `SKIP` (current behavior)
  - optional `AUTO_UPSIZE_WITH_RISK_RECHECK`
- [ ] Add attached-order/preview fields only if strategy requires them

---

## Validation Checklist

### Code Quality
- [x] `./gradlew compileKotlin`
- [x] `./gradlew ktlintCheck`
- [ ] `./gradlew detekt`

### Functional Tests
- [x] Coinbase order client success path test
- [ ] Coinbase order client rejection path test
- [x] Retry behavior test (retryable vs non-retryable) *(submit + post-submit reconciliation path covered)*
- [x] Intent lifecycle persistence test
- [x] Min-size policy behavior test
- [x] Post-submit reconciliation status mapping test (`FILLED` and `OPEN` paths)
- [x] Reconciliation guard pass/fail tests

### Runtime Verification (Canary)
- [ ] No startup/reconciliation failures
- [ ] No execution exception spikes
- [ ] Trade count in expected canary envelope
- [ ] Exposure remains under configured safety ceiling
- [ ] Rejection reasons dominated by expected gate reasons

---

## Promotion Rules

- Promote to `main` only after:
  1. all validation checklist items are green (or explicitly accepted),
  2. canary observation window passes,
  3. rollback path is clear.
