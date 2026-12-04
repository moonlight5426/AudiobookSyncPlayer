package com.listensync.audiobook.ui.player

import com.listensync.audiobook.data.db.TranscriptSegment

object TranscriptSyncMath {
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
