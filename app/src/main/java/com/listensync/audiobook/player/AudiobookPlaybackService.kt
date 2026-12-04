package com.listensync.audiobook.player

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.listensync.audiobook.MainActivity
import com.listensync.audiobook.R
import com.listensync.audiobook.appContainer
import com.listensync.audiobook.data.db.BookContents
import com.listensync.audiobook.data.db.PlaybackProgress
import com.listensync.audiobook.data.prefs.PlaybackSettings
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import android.media.MediaMetadata as PlatformMediaMetadata

@UnstableApi
class AudiobookPlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val libraryCommands = Mutex()
    private val settingsReady = CompletableDeferred<Unit>()
    private var settings = PlaybackSettings()
    private var lastSnapshot: PlaybackProgress? = null
    private val automationWake = Channel<Unit>(Channel.CONFLATED)
    private var timer: SleepTimer = SleepTimer.Off
    private var sleepBoundaryReached = false
    private var skips = ChapterSkips()
    private var pendingIntroId: String? = null
    private lateinit var engine: ExoPlayer
    private lateinit var session: MediaSession

    private val progressListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            pendingIntroId = mediaItem?.mediaId?.takeIf {
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || engine.currentPosition == 0L
            }
        }

        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK && old.mediaItem?.mediaId == new.mediaItem?.mediaId &&
                new.positionMs > 0
            ) pendingIntroId = null
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                sleepBoundaryReached = true
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_TIMELINE_CHANGED,
                )
            ) {
                saveProgress()
            }
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED)) {
                session.setMediaButtonPreferences(MediaSessionCallback.buttons(
                    this@AudiobookPlaybackService, player, settings,
                ))
            }
            if (events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
                )
            ) automationWake.trySend(Unit)
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            if (settingsReady.isCompleted) appContainer.saveSpeed(playbackParameters.speed)
        }
    }

    override fun onCreate() {
        super.onCreate()
        engine = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(15_000L)
            .setSeekForwardIncrementMs(15_000L)
            .build()

        val notification = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId("listensync_playback")
            .setChannelName(R.string.playback_channel)
            .build()
        notification.setSmallIcon(R.drawable.ic_notification)
        setMediaNotificationProvider(notification)

        val openPlayerIntent = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_PLAYER)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val sessionActivity = PendingIntent.getActivity(
            this, 0, openPlayerIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        session = MediaSession.Builder(this, sessionPlayer())
            .setSessionActivity(sessionActivity)
            .setMediaButtonPreferences(MediaSessionCallback.buttons(this, engine, settings))
            .setCallback(MediaSessionCallback(
                packageName, scope, ::openBook, ::deleteBook, ::resumeBook, ::setSleepTimer, ::updateChapterSkips,
            ))
            .build()
        engine.addListener(progressListener)

        scope.launch {
            settings = appContainer.initialSettings()
            engine.setPlaybackSpeed(settings.speed)
            settingsReady.complete(Unit)
            session.setMediaButtonPreferences(MediaSessionCallback.buttons(this@AudiobookPlaybackService, engine, settings))
        }
        scope.launch {
            while (isActive) {
                delay(5_000)
                if (engine.isPlaying) saveProgress()
            }
        }
        scope.launch(Dispatchers.Main) {
            while (isActive) {
                val nextCheckMs = runAutomation()
                if (nextCheckMs == null) automationWake.receive()
                else withTimeoutOrNull(nextCheckMs) { automationWake.receive() }
            }
        }
    }

    private fun setSleepTimer(minutes: Int): Boolean {
        val next = when (minutes) {
            SleepTimerCommand.OFF -> SleepTimer.Off
            SleepTimerCommand.CHAPTER_END -> {
                val chapterId = engine.currentMediaItem?.mediaId ?: return false
                if (engine.playbackState == Player.STATE_ENDED) return false
                SleepTimer.ChapterEnd(chapterId)
            }
            else -> SleepTimer.start(minutes, SystemClock.elapsedRealtime()) ?: return false
        }
        applyTimer(next)
        automationWake.trySend(Unit)
        return true
    }

    private fun applyTimer(next: SleepTimer) {
        timer = next
        sleepBoundaryReached = false
        engine.setPauseAtEndOfMediaItems(next is SleepTimer.ChapterEnd)
        setVolume(1f)
        session.setSessionExtras(SleepTimerCommand.extras(next))
    }

    private fun setVolume(volume: Float) {
        if (engine.volume != volume) engine.volume = volume
    }

    private fun runAutomation(): Long? {
        val chapterId = engine.currentMediaItem?.mediaId
        val duration = engine.duration
        val now = SystemClock.elapsedRealtime()
        val countdown = timer as? SleepTimer.Countdown
        var chapterEnd = timer as? SleepTimer.ChapterEnd
        if (countdown?.isDue(now) == true) {
            engine.pause()
            applyTimer(SleepTimer.Off)
            saveProgress()
            return null
        }
        if (chapterEnd != null) {
            if (!chapterEnd.matches(chapterId)) {
                applyTimer(SleepTimer.Off)
                chapterEnd = null
            } else if (sleepBoundaryReached || engine.playbackState == Player.STATE_ENDED) {
                finishChapterTimer(skippedOutro = false)
                return null
            }
        }

        val canSkip = chapterId != null && engine.playbackState == Player.STATE_READY &&
            engine.isCurrentMediaItemSeekable && duration > 0
        if (canSkip && engine.playWhenReady && pendingIntroId == chapterId) {
            pendingIntroId = null
            skips.introTarget(engine.currentPosition, duration)?.let { engine.seekTo(it) }
        }

        val position = engine.currentPosition
        val hasNext = engine.hasNextMediaItem()
        if (canSkip && engine.isPlaying) {
            val outro = skips.atOutro(position, duration, hasNext)
            if (outro != null) {
                when {
                    chapterEnd != null -> finishChapterTimer(skippedOutro = true)
                    outro == OutroAction.NEXT -> engine.seekToNextMediaItem()
                    else -> {
                        engine.pause()
                        engine.seekTo(0L)
                        pendingIntroId = chapterId
                    }
                }
                saveProgress()
                return null
            }
        }

        val nextOutroCheck = skips.outroStart(duration).takeIf { canSkip && engine.isPlaying }
            ?.let { SleepTimer.wallTimeLeft(position, it, engine.playbackParameters.speed).coerceAtLeast(1) }
        val untilPause = countdown?.remainingMs(now) ?: if (chapterEnd != null && duration > 0 && engine.isPlaying) {
            val end = if (canSkip) skips.outroStart(duration) ?: duration else duration
            SleepTimer.wallTimeLeft(position, end, engine.playbackParameters.speed)
        } else null

        setVolume(if (untilPause != null && engine.isPlaying) SleepTimer.fadeVolume(untilPause) else 1f)
        val nextTimerCheck = when {
            untilPause == null -> null
            !engine.isPlaying -> untilPause.coerceAtLeast(1)
            untilPause > SleepTimer.FADE_MS -> untilPause - SleepTimer.FADE_MS
            else -> untilPause.coerceIn(10, 40)
        }
        return if (nextOutroCheck == null) nextTimerCheck else minOf(nextOutroCheck, nextTimerCheck ?: Long.MAX_VALUE)
    }

    private fun finishChapterTimer(skippedOutro: Boolean) {
        engine.pause()
        applyTimer(SleepTimer.Off)
        if (engine.hasNextMediaItem()) {
            engine.seekTo(engine.nextMediaItemIndex, 0L)
        } else if (skippedOutro) {
            engine.seekTo(0L)
            pendingIntroId = engine.currentMediaItem?.mediaId
        }
        saveProgress()
    }

    private suspend fun updateChapterSkips(bookId: String, value: ChapterSkips): Boolean = libraryCommands.withLock {
        if (appContainer.library.updateChapterSkips(bookId, value.introSeconds, value.outroSeconds) == 0) {
            return@withLock false
        }
        if (currentBookId() == bookId) {
            if (skips.introSeconds != value.introSeconds) pendingIntroId = engine.currentMediaItem?.mediaId
            skips = value
            automationWake.trySend(Unit)
        }
        true
    }

    private fun sessionPlayer(): Player = object : ForwardingPlayer(engine) {
        override fun getSeekBackIncrement(): Long = settings.backSeconds * 1000L
        override fun getSeekForwardIncrement(): Long = settings.forwardSeconds * 1000L

        override fun seekBack() = skip(-seekBackIncrement)
        override fun seekForward() = skip(seekForwardIncrement)

        override fun setPlaybackSpeed(speed: Float) {
            engine.setPlaybackSpeed(PlaybackMath.validateSpeed(speed))
        }

        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
            engine.setPlaybackParameters(playbackParameters.withSpeed(PlaybackMath.validateSpeed(playbackParameters.speed)))
        }

        private fun skip(offset: Long) {
            val duration = engine.duration.takeUnless { it == C.TIME_UNSET }
            engine.seekTo(PlaybackMath.seekBy(engine.currentPosition, offset, duration))
        }
    }

    private suspend fun openBook(bookId: String): Boolean = libraryCommands.withLock {
        if (currentBookId() == bookId) return@withLock true
        settingsReady.await()
        val queue = prepareQueue(bookId) ?: return@withLock false
        saveProgress()
        engine.pause()
        engine.setMediaItems(queue.mediaItems, queue.startIndex, queue.startPositionMs)
        engine.prepare()
        true
    }

    private suspend fun deleteBook(bookId: String): Boolean = libraryCommands.withLock {
        if (currentBookId() == bookId) {
            engine.pause()
            engine.clearMediaItems()
        }
        appContainer.importer.deleteBook(bookId)
        true
    }

    private suspend fun resumeBook(): MediaSession.MediaItemsWithStartPosition = libraryCommands.withLock {
        settingsReady.await()
        prepareQueue(null) ?: throw IOException("No saved audiobook")
    }

    private suspend fun prepareQueue(bookId: String?): MediaSession.MediaItemsWithStartPosition? {
        val contents = appContainer.playbackContents(bookId) ?: return null
        if (contents.chapters.isEmpty()) return null
        val queue = withContext(Dispatchers.IO) { mediaQueue(contents) }
        skips = ChapterSkips(contents.book.skipIntroSeconds, contents.book.skipOutroSeconds)
        return queue
    }

    private fun mediaQueue(contents: BookContents): MediaSession.MediaItemsWithStartPosition {
        val (book, chapters, progress) = contents
        val artwork = appContainer.artwork.readForSession(book.id, book.hasArtwork)
        val artist = book.artist ?: book.title.ifBlank { getString(R.string.local_audiobook) }
        val items = chapters.map { chapter ->
            val trackNumber = chapter.ordinal + 1
            MediaItem.Builder()
                .setMediaId(chapter.id)
                .setUri(chapter.uri.toUri())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(chapter.title)
                        .setArtist(artist)
                        .setAlbumTitle(book.title)
                        .setDurationMs(chapter.durationMs.takeIf { it > 0 })
                        .setIsPlayable(true)
                        .setIsBrowsable(false)
                        .setTrackNumber(trackNumber)
                        .setTotalTrackCount(chapters.size)
                        .setArtworkData(artwork, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                        .setExtras(Bundle().apply {
                            putString(MediaSessionCallback.EXTRA_BOOK_ID, book.id)
                            // Media3 copies these extras to the platform session for legacy controllers.
                            putLong(PlatformMediaMetadata.METADATA_KEY_TRACK_NUMBER, trackNumber.toLong())
                            putLong(PlatformMediaMetadata.METADATA_KEY_NUM_TRACKS, chapters.size.toLong())
                        })
                        .build(),
                )
                .apply {
                    if (chapter.clipStartMs > 0 || chapter.clipEndMs != null) {
                        setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(chapter.clipStartMs)
                            .setEndPositionMs(chapter.clipEndMs ?: C.TIME_END_OF_SOURCE)
                            .build())
                    }
                }
                .build()
        }
        val savedIndex = chapters.indexOfFirst { it.id == progress?.chapterId }
        val position = if (savedIndex >= 0) progress?.positionMs?.coerceAtLeast(0) ?: 0 else 0L
        return MediaSession.MediaItemsWithStartPosition(items, savedIndex.coerceAtLeast(0), position)
    }

    private fun currentBookId() = engine.currentMediaItem?.mediaMetadata?.extras
        ?.getString(MediaSessionCallback.EXTRA_BOOK_ID)

    private fun saveProgress() {
        val chapterId = engine.currentMediaItem?.mediaId ?: return
        val bookId = currentBookId() ?: return
        val position = PlaybackMath.clipPosition(engine.currentPosition, engine.duration)
        val previous = lastSnapshot
        if (previous?.bookId == bookId && previous.chapterId == chapterId && previous.positionMs == position) return
        val snapshot = PlaybackProgress(bookId, chapterId, position, System.currentTimeMillis())
        lastSnapshot = snapshot
        appContainer.saveProgress(snapshot)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveProgress()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        saveProgress()
        engine.removeListener(progressListener)
        scope.cancel()
        session.release()
        engine.release()
        super.onDestroy()
    }
}
