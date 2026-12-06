# ExecPlan Guide

This document defines the standard planning format for non-trivial engineering changes.

Use an ExecPlan before implementation for:

- large refactors
- architecture migrations
- futures lifecycle changes
- risk-engine changes
- execution-path changes
- persistence changes
- behavior-changing research implementations

## Location and Naming

- Store plans in `plans/`.
- File name format: `plans/<short-kebab-topic>.md`
- One major initiative per plan file.

## ExecPlan Template

```md
# <Plan Title>

## Goal
<What outcome we want>

## Context
<Relevant background and constraints>

## Current Behavior
<How it works today>

## Desired Behavior
<How it should work after completion>

## Non-Goals
<Explicitly out of scope items>

## Design Approach
<High-level architecture and key design decisions>

## Affected Files/Modules
<List package boundaries, modules, and likely files>

## Step-by-Step Implementation Plan
1. <Step 1>
2. <Step 2>
3. <Step 3>

## Testing/Backtest Plan
<Unit/integration/backtest comparisons and acceptance criteria>

## Rollback Plan
<How to quickly disable/revert safely>

## Open Questions
- <Question 1>
- <Question 2>

## Progress Log
- [ ] <Milestone 1>
- [ ] <Milestone 2>
- [ ] <Milestone 3>

## Decision Log
- <Date> - <Decision> - <Why>
```

## Execution Rules

- Do not start implementation before goal, scope, and rollback are clear.
- Update `Progress Log` as work proceeds.
- Record meaningful design tradeoffs in `Decision Log`.
- Keep plan and implementation commits aligned (no hidden scope expansion).
- If scope changes materially, amend the plan first.

