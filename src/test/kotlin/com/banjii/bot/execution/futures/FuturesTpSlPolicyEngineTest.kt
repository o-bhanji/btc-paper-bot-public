package com.banjii.bot.execution.futures

import com.banjii.bot.config.FuturesTpSlConfig
import com.banjii.bot.config.FuturesTpSlMode
import com.banjii.bot.model.MarketRegime
import com.banjii.bot.research.RangeNeutralContext
import com.banjii.bot.risk.RangeBias
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.jupiter.api.Test

class FuturesTpSlPolicyEngineTest {
    private val engine = FuturesTpSlPolicyEngine()

    @Test
    fun `returns none when feature is disabled`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(latestPrice = 101.0, config = FuturesTpSlConfig(enabled = false)),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `suggests partial tp once tp1 is reached`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.7,
                    positionSize = 1.0,
                    config = FuturesTpSlConfig(enabled = true),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.PartialTp::class.java)
        val partial = recommendation as FuturesTpSlPolicyEngine.Recommendation.PartialTp
        assertThat(partial.fractionPercent).isEqualTo(40.0)
        assertThat(partial.quantity).isEqualTo(0.4)
    }

    @Test
    fun `skips partial tp when quantity below min size policy`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.7,
                    positionSize = 0.0002,
                    minExecutableSize = 0.0001,
                    config = FuturesTpSlConfig(enabled = true, partialTpFractionPercent = 40.0),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `suggests pre tp1 profit lock before partial tp threshold`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.65,
                    positionSize = 1.0,
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            tp1TriggerPercent = 1.2,
                            preTp1ProfitLockEnabled = true,
                            preTp1ProfitLockTriggerPercent = 0.6,
                            preTp1ProfitLockStopOffsetPercent = 0.0,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        val stopUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate
        assertThat(stopUpdate.stopPrice).isEqualTo(100.0)
        assertThat(stopUpdate.reason).isEqualTo("pre-tp1-profit-lock")
    }

    @Test
    fun `suggests earlier pre tp1 profit lock for lower edge stabilizing range neutral entry`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.36,
                    positionSize = 1.0,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                            entryRangeNeutralContext = RangeNeutralContext.LOWER_EDGE_STABILIZING.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            tp1TriggerPercent = 1.2,
                            preTp1ProfitLockEnabled = true,
                            preTp1ProfitLockTriggerPercent = 0.6,
                            preTp1ProfitLockStopOffsetPercent = 0.08,
                            rangeNeutralPreTp1ProfitLockEnabled = true,
                            rangeNeutralPreTp1ProfitLockTriggerPercent = 0.35,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        val stopUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate
        assertThat(stopUpdate.stopPrice).isCloseTo(100.08, offset(0.0001))
        assertThat(stopUpdate.reason).isEqualTo("pre-tp1-profit-lock")
    }

    @Test
    fun `suggests pre tp1 profit lock when long best favorable crossed trigger but latest price pulled back`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.20,
                    positionSize = 1.0,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            bestFavorablePrice = 100.40,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                            entryRangeNeutralContext = RangeNeutralContext.LOWER_EDGE_STABILIZING.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            tp1TriggerPercent = 1.2,
                            preTp1ProfitLockEnabled = true,
                            preTp1ProfitLockTriggerPercent = 0.6,
                            preTp1ProfitLockStopOffsetPercent = 0.08,
                            rangeNeutralPreTp1ProfitLockEnabled = true,
                            rangeNeutralPreTp1ProfitLockTriggerPercent = 0.35,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        val stopUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate
        assertThat(stopUpdate.stopPrice).isCloseTo(100.08, offset(0.0001))
        assertThat(stopUpdate.reason).isEqualTo("pre-tp1-profit-lock")
    }

    @Test
    fun `suggests pre tp1 profit lock when short best favorable crossed trigger but latest price pulled back`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 100.0,
                    latestPrice = 99.80,
                    positionSize = 1.0,
                    state = FuturesTpSlPolicyEngine.State(bestFavorablePrice = 99.35),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            tp1TriggerPercent = 1.2,
                            preTp1ProfitLockEnabled = true,
                            preTp1ProfitLockTriggerPercent = 0.6,
                            preTp1ProfitLockStopOffsetPercent = 0.08,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        val stopUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate
        assertThat(stopUpdate.stopPrice).isCloseTo(99.92, offset(0.0001))
        assertThat(stopUpdate.reason).isEqualTo("pre-tp1-profit-lock")
        assertThat(stopUpdate.protectionTriggerPercent).isEqualTo(0.6)
        assertThat(stopUpdate.protectionStopOffsetPercent).isEqualTo(0.08)
    }

    @Test
    fun `suggests earlier pre tp1 profit lock for range bearish drift short continuation`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 100.0,
                    latestPrice = 99.59,
                    positionSize = 1.0,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            tp1TriggerPercent = 1.2,
                            preTp1ProfitLockEnabled = true,
                            preTp1ProfitLockTriggerPercent = 0.6,
                            preTp1ProfitLockStopOffsetPercent = 0.08,
                            rangeDriftContinuationPreTp1ProfitLockEnabled = true,
                            rangeDriftContinuationPreTp1ProfitLockTriggerPercent = 0.40,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        val stopUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate
        assertThat(stopUpdate.stopPrice).isCloseTo(99.92, offset(0.0001))
        assertThat(stopUpdate.reason).isEqualTo("pre-tp1-profit-lock")
        assertThat(stopUpdate.protectionTriggerPercent).isEqualTo(0.40)
        assertThat(stopUpdate.protectionStopOffsetPercent).isEqualTo(0.08)
    }

    @Test
    fun `suggests earlier pre tp1 profit lock for range bullish drift long continuation`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.LONG,
                    entryPrice = 100.0,
                    latestPrice = 100.41,
                    positionSize = 1.0,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            entryRangeBias = RangeBias.RANGE_BULLISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            tp1TriggerPercent = 1.2,
                            preTp1ProfitLockEnabled = true,
                            preTp1ProfitLockTriggerPercent = 0.6,
                            preTp1ProfitLockStopOffsetPercent = 0.08,
                            rangeDriftContinuationPreTp1ProfitLockEnabled = true,
                            rangeDriftContinuationPreTp1ProfitLockTriggerPercent = 0.40,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        val stopUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate
        assertThat(stopUpdate.stopPrice).isCloseTo(100.08, offset(0.0001))
        assertThat(stopUpdate.reason).isEqualTo("pre-tp1-profit-lock")
        assertThat(stopUpdate.protectionTriggerPercent).isEqualTo(0.40)
        assertThat(stopUpdate.protectionStopOffsetPercent).isEqualTo(0.08)
    }

    @Test
    fun `does not use earlier range drift continuation lock for counter drift long`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.LONG,
                    entryPrice = 100.0,
                    latestPrice = 100.41,
                    positionSize = 1.0,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            tp1TriggerPercent = 1.2,
                            preTp1ProfitLockEnabled = true,
                            preTp1ProfitLockTriggerPercent = 0.6,
                            rangeDriftContinuationPreTp1ProfitLockEnabled = true,
                            rangeDriftContinuationPreTp1ProfitLockTriggerPercent = 0.40,
                        ),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `suggests earlier pre tp1 profit lock for range bearish drift long reversal`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.LONG,
                    entryPrice = 100.0,
                    latestPrice = 100.36,
                    positionSize = 1.0,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            tp1TriggerPercent = 1.2,
                            preTp1ProfitLockEnabled = true,
                            preTp1ProfitLockTriggerPercent = 0.6,
                            preTp1ProfitLockStopOffsetPercent = 0.08,
                            rangeDriftReversalPreTp1ProfitLockEnabled = true,
                            rangeDriftReversalPreTp1ProfitLockTriggerPercent = 0.35,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        val stopUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate
        assertThat(stopUpdate.stopPrice).isCloseTo(100.08, offset(0.0001))
        assertThat(stopUpdate.reason).isEqualTo("pre-tp1-profit-lock")
        assertThat(stopUpdate.protectionTriggerPercent).isEqualTo(0.35)
        assertThat(stopUpdate.protectionStopOffsetPercent).isEqualTo(0.08)
    }

    @Test
    fun `suggests earlier pre tp1 profit lock for range bullish drift short reversal`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 100.0,
                    latestPrice = 99.64,
                    positionSize = 1.0,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            entryRangeBias = RangeBias.RANGE_BULLISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            tp1TriggerPercent = 1.2,
                            preTp1ProfitLockEnabled = true,
                            preTp1ProfitLockTriggerPercent = 0.6,
                            preTp1ProfitLockStopOffsetPercent = 0.08,
                            rangeDriftReversalPreTp1ProfitLockEnabled = true,
                            rangeDriftReversalPreTp1ProfitLockTriggerPercent = 0.35,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        val stopUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate
        assertThat(stopUpdate.stopPrice).isCloseTo(99.92, offset(0.0001))
        assertThat(stopUpdate.reason).isEqualTo("pre-tp1-profit-lock")
        assertThat(stopUpdate.protectionTriggerPercent).isEqualTo(0.35)
        assertThat(stopUpdate.protectionStopOffsetPercent).isEqualTo(0.08)
    }

    @Test
    fun `does not use earlier range neutral lock for mid range chop`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.36,
                    positionSize = 1.0,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                            entryRangeNeutralContext = RangeNeutralContext.MID_RANGE_CHOP.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            tp1TriggerPercent = 1.2,
                            preTp1ProfitLockEnabled = true,
                            preTp1ProfitLockTriggerPercent = 0.6,
                            rangeNeutralPreTp1ProfitLockEnabled = true,
                            rangeNeutralPreTp1ProfitLockTriggerPercent = 0.35,
                        ),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `partial tp takes priority over pre tp1 profit lock when both thresholds are reached`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.25,
                    positionSize = 1.0,
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            tp1TriggerPercent = 1.2,
                            preTp1ProfitLockEnabled = true,
                            preTp1ProfitLockTriggerPercent = 0.6,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.PartialTp::class.java)
    }

    @Test
    fun `runner only mode emits protection stop instead of partial tp`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.25,
                    positionSize = 1.0,
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                            preTp1ProfitLockTriggerPercent = 0.6,
                            preTp1ProfitLockStopOffsetPercent = 0.0,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        val stopUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate
        assertThat(stopUpdate.stopPrice).isEqualTo(100.0)
        assertThat(stopUpdate.reason).isEqualTo("runner-only-protection")
    }

    @Test
    fun `range long runner trails before full runner threshold`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.85,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.0,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(100.54745, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-runner-trailing")
    }

    @Test
    fun `range short runner trails before full runner threshold`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 100.0,
                    latestPrice = 99.15,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.0,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(99.44745, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-runner-trailing")
    }

    @Test
    fun `range runner does not lock pre runner profit before protection`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.85,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            preTp1ProfitLockActivated = true,
                            suggestedStopPrice = 100.0,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `range runner ignores pre runner lock below threshold`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.45,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.12,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `range long runner pre runner lock never loosens stop`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.85,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.60,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `range short runner pre runner lock never loosens stop`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 100.0,
                    latestPrice = 99.15,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 99.30,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `does not suggest pre tp1 profit lock twice`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.65,
                    state = FuturesTpSlPolicyEngine.State(preTp1ProfitLockActivated = true),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            tp1TriggerPercent = 1.2,
                            preTp1ProfitLockEnabled = true,
                            preTp1ProfitLockTriggerPercent = 0.6,
                        ),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `moves stop to profit lock once tp1 milestone is reached`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.7,
                    state = FuturesTpSlPolicyEngine.State(partialTpTaken = true),
                    config = FuturesTpSlConfig(enabled = true),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        val stopUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate
        assertThat(stopUpdate.stopPrice).isEqualTo(100.05)
    }

    @Test
    fun `moves stop to profit lock when tp1 reached but partial tp skipped for small position`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.7,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            tp1Reached = true,
                            partialTpSkippedSmallPosition = true,
                        ),
                    config = FuturesTpSlConfig(enabled = true),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        val stopUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate
        assertThat(stopUpdate.stopPrice).isEqualTo(100.05)
        assertThat(stopUpdate.reason).isEqualTo("profit-lock-after-small-position-tp1")
    }

    @Test
    fun `suggests trailing only in allowed trend regime`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.2,
                    regime = MarketRegime.TREND_UP,
                    state = FuturesTpSlPolicyEngine.State(partialTpTaken = true, stopMovedToProfitLock = true),
                    config = FuturesTpSlConfig(enabled = true),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(100.9976, offset(0.000001))
    }

    @Test
    fun `long trailing ratchets upward when stop improves enough`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.2,
                    regime = MarketRegime.TREND_UP,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            partialTpTaken = true,
                            stopMovedToProfitLock = true,
                            suggestedStopPrice = 100.80,
                        ),
                    config = FuturesTpSlConfig(enabled = true),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(100.9976, offset(0.000001))
    }

    @Test
    fun `runner protection milestone unlocks trailing after profit lock`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.2,
                    regime = MarketRegime.TREND_UP,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            stopMovedToProfitLock = true,
                            suggestedStopPrice = 100.80,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
    }

    @Test
    fun `profit lock does not loosen an already trailed runner stop`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.3,
                    regime = MarketRegime.TREND_UP,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            stopMovedToProfitLock = false,
                            suggestedStopPrice = 100.90,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                            profitLockStopPercent = 0.05,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(101.0974, offset(0.000001))
    }

    @Test
    fun `long trailing ignores tiny improvements`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.2,
                    regime = MarketRegime.TREND_UP,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            partialTpTaken = true,
                            stopMovedToProfitLock = true,
                            suggestedStopPrice = 100.95,
                        ),
                    config = FuturesTpSlConfig(enabled = true),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `long trailing never loosens stop`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.2,
                    regime = MarketRegime.TREND_UP,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            partialTpTaken = true,
                            stopMovedToProfitLock = true,
                            suggestedStopPrice = 101.10,
                        ),
                    config = FuturesTpSlConfig(enabled = true),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `short trailing ratchets downward when stop improves enough`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 100.0,
                    latestPrice = 98.8,
                    regime = MarketRegime.TREND_DOWN,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            partialTpTaken = true,
                            stopMovedToProfitLock = true,
                            suggestedStopPrice = 99.20,
                        ),
                    config = FuturesTpSlConfig(enabled = true),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(98.9976, offset(0.000001))
    }

    @Test
    fun `short trailing ignores tiny improvements`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 100.0,
                    latestPrice = 98.8,
                    regime = MarketRegime.TREND_DOWN,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            partialTpTaken = true,
                            stopMovedToProfitLock = true,
                            suggestedStopPrice = 99.05,
                        ),
                    config = FuturesTpSlConfig(enabled = true),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `short trailing never loosens stop`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 100.0,
                    latestPrice = 98.8,
                    regime = MarketRegime.TREND_DOWN,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            partialTpTaken = true,
                            stopMovedToProfitLock = true,
                            suggestedStopPrice = 98.80,
                        ),
                    config = FuturesTpSlConfig(enabled = true),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `does not suggest trailing in range by default`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.2,
                    regime = MarketRegime.RANGE,
                    state = FuturesTpSlPolicyEngine.State(partialTpTaken = true, stopMovedToProfitLock = true),
                    config = FuturesTpSlConfig(enabled = true),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `long range bullish drift runner trails after protection`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.6,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.36,
                            entryRangeBias = RangeBias.RANGE_BULLISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(101.2952, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-drift-trailing")
    }

    @Test
    fun `short range bearish drift runner trails after protection`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 100.0,
                    latestPrice = 98.0,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 99.75,
                            entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(98.294, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-drift-trailing")
    }

    @Test
    fun `range drift runner does not trail before protection`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.6,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            partialTpTaken = true,
                            stopMovedToProfitLock = true,
                            suggestedStopPrice = 100.0,
                            entryRangeBias = RangeBias.RANGE_BULLISH_DRIFT.name,
                        ),
                    config = FuturesTpSlConfig(enabled = true, mode = FuturesTpSlMode.RUNNER_ONLY),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `plain range long runner trails after protection`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.6,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.36,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(101.2952, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-runner-trailing")
    }

    @Test
    fun `range neutral lower edge long runner trails tighter after protection`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.6,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.25,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                            entryRangeNeutralContext = RangeNeutralContext.LOWER_EDGE_STABILIZING.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(101.2952, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-neutral-lower-edge-trailing")
    }

    @Test
    fun `range neutral mid range long runner keeps generic range trailing after protection`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 101.6,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.25,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                            entryRangeNeutralContext = RangeNeutralContext.MID_RANGE_CHOP.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(101.2952, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-runner-trailing")
    }

    @Test
    fun `plain range short runner trails after protection`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 100.0,
                    latestPrice = 98.0,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 99.75,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(98.294, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-runner-trailing")
    }

    @Test
    fun `range neutral lower edge short runner keeps generic range trailing after protection`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 100.0,
                    latestPrice = 98.0,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 99.75,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                            entryRangeNeutralContext = RangeNeutralContext.LOWER_EDGE_STABILIZING.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(98.294, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-runner-trailing")
    }

    @Test
    fun `range drift long runner uses better trailing before global runner trigger`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.8,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.0,
                            entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                            rangeDriftPreRunnerProfitLockEnabled = true,
                            rangeDriftPreRunnerProfitLockTriggerPercent = 0.75,
                            rangeDriftPreRunnerProfitLockStopPercent = 0.25,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(100.4976, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-runner-trailing")
    }

    @Test
    fun `range drift short runner uses better trailing before global runner trigger`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 100.0,
                    latestPrice = 99.2,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.0,
                            entryRangeBias = RangeBias.RANGE_BULLISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                            rangeDriftPreRunnerProfitLockEnabled = true,
                            rangeDriftPreRunnerProfitLockTriggerPercent = 0.75,
                            rangeDriftPreRunnerProfitLockStopPercent = 0.25,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(99.4976, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-runner-trailing")
    }

    @Test
    fun `range drift long runner locks from best favorable price after pullback before global runner trigger`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.3,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.0,
                            bestFavorablePrice = 100.8,
                            entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                            rangeDriftPreRunnerProfitLockEnabled = true,
                            rangeDriftPreRunnerProfitLockTriggerPercent = 0.75,
                            rangeDriftPreRunnerProfitLockStopPercent = 0.25,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        val stopUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate
        assertThat(stopUpdate.stopPrice).isCloseTo(100.25, offset(0.000001))
        assertThat(stopUpdate.reason).isEqualTo("range-drift-pre-runner-profit-lock")
    }

    @Test
    fun `range drift short runner locks from best favorable price after pullback before global runner trigger`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 100.0,
                    latestPrice = 99.7,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.0,
                            bestFavorablePrice = 99.2,
                            entryRangeBias = RangeBias.RANGE_BULLISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                            rangeDriftPreRunnerProfitLockEnabled = true,
                            rangeDriftPreRunnerProfitLockTriggerPercent = 0.75,
                            rangeDriftPreRunnerProfitLockStopPercent = 0.25,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.StopUpdate::class.java)
        val stopUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.StopUpdate
        assertThat(stopUpdate.stopPrice).isCloseTo(99.75, offset(0.000001))
        assertThat(stopUpdate.reason).isEqualTo("range-drift-pre-runner-profit-lock")
    }

    @Test
    fun `range neutral runner does not use drift pre runner lock`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.8,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.0,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                            rangeDriftPreRunnerProfitLockEnabled = true,
                            rangeDriftPreRunnerProfitLockTriggerPercent = 0.75,
                            rangeDriftPreRunnerProfitLockStopPercent = 0.25,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(100.4976, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-runner-trailing")
    }

    @Test
    fun `range drift runner prefers tighter trailing when improvement clears minimum`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.75,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.249,
                            entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                            rangeDriftPreRunnerProfitLockEnabled = true,
                            rangeDriftPreRunnerProfitLockTriggerPercent = 0.75,
                            rangeDriftPreRunnerProfitLockStopPercent = 0.25,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(100.44775, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-runner-trailing")
    }

    @Test
    fun `range drift runner ignores tiny improvements`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.7,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.36,
                            entryRangeBias = RangeBias.RANGE_BULLISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `plain range runner ignores tiny improvements`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    entryPrice = 100.0,
                    latestPrice = 100.7,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 100.36,
                            entryRangeBias = RangeBias.RANGE_NEUTRAL.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isEqualTo(FuturesTpSlPolicyEngine.Recommendation.None)
    }

    @Test
    fun `protected range short ratchets after live-sized favorable extension`() {
        val recommendation =
            engine.evaluate(
                defaultInput().copy(
                    side = FuturesTpSlPolicyEngine.Side.SHORT,
                    entryPrice = 63_039.60,
                    latestPrice = 62_435.90,
                    regime = MarketRegime.RANGE,
                    state =
                        FuturesTpSlPolicyEngine.State(
                            runnerProtectionActivated = true,
                            suggestedStopPrice = 62_882.00,
                            entryRangeBias = RangeBias.RANGE_BEARISH_DRIFT.name,
                        ),
                    config =
                        FuturesTpSlConfig(
                            enabled = true,
                            mode = FuturesTpSlMode.RUNNER_ONLY,
                            tp1TriggerPercent = 1.2,
                        ),
                ),
            )

        assertThat(recommendation).isInstanceOf(FuturesTpSlPolicyEngine.Recommendation.TrailUpdate::class.java)
        val trailUpdate = recommendation as FuturesTpSlPolicyEngine.Recommendation.TrailUpdate
        assertThat(trailUpdate.suggestedStopPrice).isCloseTo(62_623.2077, offset(0.000001))
        assertThat(trailUpdate.reason).isEqualTo("range-drift-trailing")
    }

    private fun defaultInput(): FuturesTpSlPolicyEngine.Input =
        FuturesTpSlPolicyEngine.Input(
            side = FuturesTpSlPolicyEngine.Side.LONG,
            regime = MarketRegime.TREND_UP,
            entryPrice = 100.0,
            latestPrice = 100.0,
            positionSize = 1.0,
            minExecutableSize = null,
            state = FuturesTpSlPolicyEngine.State(),
            config = FuturesTpSlConfig(),
        )
}
