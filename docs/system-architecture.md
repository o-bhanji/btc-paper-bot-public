# System Architecture

This Kotlin/JVM system supports paper trading, historical research and exchange integration. The runtime loads typed configuration, fetches market data, generates signals, applies risk policies and coordinates execution.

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
