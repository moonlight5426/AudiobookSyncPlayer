package com.listensync.audiobook.data.asr

import org.junit.Assert.assertEquals
import org.junit.Test

class AsrCueJsonTest {
    @Test
    fun roundTripsOriginalAnchorsIncludingNewlinesQuotesAndAbsoluteOffsets() {
        val cues = listOf(TranscriptCue(17, 321, "“你好”\n下一句"), TranscriptCue(35_600, 36_410, "末句"))
        assertEquals(cues, AsrCueJson.decode(AsrCueJson.encode(cues)))
        assertEquals(emptyList<TranscriptCue>(), AsrCueJson.decode(AsrCueJson.encode(emptyList())))
    }
}
