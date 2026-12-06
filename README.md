# btc-paper-bot

A Kotlin/JVM system for crypto trading research, paper execution, and Coinbase perpetual futures execution. It includes market data, strategy and risk policies, position lifecycle management, persistence, and historical research tools.

**Live execution can submit real orders.** Review the configuration and safety controls before connecting exchange credentials or deploying infrastructure.

## Architecture

![Trading and research architecture](docs/system-architecture.svg)

[View the full-size application and AWS infrastructure diagrams](docs/system-architecture.md).

## Requirements

- Java 21
- Network access to download Gradle dependencies and retrieve market data
- AWS credentials and exchange credentials only for features that require them

## Local setup

The checked-in `config.json` uses paper execution, local persistence, trading disabled, and the kill switch enabled. Environment variables and profiles can override configuration; check them before running. Never commit credentials, Terraform state, or local account data.

```bash
./gradlew run
```

## Tests and checks

```bash
./gradlew test
./gradlew ktlintCheck
./gradlew detekt
```

## AWS deployment

`./gradlew buildLambdaZip` builds the Lambda artifact under `build/distributions/`. Deployment configuration is not included in this public snapshot. Read the [architecture guide](docs/system-architecture.md) before adapting it for your environment.

Some documents under `docs/` record historical implementations and may not describe the current deployment.

## License

[MIT](LICENSE).
