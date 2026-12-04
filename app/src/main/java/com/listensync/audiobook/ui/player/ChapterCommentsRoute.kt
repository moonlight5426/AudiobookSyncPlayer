package com.listensync.audiobook.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.listensync.audiobook.MainViewModel
import com.listensync.audiobook.data.comments.BookTitleCleaner
import com.listensync.audiobook.data.comments.BuiltInCommentSources
import com.listensync.audiobook.data.comments.CommentQuery
import com.listensync.audiobook.data.comments.info
import com.listensync.audiobook.data.db.Book
import com.listensync.audiobook.data.db.Chapter
import com.listensync.audiobook.data.novel.ChapterMatcher

@Composable
fun ChapterCommentsRoute(
    model: MainViewModel,
    book: Book,
    chapter: Chapter,
    novelChapterTitle: String?,
    onManage: () -> Unit,
) {
    val manager = model.comments
    val settings by model.commentSettings.collectAsStateWithLifecycle()
    val custom by model.customCommentSources.collectAsStateWithLifecycle()
    val searchFlow = remember(book.id, chapter.id) { model.observeCommentOverride(book.id, chapter.id) }
    val search by searchFlow.collectAsStateWithLifecycle(initialValue = null)
    val cacheFlow = remember(chapter.id) { manager.observe(chapter.id) }
    val cache by cacheFlow.collectAsStateWithLifecycle(initialValue = null)
    val states by manager.states.collectAsStateWithLifecycle()
    val ready = settings != null && search != null

    val sources = remember(settings?.enabledBuiltInIds, custom) {
        BuiltInCommentSources.all.filter { it.id in settings?.enabledBuiltInIds.orEmpty() } +
            custom.filter { it.enabled }.map { it.info }
    }
    val query = remember(book, chapter, novelChapterTitle, search) {
        CommentQuery(
            bookId = book.id, rawBookTitle = book.title, cleanedBookTitle = BookTitleCleaner.clean(book.title),
            bookArtist = book.artist, chapterId = chapter.id, chapterOrdinal = chapter.ordinal, chapterTitle = chapter.title,
            chapterNumber = novelChapterTitle?.let(ChapterMatcher::chapterNumber) ?: ChapterMatcher.chapterNumber(chapter.title),
            novelChapterTitle = novelChapterTitle, customSearchOverride = search?.bookTitle,
            customChapterSearchOverride = search?.chapterTitle,
        )
    }

    LaunchedEffect(ready, chapter.id, novelChapterTitle, sources, settings?.autoFetchEnabled) {
        if (ready && settings?.autoFetchEnabled == true) manager.ensureFetched(query, sources)
        else manager.cancel(query.chapterId, automaticOnly = true)
    }
    DisposableEffect(chapter.id) {
        onDispose { manager.cancel(chapter.id, automaticOnly = true) }
    }

    CommentsPane(
        query = query, sources = sources, cache = cache, loadState = states[chapter.id], ready = ready,
        onRefresh = { manager.refresh(query, sources) }, onCancel = { manager.cancel(chapter.id) },
        onManage = onManage,
        onSaveQuery = { override ->
            model.saveCommentOverride(book.id, chapter.id, override)
            manager.refresh(
                query.copy(customSearchOverride = override.bookTitle, customChapterSearchOverride = override.chapterTitle),
                sources,
            )
        },
        onClear = { manager.clear(chapter.id) },
    )
}
