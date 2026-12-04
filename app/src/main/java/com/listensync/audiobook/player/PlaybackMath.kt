package com.listensync.audiobook.player

import java.util.Locale
import kotlin.math.roundToInt

object PlaybackMath {
    const val MIN_SPEED = 0.5f
    const val MAX_SPEED = 3f
    val speedPresets = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

    fun validateSpeed(speed: Float): Float =
        if (speed.isNaN()) 1f else speed.coerceIn(MIN_SPEED, MAX_SPEED)

    fun stepSpeed(speed: Float, steps: Int): Float {
        val hundredths = (validateSpeed(speed) * 100).roundToInt()
        return validateSpeed((hundredths + steps * 5L) / 100f)
    }

    fun formatSpeed(speed: Float): String {
        val value = String.format(Locale.ROOT, "%.2f", validateSpeed(speed)).trimEnd('0')
        return value.trimEnd('.') + if (value.endsWith('.')) ".0×" else "×"
    }

    fun clipPosition(positionMs: Long, durationMs: Long?): Long =
        positionMs.coerceIn(0L, durationMs?.takeIf { it >= 0 } ?: Long.MAX_VALUE)

    fun seekBy(positionMs: Long, offsetMs: Long, durationMs: Long?): Long {
        val current = clipPosition(positionMs, durationMs)
        val safeOffset = offsetMs.coerceIn(-current, Long.MAX_VALUE - current)
        return clipPosition(current + safeOffset, durationMs)
    }

    fun formatTime(milliseconds: Long): String {
        val seconds = milliseconds.coerceAtLeast(0) / 1000
        val hours = seconds / 3600
        val minutes = seconds / 60 % 60
        val remainder = seconds % 60
        return if (hours > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, remainder)
        } else {
            String.format(Locale.ROOT, "%d:%02d", minutes, remainder)
        }
    }
}
