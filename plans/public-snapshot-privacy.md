# Public Snapshot Privacy

## Goal
Prepare a public snapshot without account-specific historical details.

## Context and current behavior
Some test fixtures and a manual research order probe contained values derived from a private account. The probe supplied a default size when one was not specified.

## Desired behavior
Use synthetic test fixtures and require an explicit size when invoking the manual order probe.

## Non-goals
Change production execution, risk policies, or deployment behavior.

## Design approach and affected files
Replace account-derived test values with synthetic values and remove historical commentary. In `ResearchCarryPerpOrderProbeMain.kt`, require an explicit `baseSize` argument rather than embedding a historic size.

## Implementation plan
1. Sanitize account-derived data and comments in the public snapshot.
2. Require the probe size argument and update its examples.
3. Run tests, formatting and static analysis.

## Testing and backtest plan
Run unit tests, research tests, ktlint and detekt. No strategy or risk logic changes are intended.

## Rollback plan
Revert the public snapshot changes; restoring a probe default would reintroduce an implicit live-order size and should be evaluated separately.

## Open questions
None.

## Progress log
- [x] Sanitize identified private details.
- [x] Require explicit probe size.
- [x] Complete validation: unit and research tests, ktlint, and detekt. Detekt runs in warn-first mode.

## Decision log
- 2026-12-06 - Require an explicit size rather than publish an account-derived default or choose a new implicit live-order size.
