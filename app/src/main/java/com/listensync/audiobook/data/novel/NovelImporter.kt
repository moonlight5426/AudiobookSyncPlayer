package com.listensync.audiobook.data.novel

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.listensync.audiobook.data.db.LibraryDao
import com.listensync.audiobook.data.db.Novel
import com.listensync.audiobook.data.db.NovelChapter
import com.listensync.audiobook.data.db.NovelChapterSummary
import com.listensync.audiobook.data.db.NovelDao
import com.listensync.audiobook.data.db.NovelFormat
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class NovelImporter(
    private val context: Context,
    private val library: LibraryDao,
    private val dao: NovelDao,
) {
    suspend fun import(bookId: String, uri: Uri): Novel = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: throw IOException("无法读取小说文件名")
        val title = name.substringBeforeLast('.').ifBlank { "本地小说" }
        val format = when (name.substringAfterLast('.').lowercase()) {
            "txt" -> NovelFormat.TXT
            "epub" -> NovelFormat.EPUB
            else -> throw IOException("请选择 TXT 或 EPUB 小说文件")
        }
        val coroutine = currentCoroutineContext()
        val parsed = resolver.openInputStream(uri)?.use { input ->
            when (format) {
                NovelFormat.TXT -> TxtNovelParser.parse(input, title, coroutine::ensureActive)
                NovelFormat.EPUB -> EpubNovelParser.parse(input, title, context.cacheDir, coroutine::ensureActive)
            }
        } ?: throw IOException("无法打开小说文件")
        val summaries = parsed.chapters.mapIndexed { index, chapter ->
            NovelChapterSummary(UUID.randomUUID().toString(), index, chapter.title.take(300))
        }
        val audio = library.chapters(bookId)
        require(audio.isNotEmpty()) { "该有声书已不存在" }
        val bookTitle = library.book(bookId)?.title
        val mappings = ChapterMatcher.match(audio, summaries, bookTitle)
        val chapters = summaries.map { summary ->
            NovelChapter(
                summary.id, bookId, summary.ordinal, summary.title,
                parsed.chapters[summary.ordinal].content, mappings[summary.id],
            )
        }
        val novel = Novel(bookId, parsed.title.take(300), format, chapters.size, System.currentTimeMillis())
        coroutine.ensureActive()
        dao.replace(novel, chapters)
        novel
    }
}
