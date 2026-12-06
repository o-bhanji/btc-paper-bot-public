# Futures Position Lifecycle Research Plan

## Goal
Add a futures/PERP-specific position lifecycle layer that is safer than spot-style signal execution, validate in backtests first, and only then consider live rollout.

## Scope Principles
- Futures overlay must be more fragile than spot exposure.
- De-risk/close futures before aggressive spot changes.
- Prefer simple deterministic exits first; avoid TP/SL optimization in phase 1.
- Keep all new behavior behind feature flags.

## Phase 1: Minimal Lifecycle (Backtest-First)
1. Entry metadata capture
   - Record side, entry price, leverage, notional, margin estimate, regime, reason, quality score.
2. Active overlay state
   - Track a single active futures overlay state per track/symbol in runtime.
3. Simple invalidation exits
   - Long exit when regime flips `TREND_DOWN` or downside pressure triggers.
   - Short exit when regime flips `TREND_UP` or trend quality recovery triggers.
   - Optional hard max-loss cap per overlay.
4. Exit reason taxonomy
   - Add machine-readable exit reasons for analytics.

## Phase 2: Overlay-First Coordination
1. Ensure futures overlay gets flattened/de-risked before spot aggressively rotates.
2. Add HIGH_VOL/failed-structure fast-flatten rule.
3. Keep behavior deterministic and testable.

## Phase 3: Backtest Analytics Expansion
1. Add metrics:
   - PnL
   - max drawdown
   - win rate
   - average hold time
   - MAE/MFE
   - exits by reason
   - liquidation-distance proxy
2. Compare baseline vs lifecycle-enabled variants across same periods.

## Phase 4: Optional Protection Enhancements
1. Add simple partial TP policy (optional, conservative defaults).
2. Add exchange-native SL/TP only after lifecycle logic proves stable in backtest.

## Proposed Feature Flags (initial)
- `FUTURES_LIFECYCLE_ENABLED` (default `false`)
- `FUTURES_LIFECYCLE_MAX_LOSS_PERCENT` (default `0.0`, disabled)
- `FUTURES_LIFECYCLE_LONG_INVALIDATION_ON_TREND_DOWN` (default `true`)
- `FUTURES_LIFECYCLE_SHORT_INVALIDATION_ON_TREND_UP` (default `true`)

## Deliverables
1. Plan document (this file).
2. Phase-1 scaffolding in code with no behavioral change when disabled.
3. Unit tests for lifecycle decision predicates.
4. Backtest runner hooks + first comparison report.

## Exit Criteria for Promotion
- Backtests show lower tail risk and improved control of adverse excursions.
- No regression in core execution safety checks.
- Dry-run logs clearly explain lifecycle exits and reasons.
