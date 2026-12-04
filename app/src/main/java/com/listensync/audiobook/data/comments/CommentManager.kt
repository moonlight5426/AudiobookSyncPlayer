package com.listensync.audiobook.data.comments

import com.listensync.audiobook.data.db.ChapterComment
import com.listensync.audiobook.data.db.ChapterCommentFetch
import com.listensync.audiobook.data.db.CommentDao
import com.listensync.audiobook.data.db.CustomCommentSource
import com.listensync.audiobook.data.prefs.CommentPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

data class CommentIssue(val sourceName: String, val failure: CommentFailure, val message: String)

data class CommentLoadState(
    val query: CommentQuery,
    val loading: Boolean,
    val sourceCount: Int = 0,
    val issues: List<CommentIssue> = emptyList(),
)

/** Requests enter on the main thread. Each source serializes work across chapters. */
class CommentManager(
    private val scope: CoroutineScope,
    private val dao: CommentDao,
    private val preferences: CommentPreferences,
    client: OkHttpClient,
    userAgent: String,
) {
    private val http = CommentHttp(client, userAgent)
    private val builtIns = listOf(DoubanPublicCommentSource(http), BangumiCommentSource(http))
    private val sourceLocks = mutableMapOf<String, Mutex>()
    private val networkSlots = Semaphore(3)
    private val failures = mutableMapOf<String, Cooldown>()
    private val active = mutableMapOf<String, RequestJob>()
    private val _states = MutableStateFlow<Map<String, CommentLoadState>>(emptyMap())
    val states = _states.asStateFlow()

    fun ensureFetched(query: CommentQuery, sources: List<CommentSourceInfo> = emptyList()) {
        schedule(query, sources, force = false)
    }

    fun refresh(query: CommentQuery, sources: List<CommentSourceInfo> = emptyList()) {
        schedule(query, sources, force = true)
    }

    fun cancel(chapterId: String, automaticOnly: Boolean = false) {
        val request = active[chapterId] ?: return
        if (!automaticOnly || !request.force) request.job.cancel()
    }

    suspend fun clear(chapterId: String) {
        active[chapterId]?.job?.cancelAndJoin()
        dao.clearChapter(chapterId)
        _states.update { it - chapterId }
    }

    fun observe(chapterId: String) = dao.observeChapter(chapterId)

    private fun schedule(query: CommentQuery, sources: List<CommentSourceInfo>, force: Boolean) {
        val old = active[query.chapterId]
        if (old != null && old.job.isActive && old.query == query && old.sources == sources && (old.force || !force)) return

        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                old?.job?.cancelAndJoin()
                val settings = preferences.settings.first()
                if (!force && !settings.autoFetchEnabled) return@launch
                val enabled = builtIns.filter { it.info.id in settings.enabledBuiltInIds }.map {
                    ConfiguredSource(it.info, plugin = it)
                } + dao.enabledCustomSources().map { ConfiguredSource(it.info, custom = it) }
                update(query, loading = true, count = enabled.size)

                val ttlMs = settings.cacheTtlHours * 3_600_000L
                val issues = supervisorScope {
                    enabled.map { source ->
                        async {
                            try {
                                fetchOne(source, query, ttlMs, force)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                CommentIssue(source.info.name, CommentFailure.RESPONSE, "无法刷新此来源的评论")
                            }
                        }
                    }.awaitAll().filterNotNull()
                }
                update(query, loading = false, count = enabled.size, issues = issues)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                update(query, loading = false, count = 1, issues = listOf(
                    CommentIssue("缓存", CommentFailure.RESPONSE, "无法读取评论配置或缓存"),
                ))
            }
        }
        active[query.chapterId] = RequestJob(query, sources, force, job)
        job.invokeOnCompletion { error ->
            scope.launch {
                if (active[query.chapterId]?.job === job) {
                    active.remove(query.chapterId)
                    if (error is CancellationException) {
                        _states.update { current ->
                            if (current[query.chapterId]?.loading == true) current - query.chapterId else current
                        }
                    }
                }
            }
        }
        job.start()
    }

    private suspend fun fetchOne(
        source: ConfiguredSource, query: CommentQuery, ttlMs: Long, force: Boolean,
    ): CommentIssue? = sourceLocks.getOrPut(source.info.id, ::Mutex).withLock {
        val info = source.info
        val queryKey = info.queryKey(query)
        val requestKey = info.requestKey(query)
        val now = System.currentTimeMillis()
        val current = dao.fetch(query.chapterId, info.id)
        if (!force && current != null && current.queryKey == queryKey && isCommentCacheFresh(current.fetchedAtMs, now, ttlMs)) {
            return@withLock noMatchIssue(current)
        }

        if (!force && info.bookScoped) {
            val cached = dao.reusableBookComments(query.bookId, info.id, requestKey, now - ttlMs, now)
            if (cached != null) {
                val comments = withContext(Dispatchers.Default) {
                    cached.comments.map { old ->
                        FetchedComment(
                            old.externalId, old.author, old.content, old.publishedAtText, old.likes,
                            ChapterRelevance.matches(old.content, query), old.sourceUrl,
                        )
                    }.sortedByDescending(FetchedComment::chapterMatched)
                }
                val fetch = cached.fetch.copy(
                    chapterId = query.chapterId, querySummary = query.querySummary, queryKey = queryKey,
                    matchedChapterLabel = chapterLabel(query, comments),
                )
                dao.replace(fetch, rows(fetch, comments), source.custom)
                return@withLock noMatchIssue(fetch)
            }
        }

        failures.entries.removeAll { now >= it.value.until }
        val cooled = failures[info.id] ?: failures[requestKey]
        if (cooled != null && (!force || cooled.serverAsked)) return@withLock cooled.issue

        try {
            val result = networkSlots.withPermit {
                withContext(Dispatchers.IO) {
                    val plugin = source.plugin ?: CustomRuleCommentSource(
                        info, CommentRule.parse(checkNotNull(source.custom).ruleJson), http,
                    )
                    plugin.fetch(query)
                }
            }
            currentCoroutineContext().ensureActive()
            val sorted = result.comments.distinctBy(FetchedComment::externalId).take(COMMENT_LIMIT)
                .sortedByDescending(FetchedComment::chapterMatched)
            val fetch = ChapterCommentFetch(
                query.chapterId, info.id, info.name, result.querySummary, queryKey, requestKey,
                result.matchedBookTitle, result.matchedChapterLabel, System.currentTimeMillis(), sorted.size,
            )
            dao.replace(fetch, rows(fetch, sorted), source.custom)
            failures.remove(requestKey)
            failures.remove(info.id)
            noMatchIssue(fetch)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: CommentSourceException) {
            val issue = CommentIssue(info.name, error.failure, error.message.orEmpty())
            if (error.failure == CommentFailure.NO_MATCH) {
                dao.replace(
                    ChapterCommentFetch(
                        query.chapterId, info.id, info.name, query.querySummary, queryKey, requestKey,
                        null, null, System.currentTimeMillis(), 0,
                    ),
                    emptyList(), source.custom,
                )
            } else {
                val siteRestricted = error.failure == CommentFailure.RESTRICTED
                failures[if (siteRestricted) info.id else requestKey] = Cooldown(
                    System.currentTimeMillis() + (error.retryAfterMs ?: if (siteRestricted) 600_000L else 60_000L),
                    issue, serverAsked = error.retryAfterMs != null,
                )
            }
            issue
        } catch (_: IllegalArgumentException) {
            CommentIssue(info.name, CommentFailure.CONFIG, "评论源配置无效，请检查规则")
        } catch (_: Exception) {
            CommentIssue(info.name, CommentFailure.RESPONSE, "无法处理此来源的评论")
        }
    }

    private fun rows(fetch: ChapterCommentFetch, comments: List<FetchedComment>): List<ChapterComment> =
        comments.mapIndexed { index, comment ->
            ChapterComment(
                chapterId = fetch.chapterId, sourceId = fetch.sourceId, externalId = comment.externalId, ordinal = index,
                author = comment.author, content = comment.content, publishedAtText = comment.publishedAtText,
                likes = comment.likes, chapterMatched = comment.chapterMatched, sourceName = fetch.sourceName,
                sourceUrl = comment.sourceUrl,
            )
        }

    private fun noMatchIssue(fetch: ChapterCommentFetch): CommentIssue? =
        if (fetch.matchedBookTitle == null) CommentIssue(fetch.sourceName, CommentFailure.NO_MATCH, "未找到匹配的书籍")
        else null

    private fun chapterLabel(query: CommentQuery, comments: List<FetchedComment>) =
        query.chapterTitleForSearch.takeIf { comments.any(FetchedComment::chapterMatched) }

    private fun update(query: CommentQuery, loading: Boolean, count: Int, issues: List<CommentIssue> = emptyList()) {
        _states.update { it + (query.chapterId to CommentLoadState(query, loading, count, issues)) }
    }

    private data class ConfiguredSource(
        val info: CommentSourceInfo, val plugin: CommentSourcePlugin? = null, val custom: CustomCommentSource? = null,
    )

    private data class RequestJob(
        val query: CommentQuery, val sources: List<CommentSourceInfo>, val force: Boolean, val job: Job,
    )

    private data class Cooldown(val until: Long, val issue: CommentIssue, val serverAsked: Boolean)
}

internal fun isCommentCacheFresh(fetchedAt: Long, now: Long, ttlMs: Long): Boolean =
    fetchedAt <= now && fetchedAt > now - ttlMs
