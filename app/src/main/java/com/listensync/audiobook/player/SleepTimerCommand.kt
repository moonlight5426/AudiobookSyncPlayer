package com.listensync.audiobook.player

import android.os.Bundle

internal object SleepTimerCommand {
    const val MINUTES = "minutes"
    const val OFF = 0
    const val CHAPTER_END = -1
    private const val DEADLINE = "com.listensync.audiobook.SLEEP_DEADLINE"
    private const val CHAPTER_ID = "com.listensync.audiobook.SLEEP_CHAPTER"

    fun extras(timer: SleepTimer): Bundle = Bundle().apply {
        when (timer) {
            SleepTimer.Off -> Unit
            is SleepTimer.Countdown -> putLong(DEADLINE, timer.deadlineMs)
            is SleepTimer.ChapterEnd -> putString(CHAPTER_ID, timer.chapterId)
        }
    }

    fun state(extras: Bundle): SleepTimer = when {
        extras.containsKey(DEADLINE) -> SleepTimer.Countdown(extras.getLong(DEADLINE))
        else -> extras.getString(CHAPTER_ID)?.let(SleepTimer::ChapterEnd) ?: SleepTimer.Off
    }
}
