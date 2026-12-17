package com.listensync.audiobook.ui.player

import com.listensync.audiobook.data.db.TranscriptSegment
import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptSyncMathTest {
    private val segments = listOf(1001L to 1300L, 2503L to 2800L, 4004L to 4400L).mapIndexed { index, times ->
        TranscriptSegment(chapterId = "chapter", ordinal = index, startMs = times.first, endMs = times.second, text = "$index")
    }

    @Test
    fun emptyAndBeforeFirstHaveNoActiveSentence() {
        assertEquals(-1, TranscriptSyncMath.activeSegmentIndex(emptyList(), 10_000))
        assertEquals(-1, TranscriptSyncMath.activeSegmentIndex(segments, 1000))
    }

    @Test
    fun locatesInsideAndAtExactMillisecondBoundary() {
        assertEquals(0, TranscriptSyncMath.activeSegmentIndex(segments, 1001))
        assertEquals(0, TranscriptSyncMath.activeSegmentIndex(segments, 1189))
        assertEquals(1, TranscriptSyncMath.activeSegmentIndex(segments, 2503))
    }

    @Test
    fun retainsPreviousSentenceDuringSilenceAndAfterLast() {
        assertEquals(0, TranscriptSyncMath.activeSegmentIndex(segments, 2502))
        assertEquals(1, TranscriptSyncMath.activeSegmentIndex(segments, 3500))
        assertEquals(2, TranscriptSyncMath.activeSegmentIndex(segments, 8000))
    }

    @Test fun idleDelayIsFiveSeconds() {
        assertEquals(5_000L, TranscriptSyncMath.AUTO_RETURN_IDLE_MS)
    }

    @Test fun followTargetKeepsOnePreviousLine() {
        assertEquals(0, TranscriptSyncMath.followTargetIndex(-1))
        assertEquals(0, TranscriptSyncMath.followTargetIndex(0))
        assertEquals(4, TranscriptSyncMath.followTargetIndex(5))
    }

    @Test fun autoReturnRequiresIdlePlaybackAndValidHighlight() {
        assertEquals(true, TranscriptSyncMath.shouldAutoReturn(false, true, 0, false))
        assertEquals(false, TranscriptSyncMath.shouldAutoReturn(true, true, 0, false))
        assertEquals(false, TranscriptSyncMath.shouldAutoReturn(false, false, 0, false))
        assertEquals(false, TranscriptSyncMath.shouldAutoReturn(false, true, -1, false))
        assertEquals(false, TranscriptSyncMath.shouldAutoReturn(false, true, 0, true))
    }
}
