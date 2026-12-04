package com.listensync.audiobook

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.listensync.audiobook.data.db.BookContents
import com.listensync.audiobook.data.prefs.AutoTranscriptMode
import com.listensync.audiobook.player.ChapterSkips
import com.listensync.audiobook.ui.library.ImportOptions
import com.listensync.audiobook.ui.library.LibraryScreen
import com.listensync.audiobook.ui.player.AsrSettingsScreen
import com.listensync.audiobook.ui.player.ChapterCommentsRoute
import com.listensync.audiobook.ui.player.CommentSourcesScreen
import com.listensync.audiobook.ui.player.PlayerScreen
import com.listensync.audiobook.ui.player.PlaybackGuideDialog
import com.listensync.audiobook.ui.player.NovelControls
import com.listensync.audiobook.data.asr.TranscriptionState
import com.listensync.audiobook.ui.player.TranscriptBatchSheet
import com.listensync.audiobook.ui.player.TranscriptPane
import com.listensync.audiobook.ui.theme.ListenSyncTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()
    private val openCurrentPlayer = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)
        setContent { ListenSyncTheme { ListenSyncApp() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        model.player.visible = true
    }

    override fun onStop() {
        model.player.visible = false
        super.onStop()
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == ACTION_OPEN_PLAYER) openCurrentPlayer.value = true
    }

    @Composable
    private fun ListenSyncApp() {
        val nav = rememberNavController()
        val currentEntry by nav.currentBackStackEntryAsState()
        val books by model.shelf.collectAsStateWithLifecycle()
        val playback by model.playback.collectAsStateWithLifecycle()
        val sleepTimer by model.sleepTimer.collectAsStateWithLifecycle()
        val settings by model.settings.collectAsStateWithLifecycle()
        val asrSettings by model.asrSettings.collectAsStateWithLifecycle()
        val busy by model.busy.collectAsStateWithLifecycle()
        val openCurrent by openCurrentPlayer.collectAsStateWithLifecycle()
        val snackbar = remember { SnackbarHostState() }
        val context = LocalContext.current

        var showImport by rememberSaveable { mutableStateOf(false) }
        var showPlaybackGuide by rememberSaveable { mutableStateOf(false) }
        var showNotificationPrompt by rememberSaveable { mutableStateOf(false) }
        val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
            if (it != null) model.importFolder(it)
        }
        val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            if (it != null) model.importFiles(listOf(it))
        }
        val multiplePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
            if (it.isNotEmpty()) model.importFiles(it)
        }
        val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

        fun toggle(bookId: String) {
            val startingPlayback = model.player.togglePlayback(bookId)
            if (startingPlayback && Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                lifecycleScope.launch {
                    if (model.takeNotificationPrompt()) showNotificationPrompt = true
                }
            }
        }

        fun openPlayer(bookId: String) {
            if (currentEntry?.arguments?.getString("bookId") == bookId) return
            nav.navigate("player/$bookId") {
                popUpTo("library")
                launchSingleTop = true
            }
        }

        LaunchedEffect(Unit) { model.messages.collect { snackbar.showSnackbar(it) } }
        LaunchedEffect(openCurrent, playback.bookId, currentEntry) {
            val bookId = playback.bookId
            if (openCurrent && bookId != null && currentEntry != null) {
                openCurrentPlayer.value = false
                openPlayer(bookId)
            }
        }

        Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
            NavHost(nav, startDestination = "library", modifier = Modifier.padding(padding)) {
                composable("library") {
                    LibraryScreen(
                        books, playback, model.positionMs, busy, appContainer.artwork::file,
                        onImport = { showImport = true }, onOpen = ::openPlayer,
                        onDelete = model::deleteBook, onToggle = ::toggle,
                        onPlaybackGuide = { showPlaybackGuide = true },
                    )
                }
                composable("player/{bookId}", arguments = listOf(navArgument("bookId") { type = NavType.StringType })) { entry ->
                    val bookId = checkNotNull(entry.arguments?.getString("bookId"))
                    val observedNovel = remember(bookId) { model.observeNovel(bookId) }
                    val novel by observedNovel.collectAsStateWithLifecycle(initialValue = null)
                    val novelBusy by model.novelBusy.collectAsStateWithLifecycle()
                    val novelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                        if (uri != null) model.importNovel(bookId, uri)
                    }
                    var contents by remember(bookId) { mutableStateOf<BookContents?>(null) }
                    var loadFailed by remember(bookId) { mutableStateOf(false) }
                    var reloadCount by remember { mutableIntStateOf(0) }
                    LaunchedEffect(bookId, reloadCount) {
                        loadFailed = false
                        try {
                            contents = model.loadBook(bookId)
                            loadFailed = contents == null
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            loadFailed = true
                        }
                    }

                    val loaded = contents
                    if (loaded != null && !loadFailed) {
                        val book = books?.firstOrNull { it.book.id == bookId }?.book ?: loaded.book
                        val batchStates by model.batchTranscriptions.collectAsStateWithLifecycle()
                        val batchState = batchStates[bookId]
                        val voiceMatchStates by model.voiceMatches.collectAsStateWithLifecycle()
                        val voiceMatchState = voiceMatchStates[bookId]
                        var showBatchSheet by rememberSaveable(bookId) { mutableStateOf(false) }
                        val activeChapterId = if (playback.bookId == bookId) {
                            playback.chapterId
                        } else {
                            loaded.progress?.chapterId ?: loaded.chapters.firstOrNull()?.id
                        }
                        PlayerScreen(
                            contents = loaded,
                            playback = playback,
                            positionMs = model.positionMs,
                            sleepTimer = sleepTimer,
                            chapterSkips = ChapterSkips(book.skipIntroSeconds, book.skipOutroSeconds),
                            settings = settings,
                            artworkFile = appContainer.artwork.file(bookId).takeIf { loaded.book.hasArtwork },
                            onBack = { nav.popBackStack() },
                            onToggle = { toggle(bookId) },
                            onSeek = { model.player.seek(bookId, it) },
                            onSkip = { model.player.skip(bookId, it) },
                            onSpeed = { model.player.setSpeed(bookId, it) },
                            onChapter = { model.player.selectChapter(bookId, it) },
                            onStepChapter = { model.player.stepChapter(bookId, it) },
                            onReload = { reloadCount++ },
                            onAsrSettings = { nav.navigate("asr_settings") },
                            onSleepTimer = { model.setSleepTimer(it) },
                            onChapterSkips = { model.updateChapterSkips(bookId, it) },
                            onPlaybackGuide = { showPlaybackGuide = true },
                            commentsPane = { chapter ->
                                key(chapter.id) {
                                    val title = novel?.chapters?.firstOrNull { it.mappedAudioChapterId == chapter.id }?.title
                                    ChapterCommentsRoute(model, loaded.book, chapter, title) { nav.navigate("comment_sources") }
                                }
                            },
                            transcriptPane = { chapter, position, duration, seekable ->
                                key(chapter.id) {
                                    val observed = remember(chapter.id) { model.observeTranscript(chapter.id) }
                                    val transcript by observed.collectAsStateWithLifecycle(initialValue = null)
                                    val jobs by model.transcription.states.collectAsStateWithLifecycle()
                                    val job = jobs[chapter.id]
                                    Column(Modifier.fillMaxSize()) {
                                        NovelControls(
                                            link = novel,
                                            audioId = chapter.id,
                                            durationMs = duration,
                                            busy = novelBusy,
                                            identifying = job is TranscriptionState.Running || batchState?.running == true,
                                            transcriptLabel = transcript?.transcript?.engineLabel,
                                            autoEnabled = asrSettings?.let {
                                                it.autoMode != AutoTranscriptMode.OFF || it.autoVoiceMatchChapter
                                            } == true,
                                            onOpenBatch = { showBatchSheet = true },
                                            onGenerate = asrSettings?.let { saved ->
                                                { model.transcription.generate(chapter, saved) }
                                            },
                                            onClear = { model.transcription.clear(chapter.id) },
                                            asrEngine = asrSettings?.engine,
                                            voiceMatchState = voiceMatchState,
                                            onImport = { novelPicker.launch(arrayOf("*/*")) },
                                            onBind = { novelId, cascade ->
                                                model.bindNovel(bookId, chapter.id, novelId, cascade)
                                            },
                                            onRematch = { model.rematchNovel(bookId) },
                                            onVoiceMatch = { mode, cascade ->
                                                model.startVoiceChapterMatch(
                                                    bookId = bookId,
                                                    chapters = loaded.chapters,
                                                    mode = mode,
                                                    currentChapterId = chapter.id,
                                                    skipIntroSeconds = book.skipIntroSeconds,
                                                    cascadeCurrent = cascade,
                                                )
                                            },
                                            onCancelVoiceMatch = { model.cancelVoiceChapterMatch(bookId) },
                                            onDismissVoiceMatch = { model.dismissVoiceChapterMatch(bookId) },
                                            onAsrSettings = { nav.navigate("asr_settings") },
                                            onRemove = { model.removeNovel(bookId) },
                                            onAlign = { precise ->
                                                model.transcription.alignNovel(chapter, duration, precise, asrSettings)
                                            },
                                        )
                                        TranscriptPane(
                                            transcript = transcript,
                                            state = job,
                                            engine = asrSettings?.engine,
                                            batchState = batchState,
                                            positionMs = position,
                                            canSeek = seekable,
                                            onGenerate = { asrSettings?.let { model.transcription.generate(chapter, it) } },
                                            generatingEnabled = batchState?.running != true && voiceMatchState?.running != true,
                                            onCancel = { model.transcription.cancel(chapter.id) },
                                            onSettings = { nav.navigate("asr_settings") },
                                            onCancelBatch = { model.cancelTranscriptBatch(bookId) },
                                            onDismissBatch = { model.dismissTranscriptBatch(bookId) },
                                            onSeek = { model.player.seek(bookId, it, playAfterSeek = true) },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            },
                        )
                        if (showBatchSheet) {
                            TranscriptBatchSheet(
                                chapters = loaded.chapters,
                                currentChapterId = activeChapterId,
                                hasNovel = novel != null,
                                asrSettings = asrSettings,
                                batchState = batchState,
                                onAutoOptionsChange = model::setAutoTranscriptOptions,
                                onStartBatch = { scope, mode, skipExisting ->
                                    model.startTranscriptBatch(bookId, loaded.chapters, activeChapterId, scope, mode, skipExisting)
                                },
                                onCancelBatch = { model.cancelTranscriptBatch(bookId) },
                                onDismissBatch = { model.dismissTranscriptBatch(bookId) },
                                onDismiss = { showBatchSheet = false },
                            )
                        }
                    } else {
                        Column(
                            Modifier.fillMaxSize().padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            if (loadFailed) {
                                Text("无法载入这本书")
                                TextButton(onClick = { reloadCount++ }) { Text("重试") }
                            } else {
                                CircularProgressIndicator()
                            }
                            TextButton(onClick = { nav.popBackStack() }) { Text("返回书架") }
                        }
                    }
                }
                composable("comment_sources") {
                    val commentSettings by model.commentSettings.collectAsStateWithLifecycle()
                    val customSources by model.customCommentSources.collectAsStateWithLifecycle()
                    CommentSourcesScreen(
                        settings = commentSettings, sources = customSources, onBack = { nav.popBackStack() },
                        onAutoFetch = { model.setAutoFetchComments(it) },
                        onBuiltInEnabled = { id, enabled -> model.setCommentBuiltInEnabled(id, enabled) },
                        onCustomEnabled = { id, enabled -> model.setCustomCommentEnabled(id, enabled) },
                        onDelete = { model.deleteCustomCommentSource(it) },
                        onSave = model::saveCustomCommentSource,
                    )
                }
                composable("asr_settings") {
                    AsrSettingsScreen(
                        asrSettings, model.offlineModels, model::saveAsrSettings,
                        onBack = { nav.popBackStack() },
                    )
                }
            }
        }

        if (showPlaybackGuide) PlaybackGuideDialog(onDismiss = { showPlaybackGuide = false })
        if (showImport) {
            ImportOptions(
                onDismiss = { showImport = false },
                onFolder = { showImport = false; folderPicker.launch(null) },
                onSingleFile = { showImport = false; filePicker.launch(arrayOf("*/*")) },
                onMultipleFiles = { showImport = false; multiplePicker.launch(arrayOf("*/*")) },
            )
        }
        if (showNotificationPrompt && Build.VERSION.SDK_INT >= 33) {
            AlertDialog(
                onDismissRequest = { showNotificationPrompt = false },
                title = { Text("允许通知") },
                text = { Text("可允许 ListenSync 发送通知，也可以继续收听并稍后在系统设置中开启。") },
                confirmButton = {
                    TextButton(onClick = {
                        showNotificationPrompt = false
                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }) { Text("继续") }
                },
                dismissButton = { TextButton(onClick = { showNotificationPrompt = false }) { Text("暂不") } },
            )
        }
    }

    companion object {
        const val ACTION_OPEN_PLAYER = "com.listensync.audiobook.OPEN_PLAYER"
    }
}
