package com.listensync.audiobook.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackMathTest {
    @Test
    fun formatsElapsedTime() {
        assertEquals("0:00", PlaybackMath.formatTime(-1))
        assertEquals("0:00", PlaybackMath.formatTime(999))
        assertEquals("1:05", PlaybackMath.formatTime(65_999))
        assertEquals("1:00:00", PlaybackMath.formatTime(3_600_000))
        assertEquals("12:03:04", PlaybackMath.formatTime(43_384_000))
    }

    @Test
    fun rewindingFifteenSecondsNeverGoesBelowZero() {
        assertEquals(0L, PlaybackMath.seekBy(14_999L, -15_000L, 60_000L))
        assertEquals(10_455L, PlaybackMath.seekBy(25_455L, -15_000L, 60_000L))
    }

    @Test
    fun advancingFifteenSecondsNeverExceedsDuration() {
        assertEquals(60_000L, PlaybackMath.seekBy(54_999L, 15_000L, 60_000L))
        assertEquals(35_123L, PlaybackMath.seekBy(20_123L, 15_000L, 60_000L))
        assertEquals(0L, PlaybackMath.seekBy(0L, 15_000L, 0L))
    }

    @Test
    fun handlesUnknownDurationAndOverflow() {
        assertEquals(22_000L, PlaybackMath.seekBy(7_000L, 15_000L, null))
        assertEquals(Long.MAX_VALUE, PlaybackMath.seekBy(Long.MAX_VALUE - 1, 15_000L, null))
        assertEquals(0L, PlaybackMath.clipPosition(-1L, null))
    }

    @Test
    fun validatesSpeedAndInvalidFloatingPointInputs() {
        assertEquals(0.5f, PlaybackMath.validateSpeed(0.1f), 0f)
        assertEquals(3f, PlaybackMath.validateSpeed(4f), 0f)
        assertEquals(1.25f, PlaybackMath.validateSpeed(1.25f), 0f)
        assertEquals(1f, PlaybackMath.validateSpeed(Float.NaN), 0f)
        assertEquals(0.5f, PlaybackMath.validateSpeed(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(3f, PlaybackMath.validateSpeed(Float.POSITIVE_INFINITY), 0f)
    }

    @Test
    fun stepsInFiveHundredthsAndStopsAtBounds() {
        assertEquals(1.30f, PlaybackMath.stepSpeed(1.25f, 1), 0f)
        assertEquals(0.70f, PlaybackMath.stepSpeed(0.75f, -1), 0f)
        assertEquals(0.5f, PlaybackMath.stepSpeed(0.5f, -1), 0f)
        assertEquals(3f, PlaybackMath.stepSpeed(2.99f, 1), 0f)
        assertEquals("1.0×", PlaybackMath.formatSpeed(1f))
        assertEquals("1.25×", PlaybackMath.formatSpeed(1.25f))
    }
}
