package com.listensync.audiobook.data.asr

import com.listensync.audiobook.data.db.Chapter
import com.listensync.audiobook.data.db.ChapterTranscriptSummary
import com.listensync.audiobook.data.db.TranscriptSource
import com.listensync.audiobook.data.novel.NovelTextAligner
import com.listensync.audiobook.data.prefs.AsrSettings
import com.listensync.audiobook.data.prefs.AutoTranscriptMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptBatchPlannerTest {
    private val chapters = (0 until 15).map { idx ->
        Chapter("c$idx", "book", idx, "第${idx + 1}章", "content://$idx", 60_000)
    }

    @Test
    fun selectsExpectedChapterRanges() {
        val fromCurrent = TranscriptBatchPlanner.selectChapters(chapters.reversed(), "c12", BatchScope.FROM_CURRENT)
        assertEquals(listOf("c12", "c13", "c14"), fromCurrent.map(Chapter::id))

        val nextTen = TranscriptBatchPlanner.selectChapters(chapters, "c2", BatchScope.NEXT_TEN)
        assertEquals((2..11).map { "c$it" }, nextTen.map(Chapter::id))

        val all = TranscriptBatchPlanner.selectChapters(chapters, "c10", BatchScope.ALL)
        assertEquals(15, all.size)
        assertEquals("c0", all.first().id)
    }

    @Test
    fun skipRulesRespectTranscriptSourceAndPrecision() {
        val asr = ChapterTranscriptSummary("c0", TranscriptSource.ASR_OFFLINE, "SenseVoice", null)
        val estimatedNovel = ChapterTranscriptSummary("c1", TranscriptSource.NOVEL_ALIGNED, "小说文稿（按时长估算）", null)
        val lowRatioFallbackNovel = ChapterTranscriptSummary("c2", TranscriptSource.NOVEL_ALIGNED, "小说对齐 · SenseVoice · 估算", 0.05f)
        val preciseNovel = ChapterTranscriptSummary("c3", TranscriptSource.NOVEL_ALIGNED, "小说对齐 · SenseVoice", 0.72f)

        assertTrue(TranscriptBatchPlanner.shouldSkipForBatch(BatchTranscriptMode.ASR_GENERATE, asr))
        assertFalse(TranscriptBatchPlanner.shouldSkipForBatch(BatchTranscriptMode.ASR_GENERATE, preciseNovel))

        assertTrue(TranscriptBatchPlanner.shouldSkipForBatch(BatchTranscriptMode.NOVEL_ESTIMATE, estimatedNovel))
        assertTrue(TranscriptBatchPlanner.shouldSkipForBatch(BatchTranscriptMode.NOVEL_ESTIMATE, preciseNovel))
        assertFalse(TranscriptBatchPlanner.shouldSkipForBatch(BatchTranscriptMode.NOVEL_ESTIMATE, asr))

        assertFalse(TranscriptBatchPlanner.shouldSkipForBatch(BatchTranscriptMode.NOVEL_PRECISE, asr))
        assertFalse(TranscriptBatchPlanner.shouldSkipForBatch(BatchTranscriptMode.NOVEL_PRECISE, estimatedNovel))
        assertFalse(TranscriptBatchPlanner.shouldSkipForBatch(BatchTranscriptMode.NOVEL_PRECISE, lowRatioFallbackNovel))
        assertTrue(TranscriptBatchPlanner.shouldSkipForBatch(BatchTranscriptMode.NOVEL_PRECISE, preciseNovel))
    }

    @Test
    fun autoVoiceMatchDecisionMatrix() {
        val threshold = NovelTextAligner.LOW_MATCH_RATIO
        val low = ChapterTranscriptSummary("c0", TranscriptSource.NOVEL_ALIGNED, "精确对齐 · 估算", threshold - 0.01f)
        val cases = listOf(
            null to false,
            low.copy(alignmentMatchedRatio = null) to false,
            low.copy(alignmentMatchedRatio = threshold) to false,
            low.copy(alignmentMatchedRatio = .93f) to false,
            low.copy(sourceType = TranscriptSource.ASR_OFFLINE) to false,
            low.copy(sourceType = TranscriptSource.ASR_CLOUD) to false,
            low to true,
        )
        for (enabled in listOf(false, true)) {
            for (hasNovel in listOf(false, true)) {
                for (bound in listOf(false, true)) {
                    for ((summary, lowNovelMatch) in cases) {
                        val settings = AsrSettings(autoVoiceMatchChapter = enabled, autoMode = AutoTranscriptMode.OFF)
                        assertEquals(
                            "enabled=$enabled, novel=$hasNovel, bound=$bound, transcript=$summary",
                            enabled && hasNovel && (!bound || lowNovelMatch),
                            TranscriptBatchPlanner.shouldAutoVoiceMatch(settings, hasNovel, bound, summary),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun resolvesAutoActionForAllModes() {
        val asr = ChapterTranscriptSummary("c0", TranscriptSource.ASR_CLOUD, "whisper-1", null)
        val estimatedNovel = ChapterTranscriptSummary("c1", TranscriptSource.NOVEL_ALIGNED, "小说文稿（按时长估算）", null)
        val preciseNovel = ChapterTranscriptSummary("c2", TranscriptSource.NOVEL_ALIGNED, "小说对齐 · whisper-1", 0.8f)

        assertNull(TranscriptBatchPlanner.resolveAutoAction(AutoTranscriptMode.OFF, true, null))

        assertEquals(
            BatchTranscriptMode.NOVEL_PRECISE,
            TranscriptBatchPlanner.resolveAutoAction(AutoTranscriptMode.AUTO_SMART, true, estimatedNovel),
        )
        assertNull(TranscriptBatchPlanner.resolveAutoAction(AutoTranscriptMode.AUTO_SMART, true, preciseNovel))
        assertEquals(
            BatchTranscriptMode.ASR_GENERATE,
            TranscriptBatchPlanner.resolveAutoAction(AutoTranscriptMode.AUTO_SMART, false, null),
        )
        assertNull(TranscriptBatchPlanner.resolveAutoAction(AutoTranscriptMode.AUTO_SMART, false, asr))

        assertNull(TranscriptBatchPlanner.resolveAutoAction(AutoTranscriptMode.NOVEL_PRECISE, false, null))
        assertEquals(
            BatchTranscriptMode.NOVEL_PRECISE,
            TranscriptBatchPlanner.resolveAutoAction(AutoTranscriptMode.NOVEL_PRECISE, true, asr),
        )

        assertEquals(
            BatchTranscriptMode.NOVEL_ESTIMATE,
            TranscriptBatchPlanner.resolveAutoAction(AutoTranscriptMode.NOVEL_ESTIMATE, true, null),
        )
        assertNull(TranscriptBatchPlanner.resolveAutoAction(AutoTranscriptMode.NOVEL_ESTIMATE, true, estimatedNovel))

        assertEquals(
            BatchTranscriptMode.ASR_GENERATE,
            TranscriptBatchPlanner.resolveAutoAction(AutoTranscriptMode.ASR_ONLY, true, estimatedNovel),
        )
        assertNull(TranscriptBatchPlanner.resolveAutoAction(AutoTranscriptMode.ASR_ONLY, true, asr))
    }
}
