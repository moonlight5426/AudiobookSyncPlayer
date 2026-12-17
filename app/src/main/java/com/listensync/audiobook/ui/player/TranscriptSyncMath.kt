package com.listensync.audiobook.ui.player

import com.listensync.audiobook.data.db.TranscriptSegment

object TranscriptSyncMath {
    const val AUTO_RETURN_IDLE_MS = 5_000L

    fun followTargetIndex(activeIndex: Int): Int = (activeIndex - 1).coerceAtLeast(0)

    fun shouldAutoReturn(following: Boolean, isPlaying: Boolean, activeIndex: Int, scrollInProgress: Boolean): Boolean =
        !following && isPlaying && activeIndex >= 0 && !scrollInProgress

    /** Returns the last sentence that has started, including during the silence after it. */
    fun activeSegmentIndex(segments: List<TranscriptSegment>, positionMs: Long): Int {
        var begin = 0
        var end = segments.size
        while (begin < end) {
            val middle = begin + (end - begin) / 2
            if (segments[middle].startMs <= positionMs) begin = middle + 1 else end = middle
        }
        return begin - 1
    }
}
