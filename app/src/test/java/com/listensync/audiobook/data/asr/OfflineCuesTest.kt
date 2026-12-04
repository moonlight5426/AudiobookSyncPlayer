package com.listensync.audiobook.data.asr

import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineCuesTest {
    @Test
    fun usesTokenAnchorsForNaturalSentenceBoundaries() {
        val actual = OfflineCues.fromText(
            "你好。世界！", arrayOf("你", "好", "世", "界"), floatArrayOf(.25f, .40f, 1.25f, 1.5f),
            20_000L, 23_000L,
        )
        assertEquals(listOf(TranscriptCue(20_250L, 21_250L, "你好。"), TranscriptCue(21_250L, 22_000L, "世界！")), actual)
    }

    @Test
    fun fallsBackToLengthAndKeepsSentenceOrderWhenNoTokenTimesAreReturned() {
        val actual = OfflineCues.fromText("开始。后面四字。", emptyArray(), floatArrayOf(), 1000, 4000)
        assertEquals(listOf(TranscriptCue(1000, 2000, "开始。"), TranscriptCue(2000, 4000, "后面四字。")), actual)
    }
}
