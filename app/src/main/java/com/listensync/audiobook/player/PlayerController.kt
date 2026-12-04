package com.listensync.audiobook.player

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class PlaybackState(
    val bookId: String? = null,
    val chapterId: String? = null,
    val chapterTitle: String? = null,
    val durationMs: Long? = null,
    val seekable: Boolean = false,
    val playRequested: Boolean = false,
    val isBuffering: Boolean = false,
    val hasError: Boolean = false,
    val speed: Float = 1f,
)

@UnstableApi
class PlayerController(context: Context, scope: CoroutineScope) : AutoCloseable {
    private val application = context.applicationContext
    private val token = SessionToken(application, ComponentName(application, AudiobookPlaybackService::class.java))
    private val connectionLock = Mutex()
    private var connection: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var closed = false
    var visible = false
        set(value) {
            field = value
            if (value) controller?.let(::updatePosition)
        }

    private val _state = MutableStateFlow(PlaybackState())
    val state = _state.asStateFlow()
    private val _positionMs = MutableStateFlow(0L)
    val positionMs = _positionMs.asStateFlow()
    private val _sleepTimer = MutableStateFlow<SleepTimer>(SleepTimer.Off)
    val sleepTimer = _sleepTimer.asStateFlow()

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = updateState(player)
    }
    private val connectionListener = object : MediaController.Listener {
        override fun onDisconnected(disconnected: MediaController) {
            if (controller === disconnected) {
                controller = null
                _positionMs.value = 0L
                _state.value = PlaybackState()
                _sleepTimer.value = SleepTimer.Off
            }
        }

        override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
            if (this@PlayerController.controller === controller) _sleepTimer.value = SleepTimerCommand.state(extras)
        }
    }

    init {
        scope.launch {
            while (isActive) {
                delay(250)
                val current = controller
                if (visible && current?.isPlaying == true) updatePosition(current)
            }
        }
    }

    suspend fun connect(): MediaController = connectionLock.withLock {
        check(!closed)
        controller?.takeIf { it.isConnected }?.let { return@withLock it }
        connection?.let(MediaController::releaseFuture)
        val pending = MediaController.Builder(application, token).setListener(connectionListener).buildAsync()
        connection = pending
        try {
            pending.await().also {
                check(it.isConnected)
                controller = it
                it.addListener(playerListener)
                _sleepTimer.value = SleepTimerCommand.state(it.sessionExtras)
                updateState(it)
            }
        } catch (error: Exception) {
            if (connection === pending) {
                MediaController.releaseFuture(pending)
                connection = null
            }
            throw error
        }
    }

    suspend fun openBook(bookId: String): Boolean = bookCommand(MediaSessionCallback.OPEN_BOOK, bookId)

    suspend fun deleteBook(bookId: String): Boolean = bookCommand(MediaSessionCallback.DELETE_BOOK, bookId)

    suspend fun setSleepTimer(minutes: Int): Boolean = customCommand(MediaSessionCallback.SET_SLEEP_TIMER, Bundle().apply {
        putInt(SleepTimerCommand.MINUTES, minutes)
    })

    suspend fun updateChapterSkips(bookId: String, skips: ChapterSkips): Boolean =
        customCommand(MediaSessionCallback.UPDATE_CHAPTER_SKIPS, Bundle().apply {
            putString(MediaSessionCallback.EXTRA_BOOK_ID, bookId)
            putInt(MediaSessionCallback.EXTRA_SKIP_INTRO, skips.introSeconds)
            putInt(MediaSessionCallback.EXTRA_SKIP_OUTRO, skips.outroSeconds)
        })

    private suspend fun bookCommand(command: SessionCommand, bookId: String): Boolean {
        val args = Bundle().apply { putString(MediaSessionCallback.EXTRA_BOOK_ID, bookId) }
        return customCommand(command, args)
    }

    private suspend fun customCommand(command: SessionCommand, args: Bundle): Boolean =
        connect().sendCustomCommand(command, args).await().resultCode == SessionResult.RESULT_SUCCESS

    fun togglePlayback(bookId: String): Boolean {
        val player = activeBook(bookId) ?: return false
        if (player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playerError == null) {
            player.pause()
            return false
        }
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
        return true
    }

    fun seek(bookId: String, positionMs: Long, playAfterSeek: Boolean = false) {
        val player = activeBook(bookId) ?: return
        if (player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
            player.seekTo(PlaybackMath.clipPosition(positionMs, player.duration))
            if (playAfterSeek && !player.playWhenReady) player.play()
        }
    }

    fun skip(bookId: String, forward: Boolean) {
        val player = activeBook(bookId) ?: return
        val command = if (forward) Player.COMMAND_SEEK_FORWARD else Player.COMMAND_SEEK_BACK
        if (player.isCommandAvailable(command)) {
            if (forward) player.seekForward() else player.seekBack()
        }
    }

    fun selectChapter(bookId: String, index: Int) {
        val player = activeBook(bookId) ?: return
        if (!player.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM)) return
        if (index !in 0 until player.mediaItemCount) return
        player.seekTo(index, 0)
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
    }

    fun stepChapter(bookId: String, delta: Int) {
        val player = activeBook(bookId) ?: return
        if (!player.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM)) return
        val target = player.currentMediaItemIndex + delta
        if (target !in 0 until player.mediaItemCount) return
        player.seekTo(target, 0L)
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
    }

    fun setSpeed(bookId: String, speed: Float) {
        activeBook(bookId)?.setPlaybackSpeed(PlaybackMath.validateSpeed(speed))
    }

    private fun activeBook(bookId: String): MediaController? =
        controller?.takeIf { it.isConnected && it.bookId() == bookId }

    private fun Player.bookId(): String? =
        currentMediaItem?.mediaMetadata?.extras?.getString(MediaSessionCallback.EXTRA_BOOK_ID)

    private fun updatePosition(player: Player) {
        _positionMs.value = player.currentPosition.coerceAtLeast(0)
    }

    private fun updateState(player: Player) {
        updatePosition(player)
        _state.value = PlaybackState(
            bookId = player.bookId(),
            chapterId = player.currentMediaItem?.mediaId,
            chapterTitle = player.mediaMetadata.title?.toString(),
            durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0 },
            seekable = player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM),
            playRequested = player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playerError == null,
            isBuffering = player.playbackState == Player.STATE_BUFFERING,
            hasError = player.playerError != null,
            speed = player.playbackParameters.speed,
        )
    }

    override fun close() {
        closed = true
        controller?.removeListener(playerListener)
        controller = null
        connection?.let(MediaController::releaseFuture)
        connection = null
    }
}
