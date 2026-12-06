# Coinbase Create Order Parameter Spec

## Scope
This spec defines which request parameters we actively support for:

- `POST /api/v3/brokerage/orders`
- Coinbase INTX PERP futures live execution path
- current order style: market entry using `market_market_ioc` + `quote_size`

---

## Required Now (Implemented)

These parameters are required for our current live futures entry flow and are already submitted.

1. `client_order_id`
   - Source: generated in futures execution service
   - Purpose: idempotency and tracing

2. `product_id`
   - Source: configured symbol (e.g., `BTC-EUR`)
   - Purpose: contract/product selection

3. `side`
   - Source: mapped from strategy signal (`WOULD_BUY` -> `BUY`, `WOULD_SELL` -> `SELL`)
   - Purpose: long/short direction

4. `order_configuration.market_market_ioc.quote_size`
   - Source: notional sizing output from futures sizing/risk path
   - Purpose: market IOC quote-notional order placement

5. `leverage`
   - Source: futures execution config
   - Purpose: leverage selection per order

6. `margin_type`
   - Current value: `CROSS`
   - Purpose: margin mode selection

---

## Optional Later (Not Implemented Yet)

These are valid API parameters, but are intentionally deferred until needed by strategy/operations.

1. `preview_id`
   - Needed when we add preview-before-submit flow.

2. `attached_order_configuration`
   - Needed for exchange-side attached TP/SL behavior.

3. `sor_preference`
   - Only if Coinbase routing behavior requires explicit override.

4. `prediction_metadata`
   - Out of scope for current strategy.

5. `cost_basis_method`
   - Not required for current futures live entry behavior.

6. `retail_portfolio_id` (deprecated)
   - Avoid unless forced by legacy key behavior.

---

## Guardrails

Before submit, request must satisfy:

- executable signal (`BUY` or `SELL`)
- valid positive price
- leverage bounds
- positive target notional
- estimated margin affordability
- product min quote size check
- risk decision approved
- dry-run/submit mode gate

---

## Change Control

When adding any new Coinbase request field:

1. Add it to this spec (`Required Now` or `Optional Later`).
2. Add/adjust model + serialization tests.
3. Add one integration-path test in futures execution service.
4. Confirm no regression in canary safety gates.
