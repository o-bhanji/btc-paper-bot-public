package com.banjii.bot.backtest

import com.banjii.bot.config.FuturesTpSlConfig
import com.banjii.bot.config.FuturesTpSlMode
import com.banjii.bot.execution.futures.FuturesTpSlPolicyEngine
import com.banjii.bot.model.MarketRegime
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll

class FuturesExitReplayHarnessTest {
    private val harness = FuturesExitReplayHarness()

    /** The values actually deployed in infra/lambda.tf, not library defaults. */
    private val deployedConfig =
        FuturesTpSlConfig(
            enabled = true,
            mode = FuturesTpSlMode.RUNNER_ONLY,
            tp1TriggerPercent = 1.2,
            partialTpFractionPercent = 50.0,
            preTp1ProfitLockTriggerPercent = 0.30,
            preTp1ProfitLockStopOffsetPercent = 0.08,
            rangeDriftContinuationPreTp1ProfitLockEnabled = true,
            rangeDriftContinuationPreTp1ProfitLockTriggerPercent = 0.30,
            rangeDriftReversalPreTp1ProfitLockEnabled = true,
            rangeDriftReversalPreTp1ProfitLockTriggerPercent = 0.30,
            rangeDriftPreRunnerProfitLockEnabled = true,
            rangeDriftPreRunnerProfitLockTriggerPercent = 0.60,
            rangeDriftPreRunnerProfitLockStopPercent = 0.25,
        )

    private fun longEntry(bias: String? = null) =
        FuturesExitReplayHarness.Entry(
            side = FuturesTpSlPolicyEngine.Side.LONG,
            regime = MarketRegime.RANGE,
            entryPrice = 100.0,
            positionSize = 1.0,
            initialStopPercent = 0.9,
            entryRangeBias = bias,
        )

    @Test
    fun `a trade that only falls exits at the initial stop`() {
        val result = harness.replay(longEntry(), listOf(99.8, 99.5, 99.2, 99.0), deployedConfig)

        assertAll(
            { assertThat(result.exitReason).isEqualTo("initial-stop") },
            { assertThat(result.exitPrice).isEqualTo(99.1) },
            { assertThat(result.pnlPercent).isCloseTo(-0.9, org.assertj.core.data.Offset.offset(1e-9)) },
            { assertThat(result.runnerProtectionActivated).isFalse() },
        )
    }

    @Test
    fun `reaching the protection trigger locks the stop just above entry`() {
        // Up through +0.30%, then back down. RUNNER_ONLY arms protection at +0.30% and parks the
        // stop at entry +0.08%, so the trade must exit there rather than at the initial stop.
        val prices = listOf(100.1, 100.25, 100.35, 100.2, 100.05, 99.9)

        val result = harness.replay(longEntry(), prices, deployedConfig)

        assertAll(
            { assertThat(result.runnerProtectionActivated).isTrue() },
            { assertThat(result.exitPrice).isCloseTo(100.08, org.assertj.core.data.Offset.offset(1e-9)) },
            { assertThat(result.pnlPercent).isCloseTo(0.08, org.assertj.core.data.Offset.offset(1e-9)) },
        )
    }

    @Test
    fun `protection does not arm below the trigger`() {
        val prices = listOf(100.1, 100.2, 100.29, 100.0, 99.5, 99.05)

        val result = harness.replay(longEntry(), prices, deployedConfig)

        assertAll(
            { assertThat(result.runnerProtectionActivated).isFalse() },
            { assertThat(result.exitReason).isEqualTo("initial-stop") },
        )
    }

    @Test
    fun `the stop never loosens once it has ratcheted`() {
        // A deep dip after protection arms must not drag the stop back down to the initial one.
        val prices = listOf(100.4, 100.6, 100.2, 100.5, 100.09)

        val result = harness.replay(longEntry(), prices, deployedConfig)

        assertThat(result.exitPrice).isGreaterThanOrEqualTo(100.08)
    }

    @Test
    fun `shorts mirror longs`() {
        val entry =
            FuturesExitReplayHarness.Entry(
                side = FuturesTpSlPolicyEngine.Side.SHORT,
                regime = MarketRegime.RANGE,
                entryPrice = 100.0,
                positionSize = 1.0,
                initialStopPercent = 0.9,
            )
        // Favourable for a short means price falling.
        val prices = listOf(99.9, 99.75, 99.65, 99.8, 99.95, 100.1)

        val result = harness.replay(entry, prices, deployedConfig)

        assertAll(
            { assertThat(result.runnerProtectionActivated).isTrue() },
            { assertThat(result.exitPrice).isCloseTo(99.92, org.assertj.core.data.Offset.offset(1e-9)) },
            // A short's return is entry/exit - 1, so an 0.08% stop offset yields marginally more
            // than 0.08%. The asymmetry is real, not rounding, so the tolerance allows for it.
            { assertThat(result.pnlPercent).isCloseTo(0.0801, org.assertj.core.data.Offset.offset(1e-4)) },
        )
    }

    @Test
    fun `a series that ends before any stop is hit reports never-exited`() {
        val result = harness.replay(longEntry(), listOf(100.05, 100.1, 100.15), deployedConfig)

        assertAll(
            { assertThat(result.exitReason).isEqualTo("never-exited") },
            { assertThat(result.exitPrice).isEqualTo(100.15) },
        )
    }

    @Test
    fun `best favorable move is tracked from the peak not the exit`() {
        val prices = listOf(100.5, 101.0, 100.4, 100.09)

        val result = harness.replay(longEntry(), prices, deployedConfig)

        assertThat(result.bestFavorablePercent).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-9))
    }

    @Test
    fun `the mirrored reason strings still match what the engine emits`() {
        // The harness duplicates these because they live in a private companion. If the live path
        // renames one, the harness would silently stop threading state - so assert on real output.
        val recommendation =
            FuturesTpSlPolicyEngine().evaluate(
                FuturesTpSlPolicyEngine.Input(
                    side = FuturesTpSlPolicyEngine.Side.LONG,
                    regime = MarketRegime.RANGE,
                    entryPrice = 100.0,
                    latestPrice = 100.4,
                    positionSize = 1.0,
                    minExecutableSize = null,
                    state = FuturesTpSlPolicyEngine.State(bestFavorablePrice = 100.4),
                    config = deployedConfig,
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        assertThat((recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate).reason)
            .isEqualTo(FuturesExitReplayHarness.RUNNER_ONLY_PROTECTION_REASON)
    }

    @Test
    fun `pre-tp1 lock reason is emitted when not in runner-only mode`() {
        val recommendation =
            FuturesTpSlPolicyEngine().evaluate(
                FuturesTpSlPolicyEngine.Input(
                    side = FuturesTpSlPolicyEngine.Side.LONG,
                    regime = MarketRegime.RANGE,
                    entryPrice = 100.0,
                    latestPrice = 100.4,
                    positionSize = 1.0,
                    minExecutableSize = null,
                    state = FuturesTpSlPolicyEngine.State(bestFavorablePrice = 100.4),
                    config =
                        deployedConfig.copy(
                            mode = FuturesTpSlMode.PARTIAL_TP,
                            preTp1ProfitLockEnabled = true,
                            tp1TriggerPercent = 5.0,
                        ),
                ),
            )

        assertThat((recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate).reason)
            .isEqualTo(FuturesExitReplayHarness.PRE_TP1_PROFIT_LOCK_REASON)
    }

    @Test
    fun `a disabled config never exits early`() {
        // Price must actually breach the 0.9% initial stop at 99.10 for this to prove anything:
        // with the engine disabled no protection arms, so the initial stop is the only exit.
        val result = harness.replay(longEntry(), listOf(100.4, 100.1, 99.5, 99.0), deployedConfig.copy(enabled = false))

        assertAll(
            { assertThat(result.exitReason).isEqualTo("initial-stop") },
            { assertThat(result.runnerProtectionActivated).isFalse() },
            { assertThat(result.exitPrice).isCloseTo(99.1, org.assertj.core.data.Offset.offset(1e-9)) },
        )
    }
}
