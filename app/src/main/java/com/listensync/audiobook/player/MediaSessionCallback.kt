package com.listensync.audiobook.player

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionError
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.listensync.audiobook.R
import com.listensync.audiobook.data.prefs.PlaybackSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.guava.future

@UnstableApi
internal class MediaSessionCallback(
    private val packageName: String,
    private val scope: CoroutineScope,
    private val openBook: suspend (String) -> Boolean,
    private val deleteBook: suspend (String) -> Boolean,
    private val resumeBook: suspend () -> MediaSession.MediaItemsWithStartPosition,
    private val setSleepTimer: (Int) -> Boolean,
    private val updateChapterSkips: suspend (String, ChapterSkips) -> Boolean,
) : MediaSession.Callback {
    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult {
        val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            .add(SEEK_BACK).add(SEEK_FORWARD).add(PREVIOUS).add(NEXT)
        if (isApp(controller)) {
            sessionCommands.add(OPEN_BOOK).add(DELETE_BOOK).add(SET_SLEEP_TIMER).add(UPDATE_CHAPTER_SKIPS)
        }

        return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(sessionCommands.build())
            .setAvailablePlayerCommands(
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                    .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                    .remove(Player.COMMAND_SET_MEDIA_ITEM)
                    .remove(Player.COMMAND_SET_REPEAT_MODE)
                    .remove(Player.COMMAND_SET_SHUFFLE_MODE)
                    .build(),
            )
            .build()
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        val player = session.player
        val command = when (customCommand) {
            SEEK_BACK -> Player.COMMAND_SEEK_BACK
            SEEK_FORWARD -> Player.COMMAND_SEEK_FORWARD
            PREVIOUS -> Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
            NEXT -> Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
            OPEN_BOOK, DELETE_BOOK, SET_SLEEP_TIMER, UPDATE_CHAPTER_SKIPS -> {
                if (!isApp(controller)) return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                if (customCommand == SET_SLEEP_TIMER) {
                    val success = setSleepTimer(args.getInt(SleepTimerCommand.MINUTES, Int.MIN_VALUE))
                    return Futures.immediateFuture(SessionResult(
                        if (success) SessionResult.RESULT_SUCCESS else SessionError.ERROR_BAD_VALUE,
                    ))
                }
                val id = args.getString(EXTRA_BOOK_ID)
                    ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                return scope.future {
                    try {
                        val success = when (customCommand) {
                            OPEN_BOOK -> openBook(id)
                            DELETE_BOOK -> deleteBook(id)
                            else -> updateChapterSkips(id, ChapterSkips(
                                args.getInt(EXTRA_SKIP_INTRO, -1), args.getInt(EXTRA_SKIP_OUTRO, -1),
                            ))
                        }
                        SessionResult(if (success) SessionResult.RESULT_SUCCESS else SessionError.ERROR_BAD_VALUE)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: IllegalArgumentException) {
                        SessionResult(SessionError.ERROR_BAD_VALUE)
                    } catch (error: Exception) {
                        Log.e("ListenSync", "Library operation failed", error)
                        SessionResult(SessionError.ERROR_IO)
                    }
                }
            }
            else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }

        if (!player.isCommandAvailable(command)) {
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        }
        when (command) {
            Player.COMMAND_SEEK_BACK -> player.seekBack()
            Player.COMMAND_SEEK_FORWARD -> player.seekForward()
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> player.seekToPreviousMediaItem()
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> player.seekToNextMediaItem()
        }
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future { resumeBook() }

    private fun isApp(controller: MediaSession.ControllerInfo): Boolean =
        controller.packageName == packageName && controller.uid == android.os.Process.myUid()

    companion object {
        const val EXTRA_BOOK_ID = "com.listensync.audiobook.BOOK_ID"
        const val EXTRA_SKIP_INTRO = "skipIntroSeconds"
        const val EXTRA_SKIP_OUTRO = "skipOutroSeconds"
        val OPEN_BOOK = SessionCommand("com.listensync.audiobook.OPEN_BOOK", Bundle.EMPTY)
        val DELETE_BOOK = SessionCommand("com.listensync.audiobook.DELETE_BOOK", Bundle.EMPTY)
        val SET_SLEEP_TIMER = SessionCommand("com.listensync.audiobook.SET_SLEEP_TIMER", Bundle.EMPTY)
        val UPDATE_CHAPTER_SKIPS = SessionCommand("com.listensync.audiobook.UPDATE_CHAPTER_SKIPS", Bundle.EMPTY)
        private val SEEK_BACK = SessionCommand("com.listensync.audiobook.SEEK_BACK", Bundle.EMPTY)
        private val SEEK_FORWARD = SessionCommand("com.listensync.audiobook.SEEK_FORWARD", Bundle.EMPTY)
        private val PREVIOUS = SessionCommand("com.listensync.audiobook.PREVIOUS_CHAPTER", Bundle.EMPTY)
        private val NEXT = SessionCommand("com.listensync.audiobook.NEXT_CHAPTER", Bundle.EMPTY)

        fun buttons(context: Context, player: Player, settings: PlaybackSettings): List<CommandButton> =
            buildList {
                add(button(
                    SEEK_BACK,
                    if (settings.backSeconds == 15) CommandButton.ICON_SKIP_BACK_15 else CommandButton.ICON_SKIP_BACK,
                    context.getString(R.string.seek_back, settings.backSeconds), CommandButton.SLOT_BACK,
                ))
                add(button(
                    SEEK_FORWARD,
                    if (settings.forwardSeconds == 15) CommandButton.ICON_SKIP_FORWARD_15 else CommandButton.ICON_SKIP_FORWARD,
                    context.getString(R.string.seek_forward, settings.forwardSeconds), CommandButton.SLOT_FORWARD,
                ))
                if (player.hasPreviousMediaItem()) {
                    add(button(PREVIOUS, CommandButton.ICON_PREVIOUS, context.getString(R.string.previous_chapter)))
                }
                if (player.hasNextMediaItem()) {
                    add(button(NEXT, CommandButton.ICON_NEXT, context.getString(R.string.next_chapter)))
                }
            }

        private fun button(
            command: SessionCommand,
            icon: Int,
            label: String,
            slot: Int = CommandButton.SLOT_OVERFLOW,
        ): CommandButton = CommandButton.Builder(icon)
            .setDisplayName(label)
            .setSessionCommand(command)
            .setSlots(slot)
            .build()
    }
}
