package com.listensync.audiobook.data.comments

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup

internal class BangumiCommentSource(private val http: CommentHttp) : CommentSourcePlugin {
    override val info = BuiltInCommentSources.bangumi

    override suspend fun fetch(query: CommentQuery): CommentFetchResult {
        val request = buildJsonObject {
            put("keyword", query.bookTitleForSearch)
            put("filter", buildJsonObject {
                put("type", JsonArray(listOf(JsonPrimitive(1))))
                put("nsfw", false)
            })
        }
        val search = http.execute(
            Request.Builder().url("https://api.bgm.tv/v0/search/subjects?limit=10")
                .header("Accept", "application/json")
                .post(request.toString().toRequestBody("application/json".toMediaType())).build(),
        )
        if (search.mimeType == "html") {
            rejectRestrictedPage(Jsoup.parse(search.body, search.url), info.name)
        }
        val match = BangumiParser.findBook(search.body, query)
            ?: throw CommentSourceException(CommentFailure.NO_MATCH, "未找到匹配的 Bangumi 书籍")

        // Bangumi's documented public API searches books; the subject's public site serves short comments.
        val url = "https://bgm.tv/subject/${match.id}/comments"
        val response = http.execute(Request.Builder().url(url).build())
        return info.result(query, match.title, BangumiParser.comments(response, query))
    }
}

internal object BangumiParser {
    fun findBook(json: String, query: CommentQuery): CommentBookMatch? {
        val root = CommentJson.parse(json)
        val data = CommentJson.array(root, "data")
        val candidates = data.mapNotNull { item ->
            if (CommentJson.number(item, "type") != 1) return@mapNotNull null
            val id = CommentJson.text(item, "id")?.takeIf { it.matches(Regex("""\d+""")) } ?: return@mapNotNull null
            val name = CommentJson.text(item, "name") ?: CommentJson.text(item, "name_cn") ?: return@mapNotNull null
            CommentBookMatch(id, name, CommentJson.text(item, "name_cn"))
        }
        return bestBookMatch(query, candidates)
    }

    fun comments(response: CommentResponse, query: CommentQuery): List<FetchedComment> {
        val prefix = response.body.trimStart()
        return if (response.mimeType?.contains("json") == true || prefix.startsWith("{") || prefix.startsWith("[")) {
            jsonComments(prefix, response.url, query)
        } else htmlComments(response.body, response.url, query)
    }

    private fun jsonComments(body: String, url: String, query: CommentQuery): List<FetchedComment> {
        val root = CommentJson.parse(body)
        val items = if (CommentJson.field(root, "comment") != null) listOf(root) else {
            CommentJson.array(root, "data.comments", "data", "comments")
        }
        return items.asSequence().mapNotNull {
            createComment(
                query = query,
                id = CommentJson.text(it, "id", "comment_id"),
                author = CommentJson.text(it, "user.nickname", "user.username", "nickname", "author"),
                text = CommentJson.text(it, "comment", "content", "text"),
                date = CommentJson.text(it, "updated_at", "created_at", "date"),
                likes = CommentJson.number(it, "likes", "like_count"),
                url = url,
            )
        }.take(COMMENT_LIMIT).toList()
    }

    private fun htmlComments(body: String, url: String, query: CommentQuery): List<FetchedComment> {
        val page = Jsoup.parse(body, url)
        rejectRestrictedPage(page, BuiltInCommentSources.bangumi.name)
        if (page.selectFirst("#comment_box") == null && page.selectFirst(".subject_section") == null) {
            throw CommentSourceException(CommentFailure.RESPONSE, "无法读取 Bangumi 公开吐槽列表")
        }
        return page.select("#comment_box > .item, #comment_box .item.clearit").asSequence().mapNotNull { row ->
            val likes = row.selectFirst("[id^=likes_grid_]")
            val id = likes?.id()?.removePrefix("likes_grid_")?.takeIf(String::isNotEmpty)
                ?: row.attr("data-item-user")
            createComment(
                query = query,
                id = id,
                author = row.selectFirst(".text a.l, .text a[href*=/user/]")?.text(),
                text = row.selectFirst("p.comment, .comment")?.wholeText(),
                date = row.select(".text > small.grey, time").lastOrNull()?.text()?.removePrefix("@")?.trim(),
                likes = parseLikes(row.selectFirst(".like_count, .likes_count, .likes_grid [data-count]")?.let {
                    it.attr("data-count").ifBlank { it.text() }
                }),
                url = url,
            )
        }.take(COMMENT_LIMIT).toList()
    }
}
