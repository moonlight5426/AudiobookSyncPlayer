package com.listensync.audiobook.data.comments

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

internal class DoubanPublicCommentSource(private val http: CommentHttp) : CommentSourcePlugin {
    override val info = BuiltInCommentSources.douban

    override suspend fun fetch(query: CommentQuery): CommentFetchResult {
        val searchUrl = "https://search.douban.com/book/subject_search".toHttpUrl().newBuilder()
            .addQueryParameter("search_text", query.bookTitleForSearch).build()
        val search = http.execute(Request.Builder().url(searchUrl).build())
        val match = DoubanPublicParser.findBook(search.body, query, search.url)
            ?: throw CommentSourceException(CommentFailure.NO_MATCH, "未找到匹配的豆瓣书籍")
        val url = "https://book.douban.com/subject/${match.id}/comments/"
        val response = http.execute(Request.Builder().url(url).build())
        return info.result(query, match.title, DoubanPublicParser.comments(response.body, query, url))
    }
}

internal object DoubanPublicParser {
    private val bookPath = Regex("""/subject/(\d+)/?""")
    private val pageData = Regex("""window\.__DATA__\s*=\s*""")

    fun findBook(
        html: String, query: CommentQuery, url: String = "https://search.douban.com/book/subject_search",
    ): CommentBookMatch? {
        val page = Jsoup.parse(html, url)
        rejectRestrictedPage(page, BuiltInCommentSources.douban.name)

        val htmlMatches = page.select("#content a[href], .result-list a[href], .item-root a[href]")
            .mapNotNull { anchor -> book(anchor.absUrl("href"), anchor.ownText().ifBlank { anchor.text() }) }
        val publicData = readPageData(page)
        val dataItems = CommentJson.field(publicData, "items") as? kotlinx.serialization.json.JsonArray
        val jsonMatches = dataItems?.mapNotNull { item ->
            book(CommentJson.text(item, "url").orEmpty(), CommentJson.text(item, "title").orEmpty())
        }.orEmpty()

        if (dataItems == null && htmlMatches.isEmpty() &&
            page.selectFirst(".no-result, .no-results, .search-none") == null &&
            !page.text().contains("没有找到")
        ) throw CommentSourceException(CommentFailure.RESPONSE, "无法读取豆瓣公开搜索结果")
        return bestBookMatch(query, (jsonMatches + htmlMatches).distinctBy(CommentBookMatch::id))
    }

    fun comments(html: String, query: CommentQuery, url: String): List<FetchedComment> {
        val page = Jsoup.parse(html, url)
        rejectRestrictedPage(page, BuiltInCommentSources.douban.name)
        val rows = page.select(".comment-item, li.comment-item")
        if (rows.isEmpty() && page.selectFirst("#comments, .comments, .no-comment") == null &&
            !page.title().contains("短评")
        ) throw CommentSourceException(CommentFailure.RESPONSE, "无法读取豆瓣公开短评列表")

        return rows.asSequence().mapNotNull { row ->
            val id = row.attr("data-cid").ifBlank { row.id().removePrefix("comment-") }
            createComment(
                query = query, id = id,
                author = row.selectFirst(".comment-info a, .comment-author")?.text(),
                text = row.selectFirst(".comment-content .short, .short, .comment-content")?.wholeText(),
                date = row.selectFirst(".comment-time")?.let { it.attr("title").ifBlank { it.text() } },
                likes = parseLikes(row.selectFirst(".vote-count, .comment-vote .votes")?.text()),
                url = url,
            )
        }.take(COMMENT_LIMIT).toList()
    }

    private fun book(url: String, title: String): CommentBookMatch? {
        val address = url.toHttpUrlOrNull() ?: return null
        if (address.host != "book.douban.com") return null
        val id = bookPath.matchEntire(address.encodedPath)?.groupValues?.get(1) ?: return null
        val text = Jsoup.parse(title).text().trim().takeIf(String::isNotEmpty) ?: return null
        return CommentBookMatch(id, text)
    }

    // The search page publishes its initial results as JSON. Read only that literal, without running scripts.
    private fun readPageData(page: Document): kotlinx.serialization.json.JsonElement? {
        for (node in page.select("script")) {
            val script = node.data()
            val assignment = pageData.find(script) ?: continue
            val start = assignment.range.last + 1
            if (script.getOrNull(start) != '{') continue
            var depth = 0
            var quoted = false
            var escaped = false
            for (index in start until script.length) {
                val char = script[index]
                if (quoted) {
                    if (escaped) escaped = false
                    else if (char == '\\') escaped = true
                    else if (char == '"') quoted = false
                } else when (char) {
                    '"' -> quoted = true
                    '{' -> depth++
                    '}' -> if (--depth == 0) return CommentJson.parse(script.substring(start, index + 1))
                }
            }
        }
        return null
    }
}
