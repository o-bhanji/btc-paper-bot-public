plugins {
    kotlin("jvm") version "2.0.21"
    application
    id("io.gitlab.arturbosch.detekt") version "1.23.8"
    id("org.jlleitschuh.gradle.ktlint") version "12.1.1"
}

group = "com.banjii"
version = "0.1.0"

kotlin {
    jvmToolchain(21)
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        freeCompilerArgs.add("-Xcontext-receivers")
    }
}

application {
    mainClass.set("com.banjii.bot.MainKt")
}

sourceSets {
    // Analysis scripts, not the system. They compile and keep their gradle tasks, but they are not in
    // `main`, so `buildLambdaZip` stops shipping 12,345 lines of research to every Lambda.
    create("research") {
        compileClasspath += sourceSets["main"].output + configurations["runtimeClasspath"]
        runtimeClasspath += output + sourceSets["main"].output + configurations["runtimeClasspath"]
    }
}

dependencies {
    implementation(kotlin("stdlib"))
    implementation("tools.jackson.module:jackson-module-kotlin:3.0.1")
    implementation("tools.jackson.dataformat:jackson-dataformat-yaml:3.0.1")
    implementation("com.amazonaws:aws-lambda-java-core:1.2.3")
    implementation("org.bouncycastle:bcprov-jdk18on:1.78")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78")
    implementation(platform("software.amazon.awssdk:bom:2.25.69"))
    implementation("software.amazon.awssdk:dynamodb")
    implementation("software.amazon.awssdk:sqs")
    runtimeOnly("org.slf4j:slf4j-nop:1.7.36")

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testImplementation("org.assertj:assertj-core:3.26.3")

    // Research code gets tests too. A study whose instrument is untested is a study you cannot read.
    "researchImplementation"("org.junit.jupiter:junit-jupiter:5.11.4")
}

tasks.test {
    useJUnitPlatform()
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    ignoreFailures = true
    config.setFrom(files("config/detekt/detekt.yml"))
    baseline = file("config/detekt/baseline.xml")
}

tasks.register<Test>("researchTest") {
    group = "verification"
    description = "Unit tests for research instruments, which live outside the shipped source set."

    testClassesDirs = sourceSets["research"].output.classesDirs
    classpath = sourceSets["research"].runtimeClasspath
    useJUnitPlatform()
}

tasks.register("qualityCheck") {
    group = "verification"
    description = "Runs core quality checks (tests + detekt) in warn-first mode. Ktlint runs separately."
    dependsOn("test", "researchTest", "detekt")
}

tasks.withType<JavaExec>().configureEach {
    doFirst {
        val profile = project.findProperty("profile")?.toString()?.trim()
        if (!profile.isNullOrEmpty() && environment["CONFIG_PROFILE"] == null) {
            environment("CONFIG_PROFILE", profile)
        }
    }
}

tasks.register<Zip>("buildLambdaZip") {
    group = "distribution"
    description = "Builds a Lambda deployment ZIP with application classes and runtime dependencies."

    archiveFileName.set("btc-paper-bot-lambda.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))

    dependsOn(tasks.named("classes"))

    into("lib") {
        from(configurations.runtimeClasspath)
    }

    from(sourceSets["main"].output)
}

tasks.register<JavaExec>("runPerformanceReport") {
    group = "application"
    description = "Prints a dry-run performance report from decision-history.jsonl."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.PerformanceMainKt")
}

tasks.register<JavaExec>("runFuturesExitFidelity") {
    group = "application"
    description = "Replays real round trips through the deployed futures exit path and reports fidelity."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.FuturesExitFidelityMain")
}

tasks.register<JavaExec>("runResearchAcceptance") {
    group = "application"
    description = "Acceptance test for the rebuilt research primitives: contamination and market-neutral P&L."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchAcceptanceMain")
}

tasks.register<JavaExec>("runResearchHoldTrajectory") {
    group = "application"
    description = "Where inside each hold a trade stands against the market: entry edge or exit give-back."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchHoldTrajectoryMain")
}

tasks.register<JavaExec>("runResearchBaselines") {
    group = "application"
    description = "Compares the bot against long-same-windows, buy-and-hold, and not trading at all."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchBaselineComparisonMain")
}

tasks.register<JavaExec>("runResearchRegimeConditionality") {
    group = "application"
    description = "Regresses the bot's period returns on the market's: how much is beta, how much alpha."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchRegimeConditionalityMain")
}

tasks.register<JavaExec>("runResearchRangeBias") {
    group = "application"
    description = "Do the three range-bias buckets differ, and is the gate permitting the worst one?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchRangeBiasMain")
}

tasks.register<JavaExec>("runResearchFeatureScreen") {
    group = "application"
    description = "Pre-registered screen of 72h drift and range width against the decision rule."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchFeatureScreenMain")
}

tasks.register<JavaExec>("runResearchRealTripFeature") {
    group = "application"
    description = "Tests 72h drift at entry against the realised P&L of trades that really happened."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchRealTripFeatureMain")
}

tasks.register<JavaExec>("runResearchHoldingPeriod") {
    group = "application"
    description = "Would the bot's real entries have done better held longer? 2h to 72h, market-neutral."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchHoldingPeriodMain")
}

tasks.register<JavaExec>("runResearchCrossAssetStrength") {
    group = "application"
    description = "Does the strongest asset keep outperforming? Buy strongest, sell weakest."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCrossAssetStrengthMain")
}

tasks.register<JavaExec>("runResearchVerdictScreen") {
    group = "application"
    description = "Does the V3 verdict keep better candidates than it discards?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchVerdictScreenMain")
}

tasks.register<JavaExec>("runResearchPassiveFill") {
    group = "application"
    description = "Would a resting limit order have filled instead of crossing the spread?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchPassiveFillMain")
}

tasks.register<JavaExec>("runCloudPerformanceReport") {
    group = "application"
    description = "Prints a cloud performance report using the configured decision repository."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.CloudPerformanceMainKt")
    doFirst {
        listOf("strategyVersion", "experimentName", "fromTimestamp").forEach { propertyName ->
            project.findProperty(propertyName)?.toString()?.let { propertyValue ->
                systemProperty(propertyName, propertyValue)
            }
        }
    }
}

tasks.register<JavaExec>("runPaperPerformanceReport") {
    group = "application"
    description = "Prints a PAPER-mode performance report with mode-isolated filtering."

    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.banjii.bot.performance.mode.paper.PaperPerformanceMainKt")
    doFirst {
        listOf("strategyVersion", "experimentName", "fromTimestamp").forEach { propertyName ->
            project.findProperty(propertyName)?.toString()?.let { propertyValue ->
                systemProperty(propertyName, propertyValue)
            }
        }
    }
}

tasks.register<JavaExec>("runLivePerformanceReport") {
    group = "application"
    description = "Prints a LIVE-mode performance report with mode-isolated filtering."

    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.banjii.bot.performance.mode.live.LivePerformanceMainKt")
    doFirst {
        listOf("strategyVersion", "experimentName", "fromTimestamp").forEach { propertyName ->
            project.findProperty(propertyName)?.toString()?.let { propertyValue ->
                systemProperty(propertyName, propertyValue)
            }
        }
    }
}

tasks.register<JavaExec>("runCanaryMonitoringReport") {
    group = "application"
    description = "Prints a focused C02 paper-canary monitoring report from DynamoDB."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.CanaryMonitoringMainKt")
    doFirst {
        project.findProperty("windowHours")?.toString()?.let { propertyValue ->
            systemProperty("windowHours", propertyValue)
        }
    }
}

tasks.register<JavaExec>("runFuturesPerformanceReport") {
    group = "application"
    description = "Prints a standalone FUTURES_LIVE performance report."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.FuturesPerformanceMainKt")
}

tasks.register<JavaExec>("bootstrapCoinbaseFuturesBaseline") {
    group = "application"
    description = "Captures and stores reconciliation baseline for Coinbase INTX perp futures (FUTURES_LIVE mode)."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.CoinbaseFuturesReconciliationBootstrapMainKt")
}

tasks.register<JavaExec>("runCoinbaseFeeTierCheck") {
    group = "application"
    description = "Read-only: reports the account's maker and taker fee rates."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.CoinbaseFeeTierCheckMainKt")
}

tasks.register<JavaExec>("runResearchRegimeWindow") {
    group = "application"
    description = "Read-only: what the 5h regime detector can see, against wider windows and a slope term."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchRegimeWindowMain")
    doFirst {
        project.findProperty("fromTimestamp")?.toString()?.let { systemProperty("fromTimestamp", it) }
    }
}

tasks.register<JavaExec>("runResearchRegimeSeparation") {
    group = "application"
    description = "Read-only: pre-registered test of whether a wider regime window carries directional information."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchRegimeSeparationMain")
    doFirst {
        project.findProperty("fromTimestamp")?.toString()?.let { systemProperty("fromTimestamp", it) }
        project.findProperty("toTimestamp")?.toString()?.let { systemProperty("toTimestamp", it) }
    }
}

tasks.register<JavaExec>("runEquityCurve") {
    group = "application"
    description = "Read-only: the account's daily equity curve, with suspected transfers excluded from P&L."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.EquityCurveMainKt")
}

tasks.register<JavaExec>("runRealExecutionCostGap") {
    group = "application"
    description = "Read-only: which recorded orders have no cost row, and whether they actually filled."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.RealExecutionCostGapMain")
}

tasks.register<JavaExec>("runCoinbaseAccountValueCheck") {
    group = "application"
    description = "Read-only: the account's actual value and open positions, straight from the venue."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.CoinbaseAccountValueCheckMainKt")
}

tasks.register<JavaExec>("runCoinbaseBestQuoteCheck") {
    group = "application"
    description = "Read-only: prints live top of book and spread for the traded perps."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.CoinbaseBestQuoteCheckMainKt")
}

tasks.register<JavaExec>("runResearchPostOnlyExit") {
    group = "application"
    description = "Read-only: would a resting exit have filled, and what would waiting have cost?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchPostOnlyExitMainKt")
}

tasks.register<JavaExec>("runResearchCrossSectionalSpread") {
    group = "application"
    description = "Read-only: is the strongest-minus-weakest perp spread bigger than two round trips of fees?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCrossSectionalSpreadMainKt")
}

tasks.register<JavaExec>("runResearchExposureTiming") {
    group = "application"
    description = "Read-only: permutation test of whether the bot is exposed at better-than-random moments."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchExposureTimingMainKt")
}

tasks.register<JavaExec>("runResearchShortNeutrality") {
    group = "application"
    description = "Read-only: does the short book earn anything the market was not already handing it?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchShortNeutralityMainKt")
}

tasks.register<JavaExec>("runResearchPostExitRecovery") {
    group = "application"
    description = "Read-only: after the rules close a trade, does price keep going the trade's way?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchPostExitRecoveryMainKt")
}

tasks.register<JavaExec>("runResearchVenueOpenStops") {
    group = "application"
    description = "Read-only: what protective stop is actually resting on the venue, per product."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchVenueOpenStopsMainKt")
}

tasks.register<JavaExec>("runResearchEntryVolume") {
    group = "application"
    description = "Read-only: pre-registered test of whether relative volume at entry predicts outcome."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchEntryVolumeMainKt")
}

tasks.register<JavaExec>("runResearchMarketStructure") {
    group = "application"
    description = "Read-only: pre-registered test of funding, open interest and basis against realised outcomes."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchMarketStructureMainKt")
}

tasks.register<JavaExec>("runResearchStopOvershoot") {
    group = "application"
    description = "Read-only: what protective stops actually cost when they fire, from venue fills."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchStopOvershootMainKt")
}

tasks.register<JavaExec>("runResearchEntryVolatility") {
    group = "application"
    description = "Read-only: pre-registered test of whether entry volatility predicts realised outcome."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchEntryVolatilityMainKt")
}

tasks.register<JavaExec>("runVolatilityThresholdCalibration") {
    group = "application"
    description = "Read-only: where each asset's 5h range sits, and the volatility threshold that matches it."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.VolatilityThresholdCalibrationMainKt")
    environment("DAYS_BACK", (project.findProperty("daysBack") as String?) ?: "30")
}

tasks.register<JavaExec>("runPositionGiveback") {
    group = "application"
    description = "How much of a favourable move each closed position gave back before it exited."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.PositionGivebackReportMainKt")
}

tasks.register<JavaExec>("runVenueRealizedPnl") {
    group = "application"
    description = "Read-only: realised P&L per closed position, rebuilt from the venue's own fills."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.VenueRealizedPnlMainKt")
}

tasks.register<JavaExec>("runCoinbaseOrderHistoryCheck") {
    group = "application"
    description = "Read-only: every order the venue recorded for a product, when local records disagree."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.CoinbaseOrderHistoryCheckMainKt")
}

tasks.register<JavaExec>("runCoinbaseAttachedBracketProbe") {
    group = "application"
    description = "SUBMITS ONE REAL ORDER: verifies an attached bracket on a GTD post-only limit order."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.CoinbaseAttachedBracketProbeMain")
}

tasks.register<JavaExec>("runCoinbaseReadOnlyCheck") {
    group = "application"
    description = "Runs a Coinbase read-only check using key permissions and brokerage accounts endpoints."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.CoinbaseReadOnlyCheckMainKt")
}

tasks.register<JavaExec>("runCoinbaseDerivativesReadOnlyCheck") {
    group = "application"
    description = "Checks Coinbase derivatives/futures eligibility by scanning visible brokerage product ids."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.CoinbaseDerivativesReadOnlyCheckMainKt")
}

tasks.register<JavaExec>("runCoinbaseCdeReadOnlyCheck") {
    group = "application"
    description = "Runs a Coinbase CDE/FairX read-only check against /rest/block-trade with CB-ACCESS headers."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.CoinbaseCdeReadOnlyCheckMainKt")
}

tasks.register<JavaExec>("runOrderIntentStatusBackfill") {
    group = "application"
    description = "Backfills historical order intent status from real execution costs. Defaults to dry-run."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.OrderIntentStatusBackfillMainKt")
    doFirst {
        listOf("symbol", "dryRun").forEach { propertyName ->
            project.findProperty(propertyName)?.toString()?.let { propertyValue ->
                systemProperty(propertyName, propertyValue)
            }
        }
    }
}

tasks.register<JavaExec>("runResearchFundingDispersion") {
    group = "application"
    description = "Read-only: is there enough spread in perp funding rates to rank on at all?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchFundingDispersionMainKt")
}

tasks.register<JavaExec>("runResearchFundingHistoryBackfill") {
    group = "application"
    description = "Read-only: download hourly funding and mark-price history for the perp universe."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchFundingHistoryBackfillMainKt")
}

tasks.register<JavaExec>("runResearchDailyVolumeBackfill") {
    group = "application"
    description = "Read-only: download daily traded notional per perp for point-in-time liquidity."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchDailyVolumeBackfillMainKt")
}

tasks.register<JavaExec>("runResearchFundingDiagnostics") {
    group = "application"
    description = "Read-only: autocorrelation, break-even borrow, and delisted-coin funding behaviour."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchFundingDiagnosticsMainKt")
}

tasks.register<JavaExec>("runResearchSpotHedgedCarry") {
    group = "application"
    description = "Read-only: measure self-collateralised spot-hedged funding carry against its criteria."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchSpotHedgedCarryMainKt")
}

tasks.register<JavaExec>("runResearchFundingHistoryTableDump") {
    group = "application"
    description = "Read-only: dump the perp funding universe table back to the JSONL studies read."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchFundingHistoryTableDumpMainKt")
}

tasks.register<JavaExec>("runResearchCarryQualityTier") {
    group = "application"
    description = "Read-only: where the timed carry rule earns by coin quality, and the delisting share."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryQualityTierMainKt")
}

tasks.register<JavaExec>("runResearchFundingCarry") {
    group = "application"
    description = "Read-only: test the pre-registered funding-carry cross-section against its criteria."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchFundingCarryMainKt")
}

tasks.register<JavaExec>("runResearchFundingMomentum") {
    group = "application"
    description = "Read-only: blind pre-registered funding-momentum harvest, train then one holdout."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchFundingMomentumMainKt")
}

tasks.register<JavaExec>("runResearchFundingHistoryTableLoad") {
    group = "application"
    description = "Loads backfilled funding history into the perp funding universe table."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchFundingHistoryTableLoadMainKt")
}

tasks.register<JavaExec>("runResearchFundingSignalMonitor") {
    group = "application"
    description = "Read-only: which self-collateralised hedges the momentum rule wants open now."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchFundingSignalMonitorMainKt")
}

tasks.register<JavaExec>("runResearchCarryVenueState") {
    group = "application"
    description = "Read-only: venue-derived phase for every carry coin, plus where capital sits."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryVenueStateMainKt")
}

tasks.register<JavaExec>("runResearchDeribitAuthProbe") {
    group = "application"
    description = "Read-only: does this account's CDP key authenticate against the Deribit gateway yet?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchDeribitAuthProbeMainKt")
}

tasks.register<JavaExec>("runResearchCarryDelistingSeverity") {
    group = "application"
    description = "Read-only: what it cost to hold a carry position when the perpetual was delisted."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryDelistingSeverityMainKt")
}

tasks.register<JavaExec>("runResearchCarryPreflight") {
    group = "application"
    description = "Read-only: can the two carry keys trade and transfer? Run before setting CARRY_LIVE."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryPreflightMainKt")
}

tasks.register<JavaExec>("runResearchCarryDelisting") {
    group = "application"
    description = "Pre-registered: does the filter advantage survive including delisted contracts?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryDelistingMainKt")
    maxHeapSize = "6g"
}

tasks.register<JavaExec>("runResearchTrendClassifier") {
    group = "application"
    description = "Step 2: does TrendClassifier separate forward returns out of sample?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchTrendClassifierMainKt")
}

tasks.register<JavaExec>("runResearchEntryGateBaseline") {
    group = "application"
    description = "What the bot would do with no entry-confidence layer at all: the missing baseline."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchEntryGateBaselineMainKt")
    maxHeapSize = "4g"
}

tasks.register<JavaExec>("runResearchVolumeAnomaly") {
    group = "application"
    description = "Pre-registered: does an unusual-volume bar predict a move worth trading?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchVolumeAnomalyMainKt")
}

tasks.register<JavaExec>("runResearchDecisionLiveness") {
    group = "application"
    description = "Which decision-layer components actually vary? Step 1 of the decision-layer rebuild."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchDecisionLivenessMainKt")
    maxHeapSize = "4g"
}

tasks.register<JavaExec>("runResearchCarryLiquidBand") {
    group = "application"
    description = "Pre-registered: does picking coins by recent funding beat holding cash?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryLiquidBandMainKt")
    maxHeapSize = "6g"
}

tasks.register<JavaExec>("runResearchCarryExecutability") {
    group = "application"
    description = "Pre-registered: at what account size does the carry advantage stop existing?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryExecutabilityMainKt")
    maxHeapSize = "6g"
}

tasks.register<JavaExec>("runResearchCarryFilterRisk") {
    group = "application"
    description = "Pre-registered: does the collateral-filter result survive ex-ante capital and delisting costs?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryFilterRiskMainKt")
    maxHeapSize = "4g"
}

tasks.register<JavaExec>("runResearchCarryCollateralFilter") {
    group = "application"
    description = "Pre-registered: what the collateral-eligibility filter costs over the archived year."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryCollateralFilterMainKt")
    maxHeapSize = "4g"
}

tasks.register<JavaExec>("runResearchVenueComparison") {
    group = "application"
    description = "Pre-registered: does Kraken's wider universe beat Coinbase's cheaper fees?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchVenueComparisonMainKt")
    maxHeapSize = "8g"
}

tasks.register<JavaExec>("runResearchCarryUniverseBreadth") {
    group = "application"
    description = "Pre-registered: does a wider candidate pool improve the top three?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryUniverseBreadthMainKt")
    maxHeapSize = "4g"
}

tasks.register<JavaExec>("runResearchCarryFixedHold") {
    group = "application"
    description = "Pre-registered: does a fixed hold beat exiting when funding decays?"

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryFixedHoldMainKt")
    maxHeapSize = "4g"
}

tasks.register<JavaExec>("runResearchCoinbaseGetProbe") {
    group = "application"
    description = "Read-only: signs a GET to any Coinbase path and prints the response. Takes paths as args."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCoinbaseGetProbeMainKt")
}

tasks.register<JavaExec>("runResearchCarryCollateral") {
    group = "application"
    description = "Read-only: what each asset in the Perpetuals portfolio counts for as collateral."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryCollateralMainKt")
}

tasks.register<JavaExec>("runResearchCarryPnl") {
    group = "application"
    description = "Read-only: what an open carry position has earned, split into funding, fees and basis."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryPnlMainKt")
}

tasks.register<JavaExec>("runResearchCarryPerpOrderProbe") {
    group = "application"
    description = "Submits one perp order and prints the venue's full response. Preview by default."

    classpath = sourceSets["research"].runtimeClasspath
    mainClass.set("com.banjii.bot.ResearchCarryPerpOrderProbeMainKt")
}
