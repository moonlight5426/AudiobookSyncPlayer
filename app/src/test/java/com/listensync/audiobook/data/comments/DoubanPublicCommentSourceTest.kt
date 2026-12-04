package com.listensync.audiobook.data.comments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DoubanPublicCommentSourceTest {
    @Test
    fun findsBookFromPublishedSearchPageDataAndSkipsSeriesAndForeignLinks() {
        val html = """
            <html><title>归山 - 读书 - 豆瓣搜索</title><body><div id="root"></div>
            <script>window.__DATA__ = {"items":[
            {"id":77,"title":"归山","url":"https://book.douban.com/series/77"},
            {"id":88,"title":"归山","url":"https://other.example/subject/88/"},
            {"id":99,"url":"https://book.douban.com/subject/99/","title":"归山：青石卷","abstract":"括号 } 仍是文字"},
            {"id":102,"url":"https://book.douban.com/subject/102/","title":"完全无关"}
            ]}; window.unrelated = true;</script></body></html>
        """.trimIndent()
        assertEquals("99", DoubanPublicParser.findBook(html, commentQuery())?.id)
    }

    @Test
    fun findsBookFromPublicHtmlAnchors() {
        val html = """<div class="result-list">
            <a href="https://book.douban.com/subject/12/">东城风景</a>
            <a href="https://book.douban.com/subject/13/">归山</a></div>"""
        assertEquals("13", DoubanPublicParser.findBook(html, commentQuery())?.id)
    }

    @Test
    fun extractsShortCommentsMarksChapterAndSortsFirst() {
        val html = """<div id="comments">
            <li class="comment-item" data-cid="1">
              <span class="comment-info"><a>甲</a></span>
              <span class="comment-time" title="2026-11-15">11月15日</span>
              <span class="vote-count">23</span>
              <p class="comment-content"><span class="short">整体值得一读。</span></p>
            </li>
            <li class="comment-item" data-cid="2">
              <span class="comment-info"><a>乙</a></span>
              <span class="vote-count">2</span>
              <p class="comment-content"><span class="short">第十二章的转折很精彩。<br/>值得重听。</span></p>
            </li>
            </div>"""
        val query = commentQuery()
        val comments = DoubanPublicParser.comments(html, query, "https://book.douban.com/subject/13/comments/")
        assertEquals("甲", comments[0].author)
        assertEquals("2026-11-15", comments[0].publishedAtText)
        assertEquals(23, comments[0].likes)
        assertFalse(comments[0].chapterMatched)
        assertTrue(comments[1].chapterMatched)
        assertTrue(comments[1].content.contains("值得重听"))
        val result = BuiltInCommentSources.douban.result(query, "归山", comments + comments[1])
        assertEquals(listOf("2", "1"), result.comments.map(FetchedComment::externalId))
        assertEquals("第十二章 归来", result.matchedChapterLabel)
    }

    @Test
    fun stopsOnVerificationPagesAndDoesNotReadEmbeddedResults() {
        val challenge = """<html><head><title>豆瓣访问验证</title></head><body>
            <form action="/captcha"><input name="captcha-solution"></form>
            <script>window.__DATA__ = {"items":[]};</script></body></html>"""
        val error = assertThrows(CommentSourceException::class.java) {
            DoubanPublicParser.findBook(challenge, commentQuery())
        }
        assertEquals(CommentFailure.RESTRICTED, error.failure)
    }
}
