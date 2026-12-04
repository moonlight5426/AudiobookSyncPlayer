package com.listensync.audiobook.data.asr

import com.listensync.audiobook.data.db.Chapter
import com.listensync.audiobook.data.db.ChapterTranscriptSummary
import com.listensync.audiobook.data.db.TranscriptSource
import com.listensync.audiobook.data.novel.NovelTextAligner
import com.listensync.audiobook.data.prefs.AsrSettings
import com.listensync.audiobook.data.prefs.AutoTranscriptMode

enum class BatchTranscriptMode(val label: String) {
    ASR_GENERATE("语音生成文稿"),
    NOVEL_PRECISE("语音精准对齐"),
    NOVEL_ESTIMATE("快速估算同步"),
}

enum class BatchScope(val label: String) {
    FROM_CURRENT("当前集到末尾"),
    NEXT_TEN("后 10 集"),
    ALL("全书全部"),
}

data class BatchTranscriptionState(
    val bookId: String,
    val mode: BatchTranscriptMode,
    val total: Int,
    val completed: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val currentChapterTitle: String? = null,
    val running: Boolean = true,
    val lastError: String? = null,
) {
    val processed: Int get() = completed + skipped + failed
}

object TranscriptBatchPlanner {
    fun selectChapters(
        chapters: List<Chapter>,
        currentChapterId: String?,
        scope: BatchScope,
    ): List<Chapter> {
        val ordered = chapters.sortedBy(Chapter::ordinal)
        if (ordered.isEmpty()) return emptyList()
        if (scope == BatchScope.ALL) return ordered
        val startIndex = ordered.indexOfFirst { it.id == currentChapterId }.coerceAtLeast(0)
        val tail = ordered.drop(startIndex)
        return when (scope) {
            BatchScope.FROM_CURRENT -> tail
            BatchScope.NEXT_TEN -> tail.take(10)
            BatchScope.ALL -> ordered
        }
    }

    fun shouldSkipForBatch(mode: BatchTranscriptMode, existing: ChapterTranscriptSummary?): Boolean {
        if (existing == null) return false
        return when (mode) {
            BatchTranscriptMode.ASR_GENERATE ->
                existing.sourceType == TranscriptSource.ASR_OFFLINE ||
                    existing.sourceType == TranscriptSource.ASR_CLOUD
            BatchTranscriptMode.NOVEL_ESTIMATE ->
                existing.sourceType == TranscriptSource.NOVEL_ALIGNED
            BatchTranscriptMode.NOVEL_PRECISE ->
                existing.sourceType == TranscriptSource.NOVEL_ALIGNED &&
                    existing.alignmentMatchedRatio != null &&
                    !existing.engineLabel.contains("估算")
        }
    }

    fun shouldAutoVoiceMatch(
        settings: AsrSettings,
        hasNovelForBook: Boolean,
        hasBoundNovelChapter: Boolean,
        existingTranscript: ChapterTranscriptSummary?,
    ): Boolean {
        if (!settings.autoVoiceMatchChapter || !hasNovelForBook) return false
        if (!hasBoundNovelChapter) return true
        return existingTranscript?.sourceType == TranscriptSource.NOVEL_ALIGNED &&
            existingTranscript.alignmentMatchedRatio?.let { it < NovelTextAligner.LOW_MATCH_RATIO } == true
    }

    fun resolveAutoAction(
        mode: AutoTranscriptMode,
        hasBoundNovel: Boolean,
        existing: ChapterTranscriptSummary?,
    ): BatchTranscriptMode? = when (mode) {
        AutoTranscriptMode.OFF -> null
        AutoTranscriptMode.AUTO_SMART -> if (hasBoundNovel) {
            BatchTranscriptMode.NOVEL_PRECISE.takeUnless { shouldSkipForBatch(it, existing) }
        } else {
            BatchTranscriptMode.ASR_GENERATE.takeIf { existing == null }
        }
        AutoTranscriptMode.NOVEL_PRECISE -> if (hasBoundNovel) {
            BatchTranscriptMode.NOVEL_PRECISE.takeUnless { shouldSkipForBatch(it, existing) }
        } else null
        AutoTranscriptMode.NOVEL_ESTIMATE -> if (hasBoundNovel) {
            BatchTranscriptMode.NOVEL_ESTIMATE.takeUnless { shouldSkipForBatch(it, existing) }
        } else null
        AutoTranscriptMode.ASR_ONLY ->
            BatchTranscriptMode.ASR_GENERATE.takeUnless { shouldSkipForBatch(it, existing) }
    }
}
