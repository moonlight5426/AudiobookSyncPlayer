package com.listensync.audiobook.data.comments

import java.net.URLEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.select.QueryParser
import org.jsoup.select.Selector

class CommentRule private constructor(
    private val template: String,
    private val origin: HttpUrl,
    internal val headers: Headers,
    internal val format: Format,
    internal val keyword: String?,
) {
    internal sealed interface Format {
        val item: String
        val author: String
        val content: String
        val time: String?
        val likes: String?

        data class Json(
            override val item: String, override val author: String, override val content: String,
            override val time: String?, override val likes: String?,
        ) : Format

        data class Html(
            override val item: String, override val author: String, override val content: String,
            override val time: String?, override val likes: String?,
        ) : Format
    }

    val usesHttp: Boolean get() = !origin.isHttps

    fun url(query: CommentQuery): HttpUrl {
        val values = mapOf(
            "bookTitle" to query.bookTitleForSearch,
            "chapterTitle" to query.chapterTitleForSearch,
            "chapterNumber" to query.chapterNumberForSearch?.toString().orEmpty(),
            "chapterIndex" to (query.chapterOrdinal + 1).toString(),
        )
        val rendered = placeholder.replace(template) { encode(values.getValue(it.groupValues[1])) }
        val resolved = safeUrl(rendered)
        require(resolved.scheme == origin.scheme && resolved.host == origin.host && resolved.port == origin.port) {
            "URL 占位符无法改变请求主机"
        }
        return resolved
    }

    companion object {
        private val placeholder = Regex("""\{([a-zA-Z][a-zA-Z0-9]*)\}""")
        private val supported = setOf("bookTitle", "chapterTitle", "chapterNumber", "chapterIndex")
        private val pathPart = Regex("""[\p{L}\p{N}_$-]+""")

        fun parse(raw: String): CommentRule {
            require(raw.length <= 24_000) { "规则文本超过大小上限" }
            val root = try {
                CommentJson.parse(raw) as? JsonObject
            } catch (_: CommentSourceException) {
                null
            } ?: throw IllegalArgumentException("规则必须是有效的 JSON 对象")

            fun string(name: String, required: Boolean = false): String? {
                val value = root[name]
                if (value == null && !required) return null
                return (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?.trim()?.takeIf(String::isNotEmpty) ?: throw IllegalArgumentException("请填写字符串字段 $name")
            }

            fun dotPath(name: String, itemPath: Boolean = false, optional: Boolean = false): String? {
                val path = string(name, required = !optional) ?: return null
                require((itemPath && path == "$") || path.removePrefix("$.").split('.').all(pathPart::matches)) {
                    "$name 需要是有效的 JSON 点路径"
                }
                return path
            }

            fun css(name: String, optional: Boolean = false): String? {
                val selector = string(name, required = !optional) ?: return null
                require(selector.length <= 512) { "$name 选择器过长" }
                try {
                    QueryParser.parse(selector)
                } catch (_: Selector.SelectorParseException) {
                    throw IllegalArgumentException("$name CSS 选择器无效")
                } catch (_: IllegalArgumentException) {
                    throw IllegalArgumentException("$name CSS 选择器无效")
                }
                return selector
            }

            val template = checkNotNull(string("requestUrlTemplate", true))
            require(template.length <= 4096) { "请求地址模板过长" }
            val authority = template.substringAfter("://", "").takeWhile { it !in "/?#" }
            require(authority.isNotEmpty() && '{' !in authority && '}' !in authority) {
                "URL 占位符只能出现在路径或查询参数中"
            }
            val sample = placeholder.replace(template) {
                require(it.groupValues[1] in supported) { "未知 URL 占位符 ${it.value}" }
                "listensync_sample"
            }
            require('{' !in sample && '}' !in sample) { "URL 占位符格式无效" }
            val origin = safeUrl(sample)
            val headers = Headers.Builder()
            root["headers"]?.let { value ->
                require(value is JsonObject && value.size <= 30) { "headers 必须是键值对象" }
                value.forEach { (name, entry) ->
                    val text = (entry as? JsonPrimitive)?.takeIf { it.isString }?.content
                    require(text != null && text.length <= 4096) { "请求头参数需要是字符串" }
                    try {
                        headers.add(name, text)
                    } catch (_: IllegalArgumentException) {
                        throw IllegalArgumentException("headers 包含无效的请求头")
                    }
                }
            }
            val mode = when (string("mode", true)?.uppercase()) {
                "JSON" -> Format.Json(
                    checkNotNull(dotPath("itemsPath", itemPath = true)), checkNotNull(dotPath("authorField")),
                    checkNotNull(dotPath("contentField")), dotPath("timeField", optional = true),
                    dotPath("likesField", optional = true),
                )
                "HTML" -> Format.Html(
                    checkNotNull(css("itemSelector")), checkNotNull(css("authorSelector")),
                    checkNotNull(css("contentSelector")), css("timeSelector", optional = true),
                    css("likesSelector", optional = true),
                )
                else -> throw IllegalArgumentException("mode 应为 JSON 或 HTML")
            }
            return CommentRule(template, origin, headers.build(), mode, string("chapterMatchKeyword"))
        }

        private fun safeUrl(value: String): HttpUrl {
            val url = value.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("请求地址需要是有效的 HTTP 或 HTTPS URL")
            require(url.username.isEmpty() && url.password.isEmpty() && url.fragment == null && '\\' !in value) {
                "请求地址不能包含用户凭据、片段或反斜杠"
            }
            return url
        }

        private fun encode(text: String): String =
            URLEncoder.encode(text, Charsets.UTF_8.name()).replace("+", "%20").replace("*", "%2A")
    }
}

internal class CustomRuleCommentSource(
    override val info: CommentSourceInfo,
    private val rule: CommentRule,
    private val http: CommentHttp,
) : CommentSourcePlugin {
    override suspend fun fetch(query: CommentQuery): CommentFetchResult {
        val request = Request.Builder().url(rule.url(query)).headers(rule.headers).build()
        val response = http.execute(request)
        return info.result(query, query.bookTitleForSearch, CustomCommentParser.parse(rule, response, query, info.name))
    }
}

internal object CustomCommentParser {
    fun parse(rule: CommentRule, response: CommentResponse, query: CommentQuery, sourceName: String): List<FetchedComment> =
        when (val format = rule.format) {
            is CommentRule.Format.Json -> {
                if (response.mimeType == "html" || response.body.trimStart().startsWith("<")) {
                    rejectRestrictedPage(Jsoup.parse(response.body, response.url), sourceName)
                }
                val root = CommentJson.parse(response.body)
                val items = CommentJson.field(root, format.item) as? kotlinx.serialization.json.JsonArray
                    ?: throw CommentSourceException(CommentFailure.RESPONSE, "未在 ${format.item} 找到评论数组")
                items.asSequence().mapNotNull { item ->
                    createComment(
                        query, CommentJson.text(item, "id", "commentId"),
                        CommentJson.text(item, format.author), CommentJson.text(item, format.content),
                        format.time?.let { CommentJson.text(item, it) },
                        format.likes?.let { parseLikes(CommentJson.text(item, it)) },
                        keyword = rule.keyword,
                    )
                }.take(COMMENT_LIMIT * 4).toList()
            }
            is CommentRule.Format.Html -> {
                val document = Jsoup.parse(response.body, response.url)
                rejectRestrictedPage(document, sourceName)
                document.select(format.item).asSequence().mapNotNull { item ->
                    createComment(
                        query, item.attr("data-id").ifBlank { item.id() },
                        item.selectFirst(format.author)?.text(), item.selectFirst(format.content)?.wholeText(),
                        format.time?.let { item.selectFirst(it)?.text() },
                        format.likes?.let { parseLikes(item.selectFirst(it)?.text()) },
                        keyword = rule.keyword,
                    )
                }.take(COMMENT_LIMIT * 4).toList()
            }
        }
}
