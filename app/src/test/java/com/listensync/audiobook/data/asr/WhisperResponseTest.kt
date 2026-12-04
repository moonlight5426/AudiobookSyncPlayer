package com.listensync.audiobook.data.asr

import com.listensync.audiobook.data.prefs.AsrSettings
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WhisperResponseTest {
    @Test
    fun combinesSegmentsFromTwoUploadSlicesOnTheChapterTimeline() {
        val first = WhisperResponse.parse(
            """{"segments":[{"start":2.23,"end":3.901,"text":" 后一句 "},{"start":0,"end":1.2,"text":"前一句"}]}""",
            0, 20_500,
        )
        val second = WhisperResponse.parse(
            """{"segments":[{"start":0.031,"end":1.9,"text":"第二片"}]}""", 20_500, 40_500,
        )
        assertEquals(
            listOf(TranscriptCue(0, 1200, "前一句"), TranscriptCue(2230, 3901, "后一句"), TranscriptCue(20531, 22400, "第二片")),
            first + second,
        )
    }

    @Test
    fun fallsBackToChunkRangeForTextOnlyAndAllowsSilence() {
        assertEquals(listOf(TranscriptCue(19_500, 21_430, "降级")), WhisperResponse.parse(
            """{"text":" 降级 "}""", 19_500, 21_430,
        ))
        assertEquals(emptyList<TranscriptCue>(), WhisperResponse.parse("""{"text":"","segments":[]}""", 0, 1000))
    }

    @Test
    fun clipsServerRoundingToChunkEnd() {
        assertEquals(listOf(TranscriptCue(10_950, 11_000, "末句")), WhisperResponse.parse(
            """{"segments":[{"start":0.95,"end":1.02,"text":"末句"}]}""", 10_000, 11_000,
        ))
    }

    @Test
    fun rejectsMalformedJsonErrorsAndInvalidTimestamps() {
        for (json in listOf(
            "{invalid", """{"error":{"message":"authorization"}}""", "{}", """{"segments":"invalid"}""",
            """{"segments":[{"start":2,"end":1,"text":"倒序"}]}""",
            """{"segments":[{"start":"NaN","end":4,"text":"无效时间"}]}""",
        )) {
            assertThrows(json, IOException::class.java) { WhisperResponse.parse(json, 0, 5000) }
        }
    }

    @Test
    fun appendsTranscriptionPathToCustomHttpsPrefix() {
        assertEquals("https://example.com/api/v1/audio/transcriptions", AsrSettings(baseUrl = "https://example.com/api/v1/").endpoint().toString())
        assertEquals("http://example.com/v1/audio/transcriptions", AsrSettings(baseUrl = "http://example.com/v1").endpoint().toString())
        assertThrows(IllegalArgumentException::class.java) { AsrSettings(baseUrl = "ftp://example.com/v1").endpoint() }
    }
}
