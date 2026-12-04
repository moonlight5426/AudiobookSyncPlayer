package com.listensync.audiobook.data.comments

import com.listensync.audiobook.data.network.awaitResult
import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.nodes.Document

internal data class CommentResponse(val body: String, val mimeType: String?, val url: String)

internal class CommentHttp(client: OkHttpClient, private val userAgent: String) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()

    suspend fun execute(request: Request): CommentResponse {
        val tagged = request.newBuilder().header("User-Agent", request.header("User-Agent") ?: userAgent).build()
        return try {
            client.newCall(tagged).awaitResult { response ->
                if (response.code in setOf(401, 403, 407, 412, 418, 429, 451) ||
                    response.header("cf-mitigated").equals("challenge", ignoreCase = true) ||
                    (response.isRedirect && isRestrictionAddress(response.header("Location").orEmpty()))
                ) {
                    val retryAfter = response.header("Retry-After")?.toLongOrNull()?.coerceIn(1, 86_400)?.times(1000)
                    throw CommentSourceException(
                        CommentFailure.RESTRICTED, "当前访问受限，请稍后重试或切换评论源", retryAfter,
                    )
                }
                if (response.isRedirect) {
                    throw CommentSourceException(CommentFailure.RESPONSE, "接口返回重定向，请填写可直接访问的地址")
                }
                if (!response.isSuccessful) throw CommentSourceException(
                    if (response.code >= 500) CommentFailure.NETWORK else CommentFailure.RESPONSE,
                    "评论请求失败（HTTP ${response.code}）",
                )
                val responseBody = response.body
                    ?: throw CommentSourceException(CommentFailure.RESPONSE, "评论源返回空响应")
                val source = responseBody.source()
                if (source.request(2L * 1024 * 1024 + 1)) {
                    throw CommentSourceException(CommentFailure.RESPONSE, "评论响应超过大小上限")
                }
                val type = responseBody.contentType()
                CommentResponse(
                    source.readString(type?.charset(Charsets.UTF_8) ?: Charsets.UTF_8),
                    type?.subtype, response.request.url.toString(),
                )
            }
        } catch (error: CommentSourceException) {
            throw error
        } catch (_: IOException) {
            throw CommentSourceException(CommentFailure.NETWORK, "网络请求失败，请检查连接或稍后重试")
        }
    }
}

internal fun isRestrictionAddress(address: String): Boolean {
    val url = address.toHttpUrlOrNull()
    if (url?.host in setOf("sec.douban.com", "accounts.douban.com")) return true
    val path = url?.encodedPath ?: address.substringBefore('?').substringBefore('#')
    val screens = setOf("login", "signin", "captcha", "verify", "challenge")
    return path.lowercase().split('/').any { it.substringBefore('.') in screens }
}

internal fun rejectRestrictedPage(document: Document, sourceName: String) {
    val title = document.title().lowercase()
    val restrictionLabels = listOf(
        "访问受限", "异常请求", "访问异常", "访问验证", "安全验证", "人机验证", "机器人验证", "登录豆瓣", "登录 / 注册",
        "请求过于频繁", "访问频繁", "captcha", "access denied", "just a moment", "verify you are human", "request blocked",
    )
    val restrictedTitle = restrictionLabels.any(title::contains) ||
        document.select("h1").any { heading -> restrictionLabels.any(heading.text().lowercase()::contains) }
    val challenge = document.selectFirst(
        "form[action*=captcha], form[action*=verify], form[action*=challenge], form[action*=login], " +
            "input[name=captcha-solution], #challenge-form, #cf-challenge-running, #captcha-form, [data-sitekey]",
    ) != null
    if (restrictedTitle || challenge || isRestrictionAddress(document.location())) {
        throw CommentSourceException(CommentFailure.RESTRICTED, "$sourceName 当前访问受限，请稍后重试或切换其他评论源")
    }
}
