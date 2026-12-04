package com.listensync.audiobook

import android.app.Application
import android.net.Uri
import androidx.annotation.OptIn
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.listensync.audiobook.data.asr.BatchScope
import com.listensync.audiobook.data.asr.BatchTranscriptMode
import com.listensync.audiobook.data.asr.TranscriptBatchPlanner
import com.listensync.audiobook.data.asr.VoiceMatchMode
import com.listensync.audiobook.data.comments.CommentRule
import com.listensync.audiobook.data.db.Chapter
import com.listensync.audiobook.data.db.CustomCommentSource
import com.listensync.audiobook.data.db.ShelfBook
import com.listensync.audiobook.data.novel.ChapterMatcher
import com.listensync.audiobook.data.prefs.CommentSearchOverride
import com.listensync.audiobook.data.prefs.CommentSettings
import java.util.UUID
import com.listensync.audiobook.data.prefs.AsrSettings
import com.listensync.audiobook.data.prefs.AutoTranscriptMode
import com.listensync.audiobook.data.prefs.PlaybackSettings
import com.listensync.audiobook.player.PlayerController
import com.listensync.audiobook.player.ChapterSkips
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = application.appContainer
    val player = PlayerController(application, viewModelScope)
    val playback = player.state
    val positionMs = player.positionMs
    val sleepTimer = player.sleepTimer
    val shelf: StateFlow<List<ShelfBook>?> = container.library.observeShelf()
        .catch { emit(emptyList()); messagesChannel.send("读取书架失败") }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val settings = container.preferences.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlaybackSettings())

    val asrSettings = container.asrPreferences.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val transcription get() = container.transcription
    val batchTranscriptions get() = container.transcription.batchStates
    val voiceMatches get() = container.transcription.voiceMatchStates
    val offlineModels get() = container.offlineModels
    private val autoTrigger = MutableStateFlow(0)

    fun observeTranscript(chapterId: String) = container.transcripts.observe(chapterId)

    suspend fun saveAsrSettings(settings: AsrSettings) {
        container.asrPreferences.save(settings)
    }

    fun setAutoTranscriptOptions(
        mode: AutoTranscriptMode?,
        preloadNext: Boolean?,
        voiceMatchChapter: Boolean?,
        voiceMatchCascade: Boolean?,
    ) {
        viewModelScope.launch {
            try {
                container.asrPreferences.setAutoOptions(mode, preloadNext, voiceMatchChapter, voiceMatchCascade)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                messagesChannel.send("无法保存自动处理设置")
            }
        }
    }

    fun startTranscriptBatch(
        bookId: String,
        chapters: List<Chapter>,
        currentChapterId: String?,
        scope: BatchScope,
        mode: BatchTranscriptMode,
        skipExisting: Boolean,
    ) {
        val targets = TranscriptBatchPlanner.selectChapters(chapters, currentChapterId, scope)
        container.transcription.startBatch(bookId, targets, mode, asrSettings.value, skipExisting)
    }

    fun cancelTranscriptBatch(bookId: String) = container.transcription.cancelBatch(bookId)

    fun dismissTranscriptBatch(bookId: String) = container.transcription.dismissBatch(bookId)

    fun startVoiceChapterMatch(
        bookId: String,
        chapters: List<Chapter>,
        mode: VoiceMatchMode,
        currentChapterId: String?,
        skipIntroSeconds: Int,
        cascadeCurrent: Boolean,
    ) {
        container.transcription.startVoiceChapterMatch(
            bookId = bookId,
            chapters = chapters,
            mode = mode,
            currentChapterId = currentChapterId,
            skipIntroSeconds = skipIntroSeconds,
            cascadeCurrent = cascadeCurrent,
            settings = asrSettings.value,
            onMappingsChanged = { autoTrigger.value++ },
        )
    }

    fun cancelVoiceChapterMatch(bookId: String) = container.transcription.cancelVoiceChapterMatch(bookId)

    fun dismissVoiceChapterMatch(bookId: String) = container.transcription.dismissVoiceChapterMatch(bookId)

    private val _novelBusy = MutableStateFlow(false)
    val novelBusy = _novelBusy.asStateFlow()

    fun observeNovel(bookId: String) = container.novels.observe(bookId)

    fun importNovel(bookId: String, uri: Uri) = editNovel(bookId, "小说导入失败") {
        val novel = container.novelImporter.import(bookId, uri)
        container.transcription.clearAutoFailuresForBook(container.library.chapters(bookId))
        autoTrigger.value++
        "已关联《${novel.title}》，共 ${novel.chapterCount} 章"
    }

    fun bindNovel(bookId: String, audioId: String, novelId: String, cascadeFollowing: Boolean = false) =
        editNovel(bookId, "章节绑定失败") {
            container.novels.bind(bookId, audioId, novelId, cascadeFollowing)
            container.transcription.clearAutoFailuresForBook(container.library.chapters(bookId))
            autoTrigger.value++
            if (cascadeFollowing) "已顺延更新后续对应小说章节" else "已更新对应小说章节"
        }

    fun rematchNovel(bookId: String) = editNovel(bookId, "重新匹配失败") {
        val audio = container.library.chapters(bookId)
        val summaries = container.novels.chapterSummaries(bookId)
        val bookTitle = container.library.book(bookId)?.title
        require(audio.isNotEmpty() && summaries.isNotEmpty()) { "暂无可匹配的章节" }
        val mappings = ChapterMatcher.match(audio, summaries, bookTitle)
        container.novels.rematch(bookId, mappings)
        container.transcription.clearAutoFailuresForBook(audio)
        autoTrigger.value++
        "已重新智能匹配 ${mappings.size} 个章节"
    }

    fun removeNovel(bookId: String) = editNovel(bookId, "移除小说失败") {
        container.novels.remove(bookId)
        container.transcription.clearAutoFailuresForBook(container.library.chapters(bookId))
        "已移除关联小说"
    }

    private fun editNovel(bookId: String, failure: String, action: suspend () -> String) {
        if (_novelBusy.value) return
        _novelBusy.value = true
        viewModelScope.launch {
            try {
                container.transcription.stopAutoVoiceMatch(bookId)
                messagesChannel.send(action())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IllegalArgumentException) {
                messagesChannel.send(error.message ?: failure)
            } catch (error: java.nio.charset.CharacterCodingException) {
                messagesChannel.send("无法识别 TXT 编码")
            } catch (error: java.io.IOException) {
                messagesChannel.send(error.message ?: failure)
            } catch (_: Exception) {
                messagesChannel.send("$failure，请检查文件格式")
            } finally {
                _novelBusy.value = false
            }
        }
    }

    val comments get() = container.comments
    val commentSettings: StateFlow<CommentSettings?> = container.commentPreferences.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val customCommentSources = container.commentDao.observeCustomSources()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun observeCommentOverride(bookId: String, chapterId: String) =
        container.commentPreferences.searchOverride(bookId, chapterId)

    suspend fun saveCommentOverride(bookId: String, chapterId: String, override: CommentSearchOverride) =
        container.commentPreferences.saveSearchOverride(bookId, chapterId, override)

    fun setAutoFetchComments(enabled: Boolean) = updateCommentSettings {
        container.commentPreferences.setAutoFetch(enabled)
    }

    fun setCommentBuiltInEnabled(id: String, enabled: Boolean) = updateCommentSettings {
        container.commentPreferences.setBuiltInEnabled(id, enabled)
    }

    fun setCustomCommentEnabled(id: String, enabled: Boolean) = updateCommentSettings {
        container.commentDao.setCustomEnabled(id, enabled)
    }

    fun deleteCustomCommentSource(id: String) = updateCommentSettings {
        container.commentDao.removeCustomSource(id)
    }

    suspend fun saveCustomCommentSource(existing: CustomCommentSource?, name: String, ruleJson: String) {
        require(name.isNotBlank() && name.length <= 64) { "请输入 1 至 64 字的来源名称" }
        CommentRule.parse(ruleJson)
        container.commentDao.saveCustomSource(
            CustomCommentSource(
                existing?.id ?: UUID.randomUUID().toString(), name.trim(), existing?.enabled ?: true,
                ruleJson.trim(), System.currentTimeMillis(),
            ),
        )
    }

    private fun updateCommentSettings(action: suspend () -> Unit) = viewModelScope.launch {
        try {
            action()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            messagesChannel.send("无法保存评论源设置")
        }
    }

    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val messagesChannel = Channel<String>(Channel.BUFFERED)
    val messages = messagesChannel.receiveAsFlow()

    init {
        viewModelScope.launch {
            try {
                player.connect()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                messagesChannel.send("播放服务连接失败，打开书籍时将重试")
            }
        }
        viewModelScope.launch {
            val manualBusy = combine(batchTranscriptions, voiceMatches, novelBusy) { batches, matches, editing ->
                editing || batches.values.any { it.running } || matches.values.any { it.running && !it.automatic }
            }.distinctUntilChanged()
            val autoSettings = combine(
                container.asrPreferences.settings.distinctUntilChanged(),
                offlineModels.revision,
            ) { settings, revision -> settings to revision }
            combine(
                playback.map { it.bookId to it.chapterId }.distinctUntilChanged(),
                autoSettings,
                autoTrigger,
                manualBusy,
            ) { target, settings, _, busy ->
                Triple(target, settings, busy)
            }.collectLatest { (target, configuration, busy) ->
                val (bookId, chapterId) = target
                val (settings, revision) = configuration
                container.transcription.updateAutoConfiguration(settings, revision)
                if (busy || bookId == null || chapterId == null) return@collectLatest
                if (settings.autoMode == AutoTranscriptMode.OFF && !settings.autoVoiceMatchChapter) return@collectLatest
                val chapters = container.library.chapters(bookId)
                val book = container.library.book(bookId) ?: return@collectLatest
                val starts = playback.map { it.playRequested }.distinctUntilChanged().filter { it }
                val durationReady = playback.map { it.durationMs }.distinctUntilChanged().drop(1).filter { it != null }
                val weakAlignment = container.transcripts.observeSummary(chapterId)
                    .map { TranscriptBatchPlanner.shouldAutoVoiceMatch(settings, true, true, it) }
                    .distinctUntilChanged().drop(1).filter { it }
                merge(starts.map { Unit }, durationReady.map { Unit }, weakAlignment.map { Unit }).collect {
                    val active = playback.value
                    if (active.bookId == bookId && active.chapterId == chapterId && active.playRequested) {
                        container.transcription.autoProcessIfNeeded(
                            bookId, chapters, chapterId, settings, book.skipIntroSeconds, active.durationMs,
                        )
                    }
                }
            }
        }
    }

    suspend fun loadBook(bookId: String) = container.library.contents(bookId)
        ?.takeIf { player.openBook(bookId) }

    fun setSleepTimer(minutes: Int) = updatePlaybackOptions("无法设置睡眠定时") { player.setSleepTimer(minutes) }

    fun updateChapterSkips(bookId: String, skips: ChapterSkips) =
        updatePlaybackOptions("无法保存片头片尾设置") { player.updateChapterSkips(bookId, skips) }

    private fun updatePlaybackOptions(failure: String, update: suspend () -> Boolean) = viewModelScope.launch {
        try {
            if (!update()) messagesChannel.send(failure)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            messagesChannel.send(failure)
        }
    }

    suspend fun takeNotificationPrompt(): Boolean = try {
        container.preferences.takeNotificationPrompt()
    } catch (_: java.io.IOException) {
        false
    }

    fun importFolder(uri: Uri) = changeLibrary("导入失败") {
        val book = container.importer.importFolder(uri)
        "已导入《${book.title}》，共 ${book.chapterCount} 章"
    }

    fun importFiles(uris: List<Uri>) = changeLibrary("导入失败") {
        val book = container.importer.importFiles(uris)
        "已导入《${book.title}》，共 ${book.chapterCount} 章"
    }

    fun deleteBook(id: String) = changeLibrary("删除失败") {
        check(player.deleteBook(id))
        "已移除书籍"
    }

    private fun changeLibrary(failure: String, action: suspend () -> String) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                messagesChannel.send(action())
            } catch (error: CancellationException) {
                throw error
            } catch (_: SecurityException) {
                messagesChannel.send("$failure，无法保留文件访问权限")
            } catch (error: IllegalArgumentException) {
                messagesChannel.send(error.message ?: failure)
            } catch (_: Exception) {
                messagesChannel.send("$failure，请检查文件是否仍可读取")
            } finally {
                _busy.value = false
            }
        }
    }

    override fun onCleared() = player.close()
}
