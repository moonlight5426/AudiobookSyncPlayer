package com.listensync.audiobook.ui.player

import androidx.compose.runtime.saveable.SaverScope
import com.listensync.audiobook.ui.player.ScreenAwakeMode.AlwaysOn
import com.listensync.audiobook.ui.player.ScreenAwakeMode.Off
import com.listensync.audiobook.ui.player.ScreenAwakeMode.Timed
import com.listensync.audiobook.ui.player.ScreenAwakeMode.UntilChapterEnd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenAwakeModeTest {
    @Test fun offHasNoLabelOrKeepAwakeFlag() {
        assertFalse(Off.isEnabled(0))
        assertNull(Off.label(0))
    }

    @Test fun alwaysOnSurvivesChapterChanges() {
        assertEquals(AlwaysOn, AlwaysOn.resolve(60_000, "other"))
        assertTrue(AlwaysOn.isEnabled(60_000))
        assertEquals("常亮", AlwaysOn.label(0))
    }

    @Test fun countdownRoundsUpUntilDeadline() {
        val timer = Timed(61_001)
        assertEquals(60_001L, timer.remainingMs(1_000))
        assertEquals("01:01", timer.label(1_000))
        assertEquals("00:01", timer.label(61_000))
        assertEquals(timer, timer.resolve(61_000, "other"))
        assertTrue(timer.isEnabled(61_000))
    }

    @Test fun deadlineClearsTimerAndClampsRemainingTime() {
        val timer = Timed(500)
        assertEquals(Off, timer.resolve(500, null))
        assertFalse(timer.isEnabled(500))
        assertNull(timer.label(500))
        assertEquals(0L, timer.remainingMs(501))
        assertEquals(Off, timer.resolve(501, "chapter"))
    }

    @Test fun maximumDurationUsesTotalMinutes() {
        assertEquals("180:00", Timed(180 * 60_000L).label(0))
    }

    @Test fun chapterModeEndsOnlyOnDifferentChapter() {
        val mode = UntilChapterEnd("one")
        assertEquals("本章常亮", mode.label(0))
        assertEquals(mode, mode.resolve(0, null))
        assertEquals(mode, mode.resolve(0, "one"))
        assertEquals(Off, mode.resolve(0, "two"))
    }

    @Test fun saverPreservesModesAndAbsoluteDeadline() {
        val scope = SaverScope { true }
        for (mode in listOf(Off, AlwaysOn, Timed(500), UntilChapterEnd("one"))) {
            val saved = with(ScreenAwakeSaver) { scope.save(mode) }
            assertEquals(mode, ScreenAwakeSaver.restore(checkNotNull(saved)))
        }
        assertEquals(Off, ScreenAwakeSaver.restore(listOf("old-process", "always")))
    }
}
