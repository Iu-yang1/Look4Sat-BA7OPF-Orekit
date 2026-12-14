package com.rtbishop.look4sat.core.domain.utility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DialFollowPolicyTest {
    @Test fun priorConfirmedWriteCannotImmediatelyRebaseTheDial() {
        val anchor = DialFrequencyReference(435_100_000, 435_102_000, 435_101_000, 100)
        assertEquals(true, anchor.possibleLateReply(435_101_000, 1_000_000_100))
        assertEquals(false, anchor.possibleLateReply(435_101_000, 2_000_000_101))
        assertEquals(false, anchor.possibleLateReply(435_103_000, 200))
        assertEquals(false, anchor.possibleLateReply(435_101_000, 99))
    }

    @Test
    fun slowContinuousKnobMovementDoesNotCompleteAQuietWindow() {
        val started = DialFollowPolicy.update(
            DialFollowState(), DialLeg.RX, 435_101_000L, 435_100_000L,
            nowMillis = 1_000L, deadbandHz = 20L, settleMillis = 1_500L
        )
        val smallMove = DialFollowPolicy.update(
            started.state, DialLeg.RX, 435_101_015L, 435_100_000L,
            nowMillis = 2_000L, deadbandHz = 20L, settleMillis = 1_500L
        )
        val stillMoving = DialFollowPolicy.update(
            smallMove.state, DialLeg.RX, 435_101_030L, 435_100_000L,
            nowMillis = 2_500L, deadbandHz = 20L, settleMillis = 1_500L
        )
        assertNull(stillMoving.acceptedFrequencyHz)
        assertEquals(2_500L, stillMoving.state.stableSinceMillis)
    }

    @Test
    fun backwardClockJumpStartsANewQuietWindow() {
        val started = DialFollowPolicy.update(
            DialFollowState(), DialLeg.RX, 435_101_000L, 435_100_000L,
            nowMillis = 2_000L, deadbandHz = 20L, settleMillis = 1_500L
        )
        val reset = DialFollowPolicy.update(
            started.state, DialLeg.RX, 435_101_000L, 435_100_000L,
            nowMillis = 1_000L, deadbandHz = 20L, settleMillis = 1_500L
        )
        assertEquals(1_000L, reset.state.stableSinceMillis)
        assertNull(reset.acceptedFrequencyHz)
    }

    @Test
    fun manualOffsetUsesTheActualWrittenReferenceForBothBandsAndDopplerSigns() {
        for (nominal in listOf(145_900_000L, 435_100_000L)) {
            for (correction in listOf(-8_000L, 8_000L)) {
                val written = nominal + correction
                val reference = DialFrequencyReference(nominal, written)
                assertEquals(nominal, reference.nominalFor(written))
                val moved = checkNotNull(reference.nominalFor(written + 1_000L))
                // Changing the polling time cannot change a captured CAT reference.
                val expected = nominal + kotlin.math.round(1_000.0 * nominal / written).toLong()
                assertEquals(expected, moved)
                assertNull(reference.nominalFor(if (nominal < 200_000_000L) 435_100_000L else 145_900_000L))
            }
        }
        assertNull(DialFrequencyReference(0L, 145_900_000L).nominalFor(145_901_000L))
    }

    @Test
    fun ignoresDopplerSizedReadbackAndRejectsTheOtherBand() {
        val withinDeadband = DialFollowPolicy.update(
            state = DialFollowState(),
            leg = DialLeg.TX,
            observedFrequencyHz = 145_900_019L,
            commandedFrequencyHz = 145_900_000L,
            nowMillis = 1_000L,
            deadbandHz = 20L,
            settleMillis = 1_500L
        )
        assertNull(withinDeadband.state.activeLeg)

        val wrongBand = DialFollowPolicy.update(
            state = DialFollowState(),
            leg = DialLeg.TX,
            observedFrequencyHz = 435_100_000L,
            commandedFrequencyHz = 145_900_000L,
            nowMillis = 1_000L,
            deadbandHz = 20L,
            settleMillis = 1_500L
        )
        assertEquals(DialFollowRejection.WRONG_BAND, wrongBand.rejection)
        assertNull(wrongBand.state.activeLeg)
    }

    @Test
    fun acceptsOnlyAfterTheConfiguredStableWindow() {
        val started = DialFollowPolicy.update(
            state = DialFollowState(),
            leg = DialLeg.RX,
            observedFrequencyHz = 435_101_000L,
            commandedFrequencyHz = 435_100_000L,
            nowMillis = 1_000L,
            deadbandHz = 20L,
            settleMillis = 1_500L
        )
        val stillSettling = DialFollowPolicy.update(
            state = started.state,
            leg = DialLeg.RX,
            observedFrequencyHz = 435_101_005L,
            commandedFrequencyHz = 435_100_000L,
            nowMillis = 2_499L,
            deadbandHz = 20L,
            settleMillis = 1_500L
        )
        assertNull(stillSettling.acceptedFrequencyHz)

        val accepted = DialFollowPolicy.update(
            state = stillSettling.state,
            leg = DialLeg.RX,
            observedFrequencyHz = 435_101_004L,
            commandedFrequencyHz = 435_100_000L,
            nowMillis = 2_500L,
            deadbandHz = 20L,
            settleMillis = 1_500L
        )
        assertEquals(DialLeg.RX, accepted.acceptedLeg)
        assertEquals(435_101_004L, accepted.acceptedFrequencyHz)
        assertNull(accepted.state.activeLeg)
    }

    @Test
    fun movingDialRestartsTheSettleWindow() {
        val started = DialFollowPolicy.update(
            DialFollowState(), DialLeg.TX, 145_901_000L, 145_900_000L,
            nowMillis = 1_000L, deadbandHz = 20L, settleMillis = 1_500L
        )
        val moved = DialFollowPolicy.update(
            started.state, DialLeg.TX, 145_902_000L, 145_900_000L,
            nowMillis = 2_000L, deadbandHz = 20L, settleMillis = 1_500L
        )
        val tooSoon = DialFollowPolicy.update(
            moved.state, DialLeg.TX, 145_902_000L, 145_900_000L,
            nowMillis = 3_000L, deadbandHz = 20L, settleMillis = 1_500L
        )
        assertNull(tooSoon.acceptedFrequencyHz)
        assertEquals(2_000L, tooSoon.state.stableSinceMillis)
    }

    @Test
    fun zeroSettleAcceptsTheFirstPlausibleManualMove() {
        val result = DialFollowPolicy.update(
            DialFollowState(), DialLeg.TX, 145_901_000L, 145_900_000L,
            nowMillis = 1_000L, deadbandHz = 20L, settleMillis = 0L
        )
        assertEquals(145_901_000L, result.acceptedFrequencyHz)
    }
}
