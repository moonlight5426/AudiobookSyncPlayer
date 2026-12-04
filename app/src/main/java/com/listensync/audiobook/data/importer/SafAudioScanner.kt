package com.listensync.audiobook.data.importer

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class AudioDocument(val uri: Uri, val name: String, val relativePath: String = name)

internal class SafAudioScanner(private val resolver: ContentResolver) {
    suspend fun folder(treeUri: Uri): Pair<String?, List<AudioDocument>> {
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
        val pending = ArrayDeque<Pair<String, String>>().apply { add(rootId to "") }
        val visited = mutableSetOf(rootId)
        val files = mutableListOf<AudioDocument>()

        while (pending.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (directory, path) = pending.removeFirst()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, directory)
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
            val cursor = resolver.query(children, columns, null, null, null)
                ?: throw IOException("无法读取所选文件夹")
            cursor.use {
                while (it.moveToNext()) {
                    val id = it.getString(0) ?: continue
                    val name = it.getString(1)?.takeIf(String::isNotBlank) ?: continue
                    val relativePath = path + name
                    if (it.getString(2) == Document.MIME_TYPE_DIR) {
                        if (visited.add(id)) pending.add(id to "$relativePath/")
                    } else if (supports(name) && visited.add(id)) {
                        files += AudioDocument(
                            DocumentsContract.buildDocumentUriUsingTree(treeUri, id), name, relativePath,
                        )
                    }
                }
            }
        }

        return displayName(rootUri) to sorted(files)
    }

    fun files(uris: List<Uri>): List<AudioDocument> = sorted(uris.distinct().mapNotNull { uri ->
        val name = displayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: return@mapNotNull null
        if (supports(name)) AudioDocument(uri, name) else null
    })

    private fun displayName(uri: Uri): String? =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0)?.takeIf(String::isNotBlank) else null
        }

    private fun sorted(files: List<AudioDocument>) = files.sortedWith(
        compareBy(NaturalChapterOrder, AudioDocument::relativePath).thenBy { it.uri.toString() },
    )

    private fun supports(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in extensions

    private companion object {
        val extensions = setOf("mp3", "m4a", "m4b", "mp4", "flac", "ogg", "wav")
    }
}
