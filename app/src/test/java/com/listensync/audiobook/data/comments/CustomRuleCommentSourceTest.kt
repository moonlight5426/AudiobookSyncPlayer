package com.listensync.audiobook.data.comments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomRuleCommentSourceTest {
    private val jsonRule = """{
      "requestUrlTemplate":"https://example.org/api/{chapterIndex}?book={bookTitle}&chapter={chapterTitle}&number={chapterNumber}",
      "headers":{"X-Library":"local"},
      "mode":"JSON","itemsPath":"data.comments","authorField":"user.name","contentField":"text",
      "timeField":"createdAt","likesField":"stats.likes"
    }""".trimIndent()

    @Test
    fun encodesQueryPlaceholdersWithoutInjectingParametersOrChangingHosts() {
        val query = commentQuery().copy(customSearchOverride = "名 & 书/1+#?", customChapterSearchOverride = "第十七章 夜&雨")
        val rule = CommentRule.parse(jsonRule)
        val url = rule.url(query)
        assertEquals("/api/12", url.encodedPath)
        assertEquals("名 & 书/1+#?", url.queryParameter("book"))
        assertEquals("第十七章 夜&雨", url.queryParameter("chapter"))
        assertEquals("17", url.queryParameter("number"))
        assertEquals(setOf("book", "chapter", "number"), url.queryParameterNames)
        assertTrue(url.encodedQuery.orEmpty().contains("%26"))
        assertEquals("local", rule.headers["X-Library"])
    }

    @Test
    fun extractsNestedJsonAndSupportsEmptyItemLists() {
        val rule = CommentRule.parse(jsonRule)
        val response = CommentResponse(
            """{"data":{"comments":[{"id":"x","user":{"name":"甲"},"text":"第12章的伏笔","createdAt":"12月2日","stats":{"likes":7}}]}}""",
            "json", "https://example.org/api",
        )
        val comment = CustomCommentParser.parse(rule, response, commentQuery(), "我的源").single()
        assertEquals("x", comment.externalId)
        assertEquals("甲", comment.author)
        assertEquals(7, comment.likes)
        assertEquals("12月2日", comment.publishedAtText)
        assertTrue(comment.chapterMatched)
        assertEquals(emptyList<FetchedComment>(), CustomCommentParser.parse(
            rule, response.copy(body = """{"data":{"comments":[]}}"""), commentQuery(), "我的源",
        ))
    }

    @Test
    fun extractsCssRulesAndUsesExplicitChapterKeyword() {
        val rule = CommentRule.parse("""{
          "requestUrlTemplate":"http://example.org/reviews?book={bookTitle}",
          "mode":"HTML","itemSelector":"ul > li.note","authorSelector":".name","contentSelector":".body",
          "timeSelector":"time","likesSelector":".votes","chapterMatchKeyword":"山谷"
        }""".trimIndent())
        val html = """<ul><li class="note" data-id="a"><b class="name">甲</b><span class="body">山谷 &amp; 故事</span>
          <time>12月2日</time><span class="votes">1.2 万</span></li>
          <li class="note"><b class="name">乙</b><span class="body">第12章</span></li></ul>"""
        val items = CustomCommentParser.parse(rule, CommentResponse(html, "html", "http://example.org/reviews"), commentQuery(), "自建")
        assertEquals("山谷 & 故事", items.first().content)
        assertEquals(12000, items.first().likes)
        assertTrue(rule.usesHttp)
        assertTrue(items.first().chapterMatched)
        assertFalse(items.last().chapterMatched)
    }

    @Test
    fun rejectsIllegalSchemesMalformedRulesHostPlaceholdersAndBadCss() {
        listOf(
            "not JSON",
            jsonRule.replace("https://example.org", "file://example.org"),
            jsonRule.replace("https://example.org", "ftp://example.org"),
            jsonRule.replace("example.org", "{bookTitle}.org"),
            jsonRule.replace("{bookTitle}", "{unknown}"),
            jsonRule.replace("data.comments", "data..comments"),
            """{"mode":"HTML","requestUrlTemplate":"https://example.org","itemSelector":"li[","authorSelector":".a","contentSelector":".b"}""",
            """{"mode":"JSON","requestUrlTemplate":"https://example.org","itemsPath":"data","authorField":"name"}""",
        ).forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) { CommentRule.parse(invalid) }
        }
    }
}
