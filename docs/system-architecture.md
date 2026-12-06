# System Architecture

This Kotlin/JVM system supports paper trading, historical research and exchange integration. The runtime loads typed configuration, fetches market data, generates signals, applies risk policies and coordinates execution.

## Architecture diagram

![Trading and research architecture](system-architecture.svg)

[Open the full-size SVG](system-architecture.svg) to zoom in. Solid arrows show the main direction of control; dashed arrows represent optional or shared support. The diagram is conceptual: not every runner uses every repository or adapter.

The main boundaries are:

- `strategy` and `regime`: market signals and context.
- `risk`: exposure checks and policy gates.
- `execution`: order intents, futures lifecycle and exchange submission.
- `exchange`: venue clients and request/response adapters.
- `persistence`: repositories for state, decisions and attribution.
- `portfolio`: portfolio accounting and simulation.
- `src/research`: research runners and historical analysis.

Live execution can submit real orders. Runtime settings, persistence, exchange credentials and deployment infrastructure require independent configuration and validation. Public source does not include a deployment configuration.

The local `config.json` selects paper mode, local persistence, trading disabled and the kill switch enabled; environment variables and profiles can override these settings.

## Execution paths

- **Paper and dry run:** evaluate decisions with simulated portfolio behavior and without private order submission.
- **Futures live:** applies configured safety gates and coordinates order intents, venue execution, lifecycle exits and protective stops. The position guardian is a separate monitor for open futures positions.
- **Backtest and research:** run historical replay and analysis using shared core behavior where practical. Shadow evaluation produces optional decision telemetry alongside the runtime path.
- **Funding carry:** a separate runner manages funding and hedge legs. The source includes Coinbase and Deribit gateway components; inclusion does not imply a venue is available, deployed or live.

Historical plans in `docs/` may mention Binance; those documents describe earlier work, not the current source integrations.
