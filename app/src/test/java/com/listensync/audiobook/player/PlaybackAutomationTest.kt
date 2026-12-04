package com.listensync.audiobook.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAutomationTest {
    @Test fun introSkipsOnlyBeforeTheTargetAndFitsWithinTheChapter() {
        val skips = ChapterSkips(introSeconds = 15)
        assertEquals(15_000L, skips.introTarget(0, 45_000))
        assertEquals(15_000L, skips.introTarget(14_999, 45_000))
        assertNull(skips.introTarget(15_000, 45_000))
        assertNull(skips.introTarget(0, 15_000))
        assertNull(skips.introTarget(0, 1_000))
        assertNull(ChapterSkips().introTarget(0, 45_000))
    }

    @Test fun outroSkipsAtTheThresholdAndPausesOnTheLastChapter() {
        val skips = ChapterSkips(10, 15)
        assertNull(skips.atOutro(29_999, 45_000, hasNext = true))
        assertEquals(OutroAction.NEXT, skips.atOutro(30_000, 45_000, hasNext = true))
        assertEquals(OutroAction.REWIND_AND_PAUSE, skips.atOutro(45_000, 45_000, hasNext = false))
    }

    @Test fun shortChapterNeverSkipsItsOutro() {
        val skips = ChapterSkips(10, 15)
        assertNull(skips.atOutro(1_000, 1_000, hasNext = true))
        assertNull(skips.atOutro(27_000, 27_000, hasNext = true))
        assertEquals(OutroAction.NEXT, skips.atOutro(12_001, 27_001, hasNext = true))
        assertNull(ChapterSkips().atOutro(45_000, 45_000, hasNext = true))
    }

    @Test fun timerUsesAnAbsoluteDeadlineAndValidatesCustomMinutes() {
        val timer = checkNotNull(SleepTimer.start(minutes = 1, nowMs = 700))
        assertEquals(60_000L, timer.remainingMs(700))
        assertFalse(timer.isDue(60_699))
        assertTrue(timer.isDue(60_700))
        assertEquals(0L, timer.remainingMs(70_000))
        assertEquals(10_800_000L, SleepTimer.start(180, 0)?.deadlineMs)
        assertNull(SleepTimer.start(0, 0))
        assertNull(SleepTimer.start(181, 0))
    }

    @Test fun chapterTimerIsBoundToTheSelectedChapterAndFadeAccountsForSpeed() {
        val timer = SleepTimer.ChapterEnd("chapter-2")
        assertTrue(timer.matches("chapter-2"))
        assertFalse(timer.matches("chapter-3"))
        assertFalse(timer.matches(null))
        assertEquals(3_000L, SleepTimer.wallTimeLeft(4_000, 10_000, 2f))
        assertEquals(1_500L, SleepTimer.wallTimeLeft(9_250, 10_000, .5f))
        assertEquals(0L, SleepTimer.wallTimeLeft(10_001, 10_000, 1f))
    }

    @Test fun fadeIsLinearAndClamped() {
        assertEquals(1f, SleepTimer.fadeVolume(4_000), 0f)
        assertEquals(1f, SleepTimer.fadeVolume(3_000), 0f)
        assertEquals(.5f, SleepTimer.fadeVolume(1_500), 0f)
        assertEquals(.25f, SleepTimer.fadeVolume(750), 0f)
        assertEquals(0f, SleepTimer.fadeVolume(0), 0f)
        assertEquals(0f, SleepTimer.fadeVolume(-200), 0f)
    }
}
