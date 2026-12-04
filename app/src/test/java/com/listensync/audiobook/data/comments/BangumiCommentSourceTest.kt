package com.listensync.audiobook.data.comments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BangumiCommentSourceTest {
    @Test
    fun matchesChineseBookNameInJsonAndIgnoresNonBookSubjects() {
        val response = """{"data":[
            {"id":2,"type":2,"name":"归山"},
            {"id":8,"type":1,"name":"山へ","name_cn":"归山"},
            {"id":9,"type":1,"name":"陌生条目"}]}"""
        assertEquals("8", BangumiParser.findBook(response, commentQuery())?.id)
    }

    @Test
    fun extractsBangumiJsonCommentsAndChapterRelevance() {
        val response = CommentResponse(
            """{"data":[
                {"id":10,"user":{"nickname":"甲"},"comment":"第12章令人意外","updated_at":"2026-11-15","like_count":4},
                {"id":11,"user":{"username":"乙"},"comment":"阅读记录。"},
                {"id":12,"comment":""}
            ]}""", "json", "https://bgm.tv/subject/8/comments",
        )
        val items = BangumiParser.comments(response, commentQuery())
        assertEquals(listOf("甲", "乙"), items.map(FetchedComment::author))
        assertEquals("2026-11-15", items.first().publishedAtText)
        assertEquals(4, items.first().likes)
        assertTrue(items.first().chapterMatched)
        assertFalse(items.last().chapterMatched)
    }

    @Test
    fun extractsPublicSiteShortCommentMarkup() {
        val html = """<div id="comment_box"><div class="item clearit" data-item-user="sample">
            <div class="text_container"><div class="text"><a class="l" href="/user/sample">读者</a>
            <small class="grey">读过</small><small class="grey">@ 2026-11-15 08:20</small>
            <p class="comment">归来写得很温柔。</p><div id="likes_grid_123" class="likes_grid"></div>
            </div></div></div></div>"""
        val result = BangumiParser.comments(CommentResponse(html, "html", "https://bgm.tv/subject/8/comments"), commentQuery())
        assertEquals("123", result.single().externalId)
        assertEquals("读者", result.single().author)
        assertEquals("2026-11-15 08:20", result.single().publishedAtText)
        assertTrue(result.single().chapterMatched)
    }
}
