# AGENTS.md

## 1) Project Overview

This repository is a Kotlin-based adaptive trading and research system with three operational paths:

- **Live execution** (real exchange interaction)
- **Dry-run / shadow execution** (decision and execution simulation without order submission)
- **Backtest/research execution** (historical replay and parameter evaluation)

The codebase supports spot and futures workflows, including venue-specific integrations (e.g., Coinbase INTX PERP), with shared decision/risk foundations and mode-specific safeguards.

---

## 2) Architecture Conventions

Use the existing package structure and keep responsibilities clear:

- `strategy`: Signal generation logic from market context and indicators.
- `regime`: Market regime classification and regime-oriented context.
- `risk`: Exposure/risk gating, policy shaping, cooldowns, and risk approvals/rejections.
- `execution`: Order intent construction, lifecycle handling, and exchange submission orchestration.
- `persistence`: Repositories for decisions, intents, lifecycle state, reconciliation baselines, portfolio state.
- `portfolio`: Portfolio accounting/simulation policies and position/exposure helpers.
- `market` / market data providers: Candle/snapshot providers and venue-aware data adapters.
- `exchange` (venue integrations): API clients and schema adapters for exchange-specific requests/responses.
- `backtest` / runners: Historical simulation, sweeps, reports, and research tooling.
- `logging` / telemetry surfaces: Structured decision/execution attribution and diagnostics.

Prefer extending existing modules over introducing new top-level folders unless there is a clear ownership boundary.

---

## 3) Layer Boundaries

Enforce these boundaries:

- **Exchange adapters/clients** must not contain strategy or risk intelligence.
- **Risk engine/policy** must not perform exchange API concerns.
- **Strategy** must not submit orders directly.
- **Lifecycle logic** (e.g., close-first futures behavior) must remain separate from normal signal generation.
- **Backtest and live paths** should share core behavior where practical, while keeping execution side effects and safety controls strictly separated.

If a change requires crossing boundaries, introduce an interface seam rather than merging responsibilities.

---

## 4) Coding Standards (Kotlin)

- Use explicit, domain-meaningful names.
- Favor small, focused classes/functions over monolithic “god” objects.
- Prefer immutable data structures and copy-based updates.
- Avoid hidden side effects and implicit global state coupling.
- Keep behavior config-driven where possible.
- Avoid hardcoded thresholds; if unavoidable, centralize as constants and document rationale.
- Maintain consistency with existing local idioms before introducing new patterns.

---

## 5) Config Conventions

When adding new config/env controls:

- Use clear uppercase env names grouped by domain (e.g., `FUTURES_*`, `RISK_*`, `COINBASE_*`).
- Add defaults deliberately and document unsafe/strict defaults.
- Parse and validate in `ConfigLoader` with explicit failure messages.
- Add new config fields to typed config models (avoid stringly-typed access scattered in code).
- Include startup logging of effective values for new operational knobs (without logging secrets).

No silent behavior changes via hidden defaults.

---

## 6) Logging and Telemetry Standards

Major decision layers must be attributable in logs/telemetry:

- signal produced
- signal modified/overridden
- signal blocked/skipped
- risk rejection reason
- policy/regime adjustment details
- lifecycle exit reason
- venue/exchange rejection reason

Logs should be actionable, compact, and stable enough for dashboards/grep-based diagnostics.

---

## 7) Testing and Research Standards

Behavioral changes should include evidence:

- relevant unit/integration test updates
- backtest coverage for decision/risk/execution behavior changes
- baseline vs candidate comparison outputs
- rejection/failure diagnostics where applicable
- robustness checks across more than one market window

Do not promote changes based on a single favorable run.

---

## 8) Live Safety Standards

Live execution changes must be:

- config-gated
- dry-run/shadow validated first
- observable via logs/telemetry
- rollback-friendly (fast disable path)
- compatible with kill switch and trading flags

Never bypass global safety controls.

---

## 9) Futures-Specific Engineering Conventions

- Lifecycle exits must be **close-first**.
- Prevent accidental position flips in the same cycle unless explicitly enabled by design.
- Use `reduce-only`/`close-only` semantics where venue/API supports them.
- Keep lifecycle close intent distinct from normal entry intent.
- Persist sufficient lifecycle state for cold starts/restarts.
- Treat live exchange snapshot as source of truth for current position state.

---

## 10) Anti-Patterns to Avoid

- Duplicating risk logic inside exchange adapters.
- Introducing uninstrumented behavior in live path.
- Accidentally mixing live-only and backtest-only logic.
- Optimizing solely for headline PnL while ignoring drawdown, costs, and trade quality.
- Silent default/config changes without visibility.
- Large architectural rewrites without scoped specs and migration steps.

---

## Change Workflow (Recommended)

For non-trivial changes:

1. Define scope and affected layers.
2. Add/adjust config gates first.
3. Implement with boundary discipline.
4. Add tests + research evidence.
5. Run lint/static/test/build checks.
6. Validate observability (decision/risk/execution attribution).
7. Deploy with rollback path ready.

## Validation Requirements

After any implementation, refactor, or behavior change:

- Run ktlint checks and formatting validation.
- Run detekt static analysis.
- Fix introduced violations where practical.
- Do not introduce new detekt suppressions unless explicitly justified.
- Prefer improving clarity over suppressing warnings.

Recommended commands:

./gradlew ktlintCheck
./gradlew detekt

For formatting when needed:

./gradlew ktlintFormat

---

## ExecPlan Workflow

Use an **ExecPlan** for any of the following:

- large refactor
- architecture migration
- futures lifecycle change
- risk-engine change
- execution-path change
- persistence change
- behavior-changing research implementation

Before implementation, create/update a plan file using the standard ExecPlan format in `docs/PLANS.md`, keep progress updated during execution, and close the plan with final decisions + rollback notes.
