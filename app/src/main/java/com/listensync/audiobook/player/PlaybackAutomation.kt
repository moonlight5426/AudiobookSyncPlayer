package com.listensync.audiobook.player

data class ChapterSkips(val introSeconds: Int = 0, val outroSeconds: Int = 0) {
    init {
        require(introSeconds in 0..MAX_SECONDS && outroSeconds in 0..MAX_SECONDS)
    }

    private val introMs get() = introSeconds * 1_000L
    private val outroMs get() = outroSeconds * 1_000L

    fun introTarget(positionMs: Long, durationMs: Long): Long? =
        introMs.takeIf { positionMs < it && it < durationMs }

    fun outroStart(durationMs: Long): Long? =
        (durationMs - outroMs).takeIf { outroMs > 0 && durationMs > introMs + outroMs + 2_000 }

    internal fun atOutro(positionMs: Long, durationMs: Long, hasNext: Boolean): OutroAction? {
        val start = outroStart(durationMs) ?: return null
        if (positionMs < start) return null
        return if (hasNext) OutroAction.NEXT else OutroAction.REWIND_AND_PAUSE
    }

    companion object {
        const val MAX_SECONDS = 180
    }
}

internal enum class OutroAction { NEXT, REWIND_AND_PAUSE }

sealed interface SleepTimer {
    data object Off : SleepTimer

    data class Countdown(val deadlineMs: Long) : SleepTimer {
        fun remainingMs(nowMs: Long): Long = (deadlineMs - nowMs).coerceAtLeast(0)
        fun isDue(nowMs: Long): Boolean = nowMs >= deadlineMs
    }

    data class ChapterEnd(val chapterId: String) : SleepTimer {
        internal fun matches(activeChapterId: String?): Boolean = chapterId == activeChapterId
    }

    companion object {
        const val MAX_MINUTES = 180
        internal const val FADE_MS = 3_000L

        internal fun start(minutes: Int, nowMs: Long): Countdown? =
            if (minutes in 1..MAX_MINUTES) Countdown(nowMs + minutes * 60_000L) else null

        internal fun fadeVolume(remainingMs: Long): Float =
            (remainingMs.toFloat() / FADE_MS).coerceIn(0f, 1f)

        internal fun wallTimeLeft(positionMs: Long, endMs: Long, speed: Float): Long =
            ((endMs - positionMs).coerceAtLeast(0) / speed.toDouble()).toLong()
    }
}
