package com.listensync.audiobook.data.novel

import com.listensync.audiobook.data.asr.TranscriptCue
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NovelTextAlignerTest {
    @Test
    fun alignsOriginalTextDespiteSubstitutionsDeletionsInsertionsAndPresenterNoise() {
        val novel = "山风徐徐吹过山谷。\n旅人踏着青石小路走向河岸。\n远处一盏孤灯久久亮着。"
        val voice = listOf(
            TranscriptCue(0, 2100, "大家好欢迎收听今天的新故事。"),
            TranscriptCue(2500, 5100, "山风徐徐吹过山鼓。"),
            TranscriptCue(5200, 9200, "旅人踏青石小路慢慢走向河岸。"),
            TranscriptCue(9450, 12900, "远处一盏姑灯久久亮着。"),
            TranscriptCue(13300, 18000, "感谢大家收听，欢迎关注主播，我们下期再见。"),
        )
        val result = NovelTextAligner.alignWithAsr(novel, voice, 18_000)
        assertFalse(result.isEstimated)
        assertTrue("coverage ${result.matchedRatio}", result.matchedRatio > .60f)
        assertEquals(novel, result.cues.joinToString("") { it.text })
        assertEquals(3, result.cues.size)
        for ((cue, expected) in result.cues.zip(listOf(2500L, 5200L, 9450L))) {
            assertTrue("Expected about $expected, was $cue", abs(cue.startMs - expected) <= 500)
        }
        assertTrue(result.cues.last().endMs in 12_000..13_500)
        assertMonotonic(result, 18_000)
    }

    @Test
    fun keepsTimeMonotonicWithOverlappingAndOutOfOrderAsrCues() {
        val novel = "天色渐亮。河水依旧缓缓流过村落。行人将小船拉到岸边。"
        val cues = listOf(
            TranscriptCue(5000, 9000, "行人将小船拉到岸边。"),
            TranscriptCue(600, 3700, "天色渐亮。"),
            TranscriptCue(2000, 5800, "河水依旧缓缓流过村落。"),
        )
        val result = NovelTextAligner.alignWithAsr(novel, cues, 8500)
        assertFalse(result.isEstimated)
        assertMonotonic(result, 8500)
    }

    @Test
    fun fallsBackToAnEstimatedTimelineWhenAsrIsEmptyOrPoorlyMatched() {
        val novel = "十月的海平面很静。岛屿上空几乎看不见云。"
        for (cues in listOf(emptyList(), listOf(TranscriptCue(0, 3500, "大家欢迎订阅下周节目")))) {
            val result = NovelTextAligner.alignWithAsr(novel, cues, 5000)
            assertTrue(result.isEstimated)
            assertTrue(result.matchedRatio < NovelTextAligner.LOW_MATCH_RATIO)
            assertEquals(0L, result.cues.first().startMs)
            assertEquals(5000L, result.cues.last().endMs)
            assertMonotonic(result, 5000)
        }
    }

    @Test
    fun estimatesFromReadCharactersAndPreservesFormattingAndPunctuation() {
        val novel = "“你好！”\n\n天地长久。。"
        val result = NovelTextAligner.alignByDurationEstimate(novel, 6000)
        assertTrue(result.isEstimated)
        assertEquals(listOf(0L to 2000L, 2000L to 6000L), result.cues.map { it.startMs to it.endMs })
        assertEquals(novel, result.cues.joinToString("") { it.text })
    }

    @Test
    fun splitsHugePunctuationFreeSentencesWithoutDroppingTextOrEmoji() {
        val original = "　　" + "长".repeat(49) + "，" + "音".repeat(31) + "🌙" + "梦".repeat(120) + "\n\n"
        val phrases = NovelSentenceSplitter.split(original)
        assertTrue(phrases.size >= 4)
        assertEquals(original, phrases.joinToString("") { it.text })
        assertTrue(phrases.first().text.endsWith("，"))
        assertTrue(phrases.none { it.text.last().isHighSurrogate() })
    }

    @Test
    fun fallsBackWhenAsrTextMatchesButSuppliesNoUsableClock() {
        val text = "潮风穿过海岸上的石屋。"
        val result = NovelTextAligner.alignWithAsr(text, listOf(TranscriptCue(100, 100, text)), 4000)
        assertTrue(result.isEstimated)
        assertEquals(0f, result.matchedRatio, 0f)
        assertEquals(listOf(TranscriptCue(0, 4000, text)), result.cues)
    }

    private fun assertMonotonic(result: AlignmentResult, duration: Long) {
        var prior = 0L
        for (cue in result.cues) {
            assertTrue(cue.startMs in prior..cue.endMs && cue.endMs <= duration)
            prior = cue.endMs
        }
    }
}
