package com.listensync.audiobook.data.importer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import com.listensync.audiobook.data.db.Book
import com.listensync.audiobook.data.db.Chapter
import com.listensync.audiobook.data.db.LibraryDao
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AudioImporter(
    context: Context,
    private val dao: LibraryDao,
    private val artworkFiles: ArtworkFiles,
) {
    private val resolver = context.contentResolver
    private val scanner = SafAudioScanner(resolver)
    private val reader = AudioMetadataReader(context)
    private val libraryWrites = Mutex()

    suspend fun importFolder(uri: Uri): Book = import(treeUri = uri, selected = emptyList())

    suspend fun importFiles(uris: List<Uri>): Book = import(treeUri = null, selected = uris)

    private suspend fun import(treeUri: Uri?, selected: List<Uri>): Book = withContext(Dispatchers.IO) {
        libraryWrites.withLock {
            val bookId = UUID.randomUUID().toString()
            val newGrants = mutableSetOf<Uri>()
            var committed = false
            try {
                if (treeUri != null) persist(treeUri, newGrants)
                val (folderName, files) = if (treeUri != null) {
                    scanner.folder(treeUri)
                } else {
                    null to scanner.files(selected)
                }
                require(files.isNotEmpty()) { "没有找到支持的音频文件" }

                var artwork: ByteArray? = null
                var artist: String? = null
                var album: String? = null
                val chapters = buildList {
                    for (document in files) {
                        currentCoroutineContext().ensureActive()
                        if (treeUri == null) persist(document.uri, newGrants)
                        val metadata = reader.read(document.uri, readArtwork = artwork == null)
                        artwork = artwork ?: metadata.artwork
                        artist = artist ?: metadata.artist
                        album = album ?: metadata.album
                        val fileTitle = document.name.substringBeforeLast('.')
                        val embedded = if (files.size == 1 && document.name.substringAfterLast('.').lowercase() in chapterFormats) {
                            embeddedChapters(document.uri, metadata.durationMs)
                        } else emptyList()
                        val uri = document.uri.toString()
                        if (embedded.isEmpty()) {
                            add(Chapter(
                                UUID.randomUUID().toString(), bookId, size, metadata.title ?: fileTitle,
                                uri, metadata.durationMs,
                            ))
                        } else {
                            album = album ?: metadata.title ?: fileTitle
                            for (entry in embedded) {
                                add(Chapter(
                                    UUID.randomUUID().toString(), bookId, size, entry.title, uri, entry.durationMs,
                                    entry.clipStartMs, entry.clipEndMs,
                                ))
                            }
                        }
                    }
                }
                val book = Book(
                    id = bookId,
                    title = folderName ?: album ?: if (chapters.size == 1) chapters.first().title
                        else files.first().name.substringBeforeLast('.'),
                    artist = artist,
                    sourceTreeUri = treeUri?.toString(),
                    hasArtwork = artwork != null,
                    durationMs = chapters.sumOf(Chapter::durationMs),
                    chapterCount = chapters.size,
                    importedAtMs = System.currentTimeMillis(),
                )
                artwork?.let { artworkFiles.write(bookId, it) }
                withContext(NonCancellable) {
                    dao.insert(book, chapters)
                    committed = true
                }
                book
            } finally {
                if (!committed) {
                    artworkFiles.file(bookId).delete()
                    newGrants.forEach(::release)
                }
            }
        }
    }

    private fun embeddedChapters(uri: Uri, durationMs: Long): List<EmbeddedChapter> = try {
        resolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
            asset.createInputStream().use { input ->
                val length = asset.declaredLength.takeIf { it >= 0 }
                    ?: (input.channel.size() - asset.startOffset)
                M4bChapterParser.parse(input.channel, asset.startOffset, length, durationMs)
            }
        }.orEmpty()
    } catch (_: IOException) {
        emptyList()
    } catch (_: IllegalArgumentException) {
        emptyList()
    }

    suspend fun deleteBook(bookId: String) = withContext(Dispatchers.IO) {
        libraryWrites.withLock {
            val book = dao.book(bookId) ?: return@withLock
            val grants = book.sourceTreeUri?.let(::listOf) ?: dao.chapters(bookId).map(Chapter::uri)
            withContext(NonCancellable) {
                dao.deleteBook(bookId)
                artworkFiles.file(bookId).delete()
                for (uri in grants.distinct()) {
                    if (!dao.usesGrant(uri)) release(uri.toUri())
                }
            }
        }
    }

    private fun persist(uri: Uri, newGrants: MutableSet<Uri>) {
        if (resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }) return
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        newGrants += uri
    }

    private fun release(uri: Uri) {
        try {
            resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (error: SecurityException) {
            Log.w("AudioImporter", "The document provider already revoked the read grant", error)
        }
    }

    private companion object {
        val chapterFormats = setOf("m4b", "m4a", "mp4")
    }
}
