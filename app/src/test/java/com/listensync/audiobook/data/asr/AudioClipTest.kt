package com.listensync.audiobook.data.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioClipTest {
    @Test fun trimsPcmAtBothChapterBoundariesEvenInsideTheSameBuffer() {
        assertEquals(96 until 336, framesInClip(
            timestampUs = 9_998_000, frameCount = 1_024, rate = 48_000,
            startUs = 10_000_000, endUs = 10_005_000,
        ))
    }

    @Test fun roundsUpToTheFirstFrameAtOrAfterEachBoundary() {
        assertEquals(45 until 89, framesInClip(0, 100, 44_100, 1_000, 2_000))
    }

    @Test fun dropsPrerollAndStopsAtTheExclusiveEnd() {
        assertTrue(framesInClip(1_000_000, 1_024, 48_000, 2_000_000, 3_000_000).isEmpty())
        assertTrue(framesInClip(3_000_000, 1_024, 48_000, 2_000_000, 3_000_000).isEmpty())
        assertEquals(0 until 1_024, framesInClip(3_000_000, 1_024, 48_000, 2_000_000, null))
    }
}
