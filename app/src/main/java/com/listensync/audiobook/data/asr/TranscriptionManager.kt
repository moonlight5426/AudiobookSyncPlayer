package com.listensync.audiobook.data.asr

import androidx.core.net.toUri
import com.listensync.audiobook.data.db.Chapter
import com.listensync.audiobook.data.db.ChapterAsrCache
import com.listensync.audiobook.data.db.ChapterTranscript
import com.listensync.audiobook.data.db.NovelDao
import com.listensync.audiobook.data.db.TranscriptDao
import com.listensync.audiobook.data.db.TranscriptSegment
import com.listensync.audiobook.data.db.TranscriptSource
import com.listensync.audiobook.data.novel.NovelVoiceIndex
import com.listensync.audiobook.data.novel.NovelTextAligner
import com.listensync.audiobook.data.novel.VoiceChapterMatcher
import com.listensync.audiobook.data.prefs.AsrEngineChoice
import com.listensync.audiobook.data.prefs.AsrSettings
import com.listensync.audiobook.data.prefs.AutoTranscriptMode
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

internal class AsrFailure(
    message: String,
    cause: Throwable? = null,
    val fatalForBatch: Boolean = false,
) : IOException(message, cause)

private class AutoVoiceMatchCancelled : CancellationException("已取消自动语音匹配")

private class UnboundNovelChapterException : IOException("请先为本章选择对应的小说章节")

sealed interface TranscriptionState {
    data class Running(val progress: TranscriptionProgress) : TranscriptionState
    data class Failed(val message: String) : TranscriptionState
}

enum class VoiceMatchMode(val label: String, val description: String) {
    ANCHOR_BOOK("语音锚点匹配全书", "识别首集与校验集语音内容，自动推算偏移并匹配全书（推荐）"),
    CURRENT_CHAPTER("仅语音匹配当前集", "识别当前集语音内容，精准定位对应小说章节"),
    PER_CHAPTER_TEN("逐集语音匹配（当前起 10 集）", "逐集识别音频内容分别匹配，适合合章或无序音频"),
    PER_CHAPTER_ALL("逐集语音匹配（全书全部）", "逐集识别全书音频内容匹配，最精准但耗时较长"),
}

data class VoiceMatchTaskState(
    val bookId: String,
    val mode: VoiceMatchMode,
    val total: Int,
    val completed: Int = 0,
    val matched: Int = 0,
    val failed: Int = 0,
    val currentChapterTitle: String? = null,
    val lastMatchedLabel: String? = null,
    val running: Boolean = true,
    val lastError: String? = null,
    val automatic: Boolean = false,
) {
    val processed: Int get() = completed + failed
}

/** Job ownership stays on the main thread. Audio work is serialized off the main thread. */
class TranscriptionManager(
    private val scope: CoroutineScope,
    private val dao: TranscriptDao,
    private val novels: NovelDao,
    private val extractor: AudioChunkExtractor,
    private val models: OfflineModelRepository,
    private val cloud: OkHttpClient,
) {
    private val queue = Mutex()
    private val jobs = mutableMapOf<String, Job>()
    private val autoJobs = mutableSetOf<String>()
    private val batchJobs = mutableMapOf<String, Job>()
    private val voiceMatchJobs = mutableMapOf<String, Job>()
    private val autoFailedKeys = mutableSetOf<String>()
    private val autoVoiceMatchJobs = mutableMapOf<String, Job>()
    private val autoVoiceMatchFailedKeys = mutableSetOf<AutoVoiceMatchKey>()
    private val autoVoiceMatchHits = mutableMapOf<AutoVoiceMatchKey, String>()
    private var previousAutoConfiguration: Pair<AsrSettings, Int>? = null

    private data class AutoVoiceMatchKey(
        val bookId: String,
        val chapterId: String,
        val novelImportedAtMs: Long,
        val engine: AsrEngineChoice,
        val baseUrl: String,
        val model: String,
    )
    private val _states = MutableStateFlow<Map<String, TranscriptionState>>(emptyMap())
    val states = _states.asStateFlow()
    private val _batchStates = MutableStateFlow<Map<String, BatchTranscriptionState>>(emptyMap())
    val batchStates = _batchStates.asStateFlow()
    private val _voiceMatchStates = MutableStateFlow<Map<String, VoiceMatchTaskState>>(emptyMap())
    val voiceMatchStates = _voiceMatchStates.asStateFlow()

    fun generate(chapter: Chapter, settings: AsrSettings) {
        clearAutoFailuresFor(chapter.id)
        launchChapterJob(chapter.id) { executeGenerate(chapter, settings) }
    }

    fun alignNovel(
        chapter: Chapter,
        durationMs: Long,
        precise: Boolean,
        settings: AsrSettings?,
    ) {
        clearAutoFailuresFor(chapter.id)
        launchChapterJob(chapter.id, if (precise) "读取语音锚点" else "估算文稿时间") {
            executeAlignNovel(chapter, durationMs, precise, settings)
        }
    }

    fun startBatch(
        bookId: String,
        chapters: List<Chapter>,
        mode: BatchTranscriptMode,
        settings: AsrSettings?,
        skipExisting: Boolean = true,
    ) {
        if (batchJobs[bookId]?.isActive == true) return
        val interruptedMatches = autoVoiceMatchJobs.values.toList()
        interruptedMatches.forEach { it.cancel() }
        val targets = chapters.filter { it.bookId == bookId }
        if (targets.isEmpty()) {
            updateBatch(bookId, BatchTranscriptionState(bookId, mode, 0, running = false, lastError = "没有可处理的章节"))
            return
        }
        val initial = BatchTranscriptionState(bookId, mode, targets.size, running = true)
        updateBatch(bookId, initial)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var state = initial
            try {
                interruptedMatches.forEach { it.join() }
                // Cancel pending automatic tasks for this book so batch work runs cleanly in order.
                for (chapter in targets) {
                    if (chapter.id in autoJobs) jobs[chapter.id]?.cancelAndJoin()
                }
                val summaryMap = if (skipExisting) {
                    dao.bookSummaries(bookId).associateBy { it.chapterId }
                } else emptyMap()

                for (chapter in targets) {
                    currentCoroutineContext().ensureActive()
                    clearAutoFailuresFor(chapter.id)
                    state = state.copy(currentChapterTitle = chapter.title)
                    updateBatch(bookId, state)

                    if (chapter.id in jobs) {
                        state = state.copy(skipped = state.skipped + 1)
                        updateBatch(bookId, state)
                        continue
                    }
                    if (skipExisting && TranscriptBatchPlanner.shouldSkipForBatch(mode, summaryMap[chapter.id])) {
                        state = state.copy(skipped = state.skipped + 1)
                        updateBatch(bookId, state)
                        continue
                    }
                    if (mode != BatchTranscriptMode.ASR_GENERATE && novels.boundChapter(chapter.bookId, chapter.id) == null) {
                        state = state.copy(skipped = state.skipped + 1)
                        updateBatch(bookId, state)
                        continue
                    }

                    val initialPhase = when (mode) {
                        BatchTranscriptMode.ASR_GENERATE -> "等待识别"
                        BatchTranscriptMode.NOVEL_PRECISE -> "读取语音锚点"
                        BatchTranscriptMode.NOVEL_ESTIMATE -> "估算文稿时间"
                    }
                    update(chapter.id, TranscriptionState.Running(TranscriptionProgress(initialPhase)))
                    try {
                        when (mode) {
                            BatchTranscriptMode.ASR_GENERATE -> executeGenerate(
                                chapter,
                                settings ?: throw AsrFailure("请先配置语音识别引擎", fatalForBatch = true),
                            )
                            BatchTranscriptMode.NOVEL_PRECISE -> executeAlignNovel(
                                chapter, chapter.durationMs, precise = true, settings = settings,
                            )
                            BatchTranscriptMode.NOVEL_ESTIMATE -> executeAlignNovel(
                                chapter, chapter.durationMs, precise = false, settings = settings,
                            )
                        }
                        update(chapter.id, null)
                        state = state.copy(completed = state.completed + 1)
                        updateBatch(bookId, state)
                    } catch (cancelled: CancellationException) {
                        update(chapter.id, null)
                        throw cancelled
                    } catch (_: UnboundNovelChapterException) {
                        update(chapter.id, null)
                        state = state.copy(skipped = state.skipped + 1)
                        updateBatch(bookId, state)
                    } catch (error: Exception) {
                        val message = failureMessage(error)
                        update(chapter.id, TranscriptionState.Failed(message))
                        if (isFatalBatchError(error)) {
                            state = state.copy(
                                failed = state.failed + 1,
                                running = false,
                                currentChapterTitle = null,
                                lastError = message,
                            )
                            updateBatch(bookId, state)
                            return@launch
                        }
                        state = state.copy(failed = state.failed + 1, lastError = message)
                        updateBatch(bookId, state)
                    }
                }
                state = state.copy(running = false, currentChapterTitle = null)
                updateBatch(bookId, state)
            } catch (cancelled: CancellationException) {
                state = state.copy(running = false, currentChapterTitle = null, lastError = "已取消批量处理")
                updateBatch(bookId, state)
                throw cancelled
            }
        }
        batchJobs[bookId] = job
        job.invokeOnCompletion {
            scope.launch { batchJobs.remove(bookId, job) }
        }
        job.start()
    }

    fun cancelBatch(bookId: String) {
        batchJobs[bookId]?.cancel()
    }

    fun dismissBatch(bookId: String) {
        if (batchJobs[bookId]?.isActive == true) return
        _batchStates.update { it - bookId }
    }

    fun startVoiceChapterMatch(
        bookId: String,
        chapters: List<Chapter>,
        mode: VoiceMatchMode,
        currentChapterId: String?,
        skipIntroSeconds: Int,
        cascadeCurrent: Boolean,
        settings: AsrSettings?,
        onMappingsChanged: () -> Unit = {},
    ) {
        if (voiceMatchJobs[bookId]?.isActive == true) return
        val ordered = chapters.filter { it.bookId == bookId }.sortedBy(Chapter::ordinal)
        if (ordered.isEmpty()) {
            updateVoiceMatch(bookId, VoiceMatchTaskState(bookId, mode, 0, running = false, lastError = "没有可匹配的音频章节"))
            return
        }
        val activeSettings = settings
        if (activeSettings == null) {
            updateVoiceMatch(bookId, VoiceMatchTaskState(bookId, mode, 0, running = false, lastError = "请先在 ASR 设置中配置语音识别引擎"))
            return
        }

        val currentIdx = ordered.indexOfFirst { it.id == currentChapterId }.takeIf { it >= 0 } ?: 0
        val targetChapters = when (mode) {
            VoiceMatchMode.ANCHOR_BOOK -> {
                val checkIdx = minOf(ordered.lastIndex, maxOf(2, ordered.size / 3))
                listOf(0, currentIdx, checkIdx).distinct().sorted().take(3).map { ordered[it] to it }
            }
            VoiceMatchMode.CURRENT_CHAPTER -> listOf(ordered[currentIdx] to currentIdx)
            VoiceMatchMode.PER_CHAPTER_TEN -> TranscriptBatchPlanner.selectChapters(ordered, currentChapterId, BatchScope.NEXT_TEN)
                .map { ch -> ch to ordered.indexOfFirst { it.id == ch.id } }
            VoiceMatchMode.PER_CHAPTER_ALL -> ordered.mapIndexed { idx, ch -> ch to idx }
        }

        clearAutoFailuresForBook(ordered)
        val interruptedMatches = autoVoiceMatchJobs.values.toList()
        interruptedMatches.forEach { it.cancel() }
        val initial = VoiceMatchTaskState(bookId, mode, targetChapters.size, running = true)
        updateVoiceMatch(bookId, initial)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var state = initial
            try {
                interruptedMatches.forEach { it.join() }
                val summaries = novels.chapterSummaries(bookId)
                if (summaries.isEmpty()) {
                    updateVoiceMatch(bookId, state.copy(running = false, lastError = "请先导入对应小说"))
                    return@launch
                }

                var voiceIndex: NovelVoiceIndex? = null
                val anchorMatches = linkedMapOf<Int, Int>()
                var lastOrdinal: Int? = null
                var updatedAny = false

                for ((chapter, audioIndex) in targetChapters) {
                    currentCoroutineContext().ensureActive()
                    state = state.copy(currentChapterTitle = chapter.title)
                    updateVoiceMatch(bookId, state)
                    try {
                        val sampleText = captureSampleText(chapter, skipIntroSeconds, activeSettings)
                        val preferred = lastOrdinal?.plus(1) ?: if (mode == VoiceMatchMode.ANCHOR_BOOK) audioIndex else null
                        val hit = withContext(Dispatchers.Default) {
                            val coroutine = currentCoroutineContext()
                            val index = voiceIndex ?: loadVoiceIndex(bookId).also { voiceIndex = it }
                            VoiceChapterMatcher.match(sampleText, index, preferred, coroutine::ensureActive)
                        }
                        if (hit != null) {
                            lastOrdinal = hit.ordinal
                            when (mode) {
                                VoiceMatchMode.ANCHOR_BOOK -> anchorMatches[audioIndex] = hit.ordinal
                                VoiceMatchMode.CURRENT_CHAPTER -> {
                                    novels.bind(bookId, chapter.id, hit.novelId, cascadeFollowing = cascadeCurrent)
                                    updatedAny = true
                                }
                                VoiceMatchMode.PER_CHAPTER_TEN, VoiceMatchMode.PER_CHAPTER_ALL -> {
                                    novels.applyPartialMappings(bookId, mapOf(hit.novelId to chapter.id))
                                    updatedAny = true
                                }
                            }
                            state = state.copy(
                                completed = state.completed + 1,
                                matched = state.matched + 1,
                                lastMatchedLabel = "${chapter.title} → ${hit.title}",
                            )
                        } else {
                            state = state.copy(completed = state.completed + 1)
                        }
                        updateVoiceMatch(bookId, state)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        val message = failureMessage(error)
                        state = state.copy(failed = state.failed + 1, lastError = message)
                        if (isFatalBatchError(error)) {
                            updateVoiceMatch(bookId, state.copy(running = false, currentChapterTitle = null))
                            return@launch
                        }
                        updateVoiceMatch(bookId, state)
                    }
                }

                var finalError = state.lastError
                if (mode == VoiceMatchMode.ANCHOR_BOOK) {
                    if (anchorMatches.isEmpty()) {
                        finalError = finalError ?: "未能通过语音匹配到对应小说章节，可检查识别引擎或改用手动绑定"
                    } else {
                        val mappings = VoiceChapterMatcher.buildAnchorShiftMappings(ordered, summaries, anchorMatches)
                        if (mappings.isNotEmpty()) {
                            novels.rematch(bookId, mappings)
                            updatedAny = true
                            val distinctShifts = anchorMatches.entries.map { it.value - it.key }.distinct()
                            val suffix = if (distinctShifts.size > 1) {
                                "（检测到偏移变化，如有偏差可改用逐集语音匹配）"
                            } else ""
                            state = state.copy(lastMatchedLabel = "已通过语音锚点匹配全书 ${mappings.size} 章$suffix")
                        } else {
                            finalError = "语音锚点未能生成有效章节映射"
                        }
                    }
                } else if (state.matched == 0 && finalError == null) {
                    finalError = "未在小说中找到与语音高度匹配的章节"
                }

                if (updatedAny) onMappingsChanged()
                updateVoiceMatch(bookId, state.copy(running = false, currentChapterTitle = null, lastError = finalError))
            } catch (cancelled: CancellationException) {
                updateVoiceMatch(bookId, state.copy(running = false, currentChapterTitle = null, lastError = "已取消语音匹配"))
                throw cancelled
            }
        }
        voiceMatchJobs[bookId] = job
        job.invokeOnCompletion {
            scope.launch { voiceMatchJobs.remove(bookId, job) }
        }
        job.start()
    }

    fun cancelVoiceChapterMatch(bookId: String) {
        val manual = voiceMatchJobs[bookId]
        if (manual != null) manual.cancel()
        else autoVoiceMatchJobs[bookId]?.cancel(AutoVoiceMatchCancelled())
    }

    suspend fun stopAutoVoiceMatch(bookId: String) {
        autoVoiceMatchJobs[bookId]?.cancelAndJoin()
    }

    fun dismissVoiceChapterMatch(bookId: String) {
        if (voiceMatchJobs[bookId]?.isActive == true) return
        _voiceMatchStates.update { it - bookId }
    }

    private suspend fun captureSampleText(
        chapter: Chapter,
        skipIntroSeconds: Int,
        settings: AsrSettings,
    ): String {
        val existing = dao.rawAsr(chapter.id)
        if (existing != null) {
            val cues = AsrCueJson.decode(existing.cuesJson)
            if (cues.isNotEmpty()) {
                val introMs = skipIntroSeconds.coerceAtLeast(0) * 1000L
                val windowStart = if (cues.last().endMs > introMs + 10_000L) introMs else 0L
                val selected = cues.filter { it.endMs > windowStart && it.startMs <= windowStart + 90_000L }
                    .ifEmpty { cues }
                return selected.joinToString(" ") { it.text }
            }
        }

        val clipStart = chapter.clipStartMs
        val clipEnd = chapter.clipEndMs
        val availableDuration = when {
            clipEnd != null -> (clipEnd - clipStart).coerceAtLeast(0L)
            chapter.durationMs > 0 -> chapter.durationMs
            else -> 0L
        }
        val introMs = if (availableDuration > skipIntroSeconds * 1000L + 15_000L) {
            skipIntroSeconds.coerceAtLeast(0) * 1000L
        } else 0L
        val sampleStartMs = clipStart + introMs
        val maxSampleMs = 75_000L
        val sampleEndMs = when {
            clipEnd != null -> minOf(clipEnd, sampleStartMs + maxSampleMs)
            chapter.durationMs > 0 -> minOf(clipStart + chapter.durationMs, sampleStartMs + maxSampleMs)
            else -> sampleStartMs + maxSampleMs
        }.takeIf { it > sampleStartMs }
        val effectiveStartMs = if (sampleEndMs == null) clipStart else sampleStartMs
        val sampleDurationMs = ((sampleEndMs ?: clipEnd) ?: (effectiveStartMs + maxSampleMs)) - effectiveStartMs
        val coversWholeChapter = introMs == 0L && (
            (clipEnd != null && sampleEndMs != null && sampleEndMs >= clipEnd) ||
                (chapter.durationMs > 0 && sampleEndMs != null && sampleEndMs >= clipStart + chapter.durationMs)
            )

        val cues = queue.withLock {
            withContext(Dispatchers.IO) {
                withEngine(settings) { engine ->
                    val result = engine.transcribe(
                        chapter.uri.toUri(),
                        sampleDurationMs.coerceAtLeast(0L),
                        effectiveStartMs,
                        sampleEndMs,
                    ) {}
                    if (coversWholeChapter && result.isNotEmpty()) {
                        dao.saveAsrCache(
                            ChapterAsrCache(
                                chapter.id,
                                engine.label,
                                AsrCueJson.encode(result.sortedBy(TranscriptCue::startMs)),
                                System.currentTimeMillis(),
                            ),
                        )
                    }
                    result
                }
            }
        }
        if (cues.isEmpty()) throw AsrFailure("未识别到可用于匹配的语音内容")
        return cues.joinToString(" ") { it.text }
    }

    private suspend fun loadVoiceIndex(bookId: String): NovelVoiceIndex {
        val coroutine = currentCoroutineContext()
        return VoiceChapterMatcher.buildIndex(
            loadPage = { offset, limit ->
                novels.voiceMatchPage(bookId, limit, offset, VoiceChapterMatcher.MAX_NOVEL_SCAN_CHARS)
            },
            checkCancelled = coroutine::ensureActive,
        )
    }

    suspend fun autoProcessIfNeeded(
        bookId: String,
        chapters: List<Chapter>,
        currentChapterId: String,
        settings: AsrSettings,
        skipIntroSeconds: Int,
        currentDurationMs: Long?,
    ) {
        if (manualTasksRunning()) return
        val ordered = chapters.sortedBy(Chapter::ordinal)
        val index = ordered.indexOfFirst { it.id == currentChapterId }
        if (index < 0) return
        val current = ordered[index]
        var matchedCurrent = false
        if (settings.autoVoiceMatchChapter) {
            // A just-finished alignment can publish its ratio before the chapter job exits.
            jobs[current.id]?.join()
            if (manualTasksRunning()) return
            val importedAt = novels.importedAt(bookId)
            val bindingId = novels.boundChapterId(bookId, current.id)
            val existing = dao.summary(current.id)
            if (importedAt != null && !manualTasksRunning() && current.id !in jobs &&
                TranscriptBatchPlanner.shouldAutoVoiceMatch(settings, true, bindingId != null, existing)
            ) {
                val key = AutoVoiceMatchKey(bookId, current.id, importedAt, settings.engine, settings.baseUrl, settings.model)
                val bindingAlreadyConfirmed = bindingId != null && autoVoiceMatchHits[key] == bindingId
                if (key !in autoVoiceMatchFailedKeys && !bindingAlreadyConfirmed) {
                    // A new cascade may change the binding observed by an earlier preload.
                    for (chapter in ordered) {
                        if (chapter.id in autoJobs) jobs[chapter.id]?.cancelAndJoin()
                    }
                    if (!manualTasksRunning() && current.id !in jobs) {
                        matchedCurrent = autoMatchCurrent(current, key, settings, skipIntroSeconds)
                    }
                }
            }
        }

        if (settings.autoMode == AutoTranscriptMode.OFF || manualTasksRunning()) return
        val candidates = buildList {
            add(current)
            if (settings.autoPreloadNext) ordered.getOrNull(index + 1)?.let(::add)
        }
        for (chapter in candidates) {
            if (chapter.id in jobs || manualTasksRunning()) continue
            val existing = dao.summary(chapter.id)
            val bound = novels.boundChapterId(bookId, chapter.id) != null
            val action = TranscriptBatchPlanner.resolveAutoAction(
                settings.autoMode, bound, existing.takeUnless { matchedCurrent && chapter.id == currentChapterId },
            ) ?: continue
            if (manualTasksRunning()) return
            val failureKey = autoFailureKey(chapter.id, action, settings)
            if (failureKey in autoFailedKeys) continue
            val duration = currentDurationMs?.takeIf { chapter.id == currentChapterId && it > 0 } ?: chapter.durationMs
            if (action == BatchTranscriptMode.NOVEL_ESTIMATE && duration <= 0) continue

            val phase = when (action) {
                BatchTranscriptMode.ASR_GENERATE -> "自动识别中"
                BatchTranscriptMode.NOVEL_PRECISE -> "自动对齐中"
                BatchTranscriptMode.NOVEL_ESTIMATE -> "自动估算中"
            }
            launchChapterJob(chapter.id, phase, isAuto = true, onFailed = { autoFailedKeys += failureKey }) {
                when (action) {
                    BatchTranscriptMode.ASR_GENERATE -> executeGenerate(chapter, settings)
                    BatchTranscriptMode.NOVEL_PRECISE -> executeAlignNovel(chapter, duration, precise = true, settings)
                    BatchTranscriptMode.NOVEL_ESTIMATE -> executeAlignNovel(chapter, duration, precise = false, settings)
                }
            }
        }
    }

    private fun manualTasksRunning() =
        batchJobs.values.any(Job::isActive) || voiceMatchJobs.values.any(Job::isActive)

    private suspend fun autoMatchCurrent(
        chapter: Chapter,
        key: AutoVoiceMatchKey,
        settings: AsrSettings,
        skipIntroSeconds: Int,
    ): Boolean = coroutineScope {
        var matched = false
        val bookId = chapter.bookId
        val initial = VoiceMatchTaskState(
            bookId, VoiceMatchMode.CURRENT_CHAPTER, 1, currentChapterTitle = chapter.title, automatic = true,
        )
        val job = launch(start = CoroutineStart.LAZY) {
            updateVoiceMatch(bookId, initial)
            try {
                val sample = captureSampleText(chapter, skipIntroSeconds, settings)
                val hit = withContext(Dispatchers.Default) {
                    val coroutine = currentCoroutineContext()
                    VoiceChapterMatcher.matchInBatches(
                        sample,
                        loadPage = { offset, limit ->
                            novels.voiceMatchPage(bookId, limit, offset, VoiceChapterMatcher.MAX_NOVEL_SCAN_CHARS)
                        },
                        checkCancelled = coroutine::ensureActive,
                    )
                }
                if (hit == null) throw AsrFailure("未找到与语音匹配的小说章节")
                if (novels.importedAt(bookId) != key.novelImportedAtMs || manualTasksRunning()) return@launch
                currentCoroutineContext().ensureActive()
                novels.bind(bookId, chapter.id, hit.novelId, cascadeFollowing = settings.autoVoiceMatchCascade)
                // A weak recording may still align poorly even after the binding is confirmed.
                autoVoiceMatchHits[key] = hit.novelId
                matched = true
                _voiceMatchStates.update { it - bookId }
            } catch (error: CancellationException) {
                if (error is AutoVoiceMatchCancelled) autoVoiceMatchFailedKeys += key
                throw error
            } catch (error: Exception) {
                autoVoiceMatchFailedKeys += key
                if (_voiceMatchStates.value[bookId]?.automatic == true) {
                    updateVoiceMatch(bookId, initial.copy(
                        failed = 1, running = false, currentChapterTitle = null, lastError = failureMessage(error),
                    ))
                }
            } finally {
                if (_voiceMatchStates.value[bookId]?.let { it.automatic && it.running } == true) {
                    _voiceMatchStates.update { it - bookId }
                }
            }
        }
        autoVoiceMatchJobs[bookId] = job
        try {
            job.start()
            job.join()
        } finally {
            withContext(NonCancellable) { job.join() }
            autoVoiceMatchJobs.remove(bookId, job)
        }
        matched
    }

    fun cancel(chapterId: String) {
        jobs[chapterId]?.let {
            val current = _states.value[chapterId] as? TranscriptionState.Running
            update(chapterId, TranscriptionState.Running(
                TranscriptionProgress("正在取消", current?.progress?.fraction ?: 0f),
            ))
            it.cancel()
        }
    }

    fun clear(chapterId: String) {
        clearAutoFailuresFor(chapterId)
        launchChapterJob(chapterId, "清空文稿") { dao.clear(chapterId) }
    }

    fun updateAutoConfiguration(settings: AsrSettings, modelRevision: Int) {
        val configuration = settings to modelRevision
        if (previousAutoConfiguration == configuration) return
        previousAutoConfiguration = configuration
        autoFailedKeys.clear()
        autoVoiceMatchFailedKeys.clear()
        autoVoiceMatchHits.clear()
        _voiceMatchStates.update { states -> states.filterValues { !it.automatic || it.running } }
    }

    fun clearAutoFailuresForBook(chapters: List<Chapter>) {
        val ids = chapters.map(Chapter::id).toSet()
        autoFailedKeys.removeAll { it.substringBefore(':') in ids }
        autoVoiceMatchFailedKeys.removeAll { it.chapterId in ids }
        autoVoiceMatchHits.keys.removeAll { it.chapterId in ids }
        val bookId = chapters.firstOrNull()?.bookId
        if (bookId != null) {
            _voiceMatchStates.update { states ->
                if (states[bookId]?.let { it.automatic && !it.running } == true) states - bookId else states
            }
        }
    }

    private fun clearAutoFailuresFor(chapterId: String) {
        autoFailedKeys.removeAll { it.startsWith("$chapterId:") }
        autoVoiceMatchFailedKeys.removeAll { it.chapterId == chapterId }
        autoVoiceMatchHits.keys.removeAll { it.chapterId == chapterId }
    }

    private fun autoFailureKey(chapterId: String, action: BatchTranscriptMode, settings: AsrSettings): String =
        "$chapterId:${action.name}:${settings.engine.name}:${settings.baseUrl}:${settings.model}"

    private suspend fun executeGenerate(chapter: Chapter, settings: AsrSettings) {
        val result = capture(chapter, settings)
        if (result.cues.isEmpty()) throw AsrFailure("本章未识别到语音")
        currentCoroutineContext().ensureActive()
        update(chapter.id, TranscriptionState.Running(TranscriptionProgress("保存文稿", 1f)))
        dao.replaceAsr(result.transcript, segments(chapter.id, result.cues), result.cache)
    }

    private suspend fun executeAlignNovel(
        chapter: Chapter,
        durationMs: Long,
        precise: Boolean,
        settings: AsrSettings?,
    ) {
        val novel = novels.boundChapter(chapter.bookId, chapter.id)
            ?: throw UnboundNovelChapterException()
        // Save old M2 ASR output before any novel transcript replaces the visible document.
        val existing = dao.rawAsr(chapter.id)
        val cache = if (precise && existing == null) {
            val result = capture(chapter, settings ?: throw AsrFailure("请先配置语音识别引擎", fatalForBatch = true))
            dao.saveAsrCache(result.cache)
            result.cache
        } else existing

        val targetDuration = durationMs.takeIf { it > 0 } ?: chapter.durationMs
        update(chapter.id, TranscriptionState.Running(TranscriptionProgress("对齐小说原文", .98f)))
        val result = withContext(Dispatchers.Default) {
            val coroutine = currentCoroutineContext()
            if (precise && cache != null) {
                val anchors = AsrCueJson.decode(cache.cuesJson)
                NovelTextAligner.alignWithAsr(novel.content, anchors, targetDuration, coroutine::ensureActive)
            } else {
                if (targetDuration <= 0) throw AsrFailure("等待音频时长读取后可开始估算")
                NovelTextAligner.alignByDurationEstimate(novel.content, targetDuration)
            }
        }
        val label = if (precise && cache != null) {
            val suffix = if (result.isEstimated) " · 估算" else ""
            "小说对齐 · ${cache.engineLabel}$suffix"
        } else "小说文稿（按时长估算）"
        val transcript = ChapterTranscript(
            chapter.id, TranscriptSource.NOVEL_ALIGNED, label, System.currentTimeMillis(),
            alignmentMatchedRatio = result.matchedRatio.takeIf { precise },
        )
        currentCoroutineContext().ensureActive()
        update(chapter.id, TranscriptionState.Running(TranscriptionProgress("保存文稿", 1f)))
        if (!dao.replaceNovel(chapter.bookId, novel.id, transcript, segments(chapter.id, result.cues))) {
            throw AsrFailure("小说章节已切换，请为新章节重新同步")
        }
    }

    private suspend fun capture(chapter: Chapter, settings: AsrSettings): CapturedAsr = queue.withLock {
        withContext(Dispatchers.IO) {
            update(chapter.id, TranscriptionState.Running(TranscriptionProgress("准备识别引擎")))
            withEngine(settings) { runEngine(chapter, it) }
        }
    }

    private suspend fun <T> withEngine(
        settings: AsrSettings,
        action: suspend (TranscriptionEngine) -> T,
    ): T = when (settings.engine) {
        AsrEngineChoice.OFFLINE -> models.withRecognizer { model, recognizer ->
            action(SherpaTranscriptionEngine(extractor, model, recognizer))
        }
        AsrEngineChoice.CLOUD -> action(WhisperTranscriptionEngine(extractor, cloud, settings))
    }

    private suspend fun runEngine(chapter: Chapter, engine: TranscriptionEngine): CapturedAsr {
        val results = engine.transcribe(chapter.uri.toUri(), chapter.durationMs, chapter.clipStartMs, chapter.clipEndMs) {
            update(chapter.id, TranscriptionState.Running(it))
        }.sortedBy(TranscriptCue::startMs)
        val updated = System.currentTimeMillis()
        val transcript = ChapterTranscript(chapter.id, engine.source, engine.label, updated)
        val cache = ChapterAsrCache(chapter.id, engine.label, AsrCueJson.encode(results), updated)
        return CapturedAsr(transcript, cache, results)
    }

    private fun segments(chapterId: String, cues: List<TranscriptCue>) = cues.mapIndexed { index, cue ->
        TranscriptSegment(chapterId = chapterId, ordinal = index, startMs = cue.startMs, endMs = cue.endMs, text = cue.text)
    }

    private data class CapturedAsr(
        val transcript: ChapterTranscript,
        val cache: ChapterAsrCache,
        val cues: List<TranscriptCue>,
    )

    private fun launchChapterJob(
        chapterId: String,
        phase: String = "等待识别",
        isAuto: Boolean = false,
        onFailed: () -> Unit = {},
        action: suspend () -> Unit,
    ) {
        if (chapterId in jobs) return
        update(chapterId, TranscriptionState.Running(TranscriptionProgress(phase)))
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                action()
                update(chapterId, null)
            } catch (error: CancellationException) {
                update(chapterId, null)
                throw error
            } catch (error: Exception) {
                onFailed()
                update(chapterId, TranscriptionState.Failed(failureMessage(error)))
            }
        }
        jobs[chapterId] = job
        if (isAuto) autoJobs += chapterId
        job.invokeOnCompletion {
            // Remove ownership on the main thread even when a queued job is cancelled before entry.
            scope.launch {
                jobs.remove(chapterId, job)
                autoJobs.remove(chapterId)
                if (_states.value[chapterId] is TranscriptionState.Running) update(chapterId, null)
            }
        }
        job.start()
    }

    private fun isFatalBatchError(error: Exception): Boolean =
        (error is AsrFailure && error.fatalForBatch) || error is IllegalArgumentException

    private fun failureMessage(error: Exception): String = when (error) {
        is AsrFailure, is UnboundNovelChapterException, is IllegalArgumentException ->
            error.message ?: "识别配置无效"
        is SecurityException -> "无法读取章节音频，请检查文件访问权限"
        is IOException -> error.message ?: "无法读取音频或连接识别服务"
        else -> "文稿操作失败，请检查源文件或模型"
    }

    private fun update(id: String, value: TranscriptionState?) =
        _states.update { states -> if (value == null) states - id else states + (id to value) }

    private fun updateBatch(bookId: String, value: BatchTranscriptionState) =
        _batchStates.update { states -> states + (bookId to value) }

    private fun updateVoiceMatch(bookId: String, value: VoiceMatchTaskState) =
        _voiceMatchStates.update { states -> states + (bookId to value) }
}
