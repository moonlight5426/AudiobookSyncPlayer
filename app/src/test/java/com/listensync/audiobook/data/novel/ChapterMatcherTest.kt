package com.listensync.audiobook.data.novel

import com.listensync.audiobook.data.db.Chapter
import com.listensync.audiobook.data.db.NovelChapterSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterMatcherTest {
    @Test
    fun normalizesChineseArabicAndFullWidthChapterNumbers() {
        assertEquals(102, ChapterMatcher.chapterNumber("第一百零二章"))
        assertEquals(12, ChapterMatcher.chapterNumber("第十二回.mp3"))
        assertEquals(12, ChapterMatcher.chapterNumber("Chapter １２"))
        assertEquals(20_305, ChapterMatcher.parseNumber("两万零三百零五"))
        assertEquals(102, ChapterMatcher.parseNumber("一〇二"))
        assertEquals(7, ChapterMatcher.chapterNumber("第2卷 第七章"))
        assertEquals(mapOf("n0" to "a0"), ChapterMatcher.match(audio("第十二章.wav"), novel("Chapter 12")))
    }

    @Test
    fun usesTitleContainmentAndDiceForUnnumberedChapters() {
        assertEquals(
            mapOf("n0" to "a0", "n1" to "a1"),
            ChapterMatcher.match(
                audio("归人·临江访客录.mp3", "长风穿过暮色无垠原野"),
                novel("临江访客录", "长风穿过暮色无银原野"),
            ),
        )
    }

    @Test
    fun infersStableOffsetFromTwoAnchorsAfterPrologue() {
        val result = ChapterMatcher.match(
            audio("第1章.mp3", "第2章.mp3", "文件录音"),
            novel("楔子", "第一章 林间", "第二章 河岸", "第三章 孤灯"),
        )
        assertEquals(mapOf("n1" to "a0", "n2" to "a1", "n3" to "a2"), result)
        assertFalse(result.containsKey("n0"))
    }

    @Test
    fun disambiguatesRepeatedChapterNumbersByTitlesAndKeepsOneToOne() {
        val result = ChapterMatcher.match(
            audio("第一章 渡口", "第一章 黄昏"),
            novel("第1章 黄昏", "第1章 渡口", "第1章 夜雨"),
        )
        assertEquals(mapOf("n0" to "a1", "n1" to "a0"), result)
        assertEquals(result.size, result.values.toSet().size)
    }

    @Test
    fun selectionSearchAcceptsChapterNumberAndTitle() {
        val item = NovelChapterSummary("id", 15, "第十二回　临江访客录")
        assertTrue(ChapterMatcher.matchesQuery(item, "12"))
        assertTrue(ChapterMatcher.matchesQuery(item, "十二"))
        assertTrue(ChapterMatcher.matchesQuery(item, "江 访客"))
        assertFalse(ChapterMatcher.matchesQuery(item, "夜雨"))
    }

    @Test
    fun matchesEpisodeUnitsWithNovelChapters() {
        val result = ChapterMatcher.match(
            audio("第1集.mp3", "第2集.mp3", "第3集.mp3"),
            novel("第一章 初入江湖", "第二章 风起云涌", "第三章 山雨欲来"),
        )
        assertEquals(mapOf("n0" to "a0", "n1" to "a1", "n2" to "a2"), result)
    }

    @Test
    fun stripsBookTitlePrefixAndSkipsFrontMatter() {
        val result = ChapterMatcher.match(
            audio("三体_001.mp3", "三体_002.mp3", "三体_003.mp3"),
            novel("封面", "内容简介", "目录", "第一章 科学边界", "第二章 台球", "第三章 射手与农场主"),
            bookTitle = "三体",
        )
        assertEquals(mapOf("n3" to "a0", "n4" to "a1", "n5" to "a2"), result)
    }

    @Test
    fun rescuesUnnumberedFirstAudioFromFollowingAnchors() {
        val result = ChapterMatcher.match(
            audio("试听开篇.mp3", "第2集 风暴.mp3", "第3集 远航.mp3"),
            novel("版权信息", "第一章 黎明", "第二章 风暴", "第三章 远航"),
        )
        assertEquals(mapOf("n1" to "a0", "n2" to "a1", "n3" to "a2"), result)
    }

    @Test
    fun supportsChineseNumberedPrefixAndMultiVolumeChapters() {
        val prefixResult = ChapterMatcher.match(
            audio("1.mp3", "2.mp3"),
            novel("一、初遇", "二、离别"),
        )
        assertEquals(mapOf("n0" to "a0", "n1" to "a1"), prefixResult)

        val multiVol = ChapterMatcher.match(
            audio("第1集 渡口.mp3", "第2集 归途.mp3"),
            novel("第一卷 第一章 渡口", "第二卷 第一章 归途"),
        )
        assertEquals(mapOf("n0" to "a0", "n1" to "a1"), multiVol)
    }

    @Test
    fun fallsBackSequentiallyAfterFrontMatterWhenUnnumbered() {
        val result = ChapterMatcher.match(
            audio("音轨甲.mp3", "音轨乙.mp3"),
            novel("目录", "作者简介", "引子", "正章"),
        )
        assertEquals(mapOf("n2" to "a0", "n3" to "a1"), result)
    }

    private fun novel(vararg titles: String): List<NovelChapterSummary> =
        titles.mapIndexed { i, title -> NovelChapterSummary("n$i", i, title) }

    private fun audio(vararg titles: String): List<Chapter> =
        titles.mapIndexed { i, title -> Chapter("a$i", "book", i, title, "content://$i", 1000) }
}
