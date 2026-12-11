package com.huangguo.drama.ui.workbench

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave9CinemaPlayerControlsTest {

    // ==================== computeFrameStepMs ====================

    @Test
    fun computeFrameStepMsStepsForwardAndBackwardBy40Ms() {
        assertEquals(40L, FRAME_STEP_MS)
        assertEquals(1_040L, computeFrameStepMs(currentMs = 1_000L, deltaMs = FRAME_STEP_MS, durationMs = 5_000L))
        assertEquals(960L, computeFrameStepMs(currentMs = 1_000L, deltaMs = -FRAME_STEP_MS, durationMs = 5_000L))
    }

    @Test
    fun computeFrameStepMsClampsWithinZeroAndDuration() {
        assertEquals(0L, computeFrameStepMs(currentMs = 20L, deltaMs = -FRAME_STEP_MS, durationMs = 5_000L))
        assertEquals(0L, computeFrameStepMs(currentMs = -100L, deltaMs = -FRAME_STEP_MS, durationMs = 5_000L))
        assertEquals(5_000L, computeFrameStepMs(currentMs = 4_980L, deltaMs = FRAME_STEP_MS, durationMs = 5_000L))
        assertEquals(5_000L, computeFrameStepMs(currentMs = 5_000L, deltaMs = FRAME_STEP_MS, durationMs = 5_000L))
    }

    @Test
    fun computeFrameStepMsHandlesUnknownZeroDurationSafely() {
        assertEquals(40L, computeFrameStepMs(currentMs = 0L, deltaMs = FRAME_STEP_MS, durationMs = 0L))
        assertEquals(0L, computeFrameStepMs(currentMs = 10L, deltaMs = -FRAME_STEP_MS, durationMs = 0L))
    }

    // ==================== formatPreciseTimecodeMs ====================

    @Test
    fun formatPreciseTimecodeMsFormatsExactMmSsMillis() {
        assertEquals("00:00.000", formatPreciseTimecodeMs(0L))
        assertEquals("00:00.040", formatPreciseTimecodeMs(40L))
        assertEquals("00:05.125", formatPreciseTimecodeMs(5_125L))
        assertEquals("01:05.432", formatPreciseTimecodeMs(65_432L))
        assertEquals("12:34.999", formatPreciseTimecodeMs(754_999L))
    }

    @Test
    fun formatPreciseTimecodeMsClampsNegativeInputToZero() {
        assertEquals("00:00.000", formatPreciseTimecodeMs(-1L))
        assertEquals("00:00.000", formatPreciseTimecodeMs(-99_999L))
    }

    // ==================== nextAbLoopState ====================

    @Test
    fun nextAbLoopStateCyclesThroughUnsetSetASetBAndClear() {
        val state0 = AbLoopState()
        assertFalse(state0.hasOnlyStart)
        assertFalse(state0.isActive)

        // 1st click: set A
        val state1 = nextAbLoopState(state0, currentPositionMs = 1_200L)
        assertEquals(1_200L, state1.loopStartMs)
        assertNull(state1.loopEndMs)
        assertTrue(state1.hasOnlyStart)
        assertFalse(state1.isActive)

        // 2nd click: set B (> A)
        val state2 = nextAbLoopState(state1, currentPositionMs = 3_600L)
        assertEquals(1_200L, state2.loopStartMs)
        assertEquals(3_600L, state2.loopEndMs)
        assertFalse(state2.hasOnlyStart)
        assertTrue(state2.isActive)

        // 3rd click: clear A-B
        val state3 = nextAbLoopState(state2, currentPositionMs = 2_000L)
        assertNull(state3.loopStartMs)
        assertNull(state3.loopEndMs)
        assertFalse(state3.hasOnlyStart)
        assertFalse(state3.isActive)
    }

    @Test
    fun nextAbLoopStateNormalizesReversedOrEqualEndpointsAndNegativePosition() {
        val stateA = nextAbLoopState(AbLoopState(), currentPositionMs = -500L)
        assertEquals(0L, stateA.loopStartMs)
        assertNull(stateA.loopEndMs)

        // Reversed B < A swaps bounds so loopStartMs < loopEndMs
        val reversed = nextAbLoopState(AbLoopState(loopStartMs = 4_000L), currentPositionMs = 1_500L)
        assertEquals(1_500L, reversed.loopStartMs)
        assertEquals(4_000L, reversed.loopEndMs)
        assertTrue(reversed.isActive)

        // Equal B == A produces a minimal active span
        val equal = nextAbLoopState(AbLoopState(loopStartMs = 2_000L), currentPositionMs = 2_000L)
        assertEquals(2_000L, equal.loopStartMs)
        assertEquals(2_000L + FRAME_STEP_MS, equal.loopEndMs)
        assertTrue(equal.isActive)
    }

    // ==================== resolveSourceFrameTimestampMs ====================

    @Test
    fun resolveSourceFrameTimestampMsAddsTrimStartAndCurrentPosition() {
        assertEquals(2_540L, resolveSourceFrameTimestampMs(trimStartMs = 1_500L, currentPositionMs = 1_040L))
        assertEquals(800L, resolveSourceFrameTimestampMs(trimStartMs = 0L, currentPositionMs = 800L))
        assertEquals(1_200L, resolveSourceFrameTimestampMs(trimStartMs = 1_200L, currentPositionMs = 0L))
    }

    @Test
    fun resolveSourceFrameTimestampMsClampsNegativeValues() {
        assertEquals(500L, resolveSourceFrameTimestampMs(trimStartMs = -100L, currentPositionMs = 500L))
        assertEquals(300L, resolveSourceFrameTimestampMs(trimStartMs = 300L, currentPositionMs = -50L))
        assertEquals(0L, resolveSourceFrameTimestampMs(trimStartMs = -20L, currentPositionMs = -80L))
    }
}
