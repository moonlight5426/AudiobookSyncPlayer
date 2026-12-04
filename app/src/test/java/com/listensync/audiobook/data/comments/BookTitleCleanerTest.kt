package com.listensync.audiobook.data.comments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BookTitleCleanerTest {
    @Test
    fun removesReleaseTagsNarrationMarkersAndFormats() {
        assertEquals("风起南桥", BookTitleCleaner.clean("【全集】《风起南桥》[完结]（某某演播） 有声书 MP3"))
        assertEquals("旧巷日记", BookTitleCleaner.clean("有声小说《旧巷日记》 (多人剧) FLAC"))
        assertEquals("小城夜话", BookTitleCleaner.clean("小城夜话 · 张三演播 完结"))
    }

    @Test
    fun keepsMeaningfulParenthesesAndBookSubtitle() {
        assertEquals("星际档案 (新版)", BookTitleCleaner.clean("《星际档案 (新版)》[全集]"))
        assertEquals("远山之旅：归来".replace('：', ':'), BookTitleCleaner.clean("远山之旅：归来[完结]"))
    }

    @Test
    fun detectsExplicitNumbersAndNovelTitleWithoutMatchingChapter112() {
        val query = commentQuery()
        assertEquals(listOf("归来", "风过南桥"), ChapterRelevance.keywords(query))
        assertTrue(ChapterRelevance.matches("我喜欢第十二章的描写", query))
        assertTrue(ChapterRelevance.matches("第12章最感人", query))
        assertTrue(ChapterRelevance.matches("12章很精彩", query))
        assertTrue(ChapterRelevance.matches("Chapter 12 is good", query))
        assertTrue(ChapterRelevance.matches("归来这一段听了两次", query))
        assertFalse(ChapterRelevance.matches("第112章很精彩", query))
        assertFalse(ChapterRelevance.matches("12 分钟就开始了", query))
    }

    @Test
    fun bookCacheKeySurvivesChapterSwitchButViewKeyDoesNot() {
        val source = BuiltInCommentSources.douban
        val first = commentQuery()
        val second = first.copy(chapterId = "next", chapterOrdinal = 12, novelChapterTitle = "第十三章 下雨", chapterNumber = 13)
        assertEquals(source.requestKey(first), source.requestKey(second))
        assertNotEquals(source.queryKey(first), source.queryKey(second))
        assertNotEquals(source.requestKey(first), source.requestKey(first.copy(customSearchOverride = "另一部书")))
        assertNotEquals(source.queryKey(first), source.queryKey(first.copy(customChapterSearchOverride = "第十八章 雨夜")))
    }

    @Test
    fun cacheTtlBoundaryIsExclusiveAndFutureRecordsAreStale() {
        assertTrue(isCommentCacheFresh(fetchedAt = 1001, now = 2000, ttlMs = 1000))
        assertTrue(isCommentCacheFresh(fetchedAt = 2000, now = 2000, ttlMs = 1000))
        assertFalse(isCommentCacheFresh(fetchedAt = 1000, now = 2000, ttlMs = 1000))
        assertFalse(isCommentCacheFresh(fetchedAt = 2001, now = 2000, ttlMs = 1000))
    }
}
