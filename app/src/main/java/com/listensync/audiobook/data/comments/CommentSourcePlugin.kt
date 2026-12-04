package com.listensync.audiobook.data.comments

import com.listensync.audiobook.data.db.CustomCommentSource
import com.listensync.audiobook.data.novel.ChapterMatcher
import java.io.IOException
import java.security.MessageDigest

data class CommentQuery(
    val bookId: String,
    val rawBookTitle: String,
    val cleanedBookTitle: String,
    val bookArtist: String?,
    val chapterId: String,
    val chapterOrdinal: Int,
    val chapterTitle: String,
    val chapterNumber: Int?,
    val novelChapterTitle: String?,
    val customSearchOverride: String? = null,
    val customChapterSearchOverride: String? = null,
) {
    val bookTitleForSearch: String
        get() = customSearchOverride?.trim()?.takeIf(String::isNotEmpty) ?: cleanedBookTitle
    val chapterTitleForSearch: String
        get() = customChapterSearchOverride?.trim()?.takeIf(String::isNotEmpty)
            ?: novelChapterTitle?.takeIf(String::isNotBlank) ?: chapterTitle
    val chapterNumberForSearch: Int?
        get() {
            val override = customChapterSearchOverride?.trim()?.takeIf(String::isNotEmpty) ?: return chapterNumber
            return ChapterMatcher.chapterNumber(override) ?: ChapterMatcher.parseNumber(override)
        }
    val querySummary: String get() = "$bookTitleForSearch · $chapterTitleForSearch"
}

data class FetchedComment(
    val externalId: String,
    val author: String,
    val content: String,
    val publishedAtText: String? = null,
    val likes: Int = 0,
    val chapterMatched: Boolean = false,
    val sourceUrl: String? = null,
)

data class CommentFetchResult(
    val sourceId: String,
    val sourceName: String,
    val querySummary: String,
    val matchedBookTitle: String?,
    val matchedChapterLabel: String?,
    val comments: List<FetchedComment>,
)

data class CommentSourceInfo(
    val id: String,
    val name: String,
    val description: String,
    val bookScoped: Boolean = false,
    val revision: String = "1",
) {
    fun requestKey(query: CommentQuery): String = if (bookScoped) {
        commentHash(id, revision, query.bookTitleForSearch, query.bookArtist.orEmpty())
    } else {
        queryKey(query)
    }

    fun queryKey(query: CommentQuery): String = commentHash(
        id, revision, query.bookTitleForSearch, query.bookArtist.orEmpty(), query.chapterTitleForSearch,
        query.chapterNumberForSearch?.toString().orEmpty(), query.chapterOrdinal.toString(),
    )
}

interface CommentSourcePlugin {
    val info: CommentSourceInfo
    suspend fun fetch(query: CommentQuery): CommentFetchResult
}

object BuiltInCommentSources {
    val douban = CommentSourceInfo("douban_books", "豆瓣读书", "公开书籍检索与短评", bookScoped = true)
    val bangumi = CommentSourceInfo("bangumi_books", "Bangumi", "公开 API 检索与公开吐槽", bookScoped = true)
    val all = listOf(douban, bangumi)
    val ids = all.map(CommentSourceInfo::id).toSet()
}

val CustomCommentSource.info: CommentSourceInfo
    get() = CommentSourceInfo(id, name, "自定义规则", revision = commentHash(ruleJson, name))

enum class CommentFailure { NETWORK, NO_MATCH, RESTRICTED, RESPONSE, CONFIG }

class CommentSourceException(
    val failure: CommentFailure,
    message: String,
    val retryAfterMs: Long? = null,
) : IOException(message)

internal const val COMMENT_LIMIT = 40

internal fun commentHash(vararg values: String): String {
    val hash = MessageDigest.getInstance("SHA-256")
    for (value in values) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        hash.update("${bytes.size}:".toByteArray())
        hash.update(bytes)
    }
    return hash.digest().joinToString("") { "%02x".format(it) }
}

internal fun createComment(
    query: CommentQuery,
    id: String?,
    author: String?,
    text: String?,
    date: String? = null,
    likes: Int? = null,
    url: String? = null,
    keyword: String? = null,
): FetchedComment? {
    val content = text?.trim()?.takeIf(String::isNotEmpty)?.take(8000) ?: return null
    val name = author?.trim()?.takeIf(String::isNotEmpty)?.take(80) ?: "匿名"
    val time = date?.trim()?.takeIf(String::isNotEmpty)?.take(100)
    return FetchedComment(
        externalId = id?.trim()?.takeIf(String::isNotEmpty)?.take(240) ?: commentHash(name, content, time.orEmpty()),
        author = name,
        content = content,
        publishedAtText = time,
        likes = likes?.coerceAtLeast(0) ?: 0,
        chapterMatched = ChapterRelevance.matches(content, query, keyword),
        sourceUrl = url,
    )
}

internal fun CommentSourceInfo.result(
    query: CommentQuery, title: String, comments: List<FetchedComment>,
): CommentFetchResult {
    val ordered = comments.distinctBy(FetchedComment::externalId)
        .sortedByDescending(FetchedComment::chapterMatched).take(COMMENT_LIMIT)
    return CommentFetchResult(
        id, name, query.querySummary, title,
        query.chapterTitleForSearch.takeIf { ordered.any(FetchedComment::chapterMatched) }, ordered,
    )
}

internal fun parseLikes(text: String?): Int? {
    val value = text?.replace(",", "")?.replace("，", "") ?: return null
    val match = Regex("""\d+(?:\.\d+)?\s*万?""").find(value)?.value?.trim() ?: return null
    val multiplier = if (match.endsWith("万")) 10_000 else 1
    return match.removeSuffix("万").trim().toDoubleOrNull()?.times(multiplier)?.toInt()
}
