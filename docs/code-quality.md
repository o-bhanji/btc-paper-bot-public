# Code Quality Workflow

This project uses Detekt for maintainability guidance in a gradual, non-blocking mode.

## Commands

- Run Detekt only:
  - `./gradlew detekt`
- Run tests + Detekt together:
  - `./gradlew qualityCheck`
- Regenerate baseline (when intentionally updating known legacy issues):
  - `./gradlew detektBaseline`

## Current Policy (Warn-First)

- Detekt is configured with `ignoreFailures = true`, so builds are not blocked yet.
- We use a baseline file (`config/detekt/baseline.xml`) to track existing legacy findings.
- New work should avoid adding new Detekt warnings in touched code.

## How To Read Reports

- HTML report:
  - `build/reports/detekt/detekt.html`
- XML report:
  - `build/reports/detekt/detekt.xml`

Start with:
1. Findings in files touched by your branch.
2. High-impact maintainability rules:
   - `LongParameterList`
   - `ComplexMethod`
   - `LargeClass`
   - `TooManyFunctions`
   - `NestedBlockDepth`
   - `MagicNumber`

## Suppress vs Refactor

Prefer refactor when:
- The function/class is actively changing.
- The warning hurts readability or testability.
- The warning appears repeatedly in the same module.

Suppress only when:
- The warning is intentional and local.
- Refactor would increase risk right now.
- You add a short rationale comment.

Example suppression:
```kotlin
@Suppress("LongParameterList") // Required to preserve public API contract for now.
```

## Top 5 Cleanup Targets (Initial Pass)

Based on current Detekt output, start here:

1. `src/main/kotlin/com/banjii/bot/bot/BotRunner.kt`
   - `LongMethod`, `ComplexMethod`, `TooManyFunctions`, long parameter lists.
2. `src/main/kotlin/com/banjii/bot/backtest/BacktestRunner.kt`
   - very large method/complexity + long parameter lists.
3. `src/main/kotlin/com/banjii/bot/backtest/BacktestSuiteRunner.kt`
   - long method + oversized function signature.
4. `src/main/kotlin/com/banjii/bot/config/ConfigLoader.kt`
   - class/function size and complexity concentration.
5. `src/main/kotlin/com/banjii/bot/performance/CloudPerformanceReportService.kt`
   - large report assembly logic and complexity hotspots.

## Guardrail

Maintainability cleanups must not change strategy behavior.
For strategy/risk/execution cleanup:
- keep behavior-preserving refactors only,
- verify with existing tests,
- add focused regression tests before non-trivial extraction.
