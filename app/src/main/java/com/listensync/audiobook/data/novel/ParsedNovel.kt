package com.listensync.audiobook.data.novel

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

data class ParsedNovel(val title: String, val chapters: List<ParsedNovelChapter>)
data class ParsedNovelChapter(val title: String, val content: String)

internal const val MAX_CHAPTER_CHARS = 120_000
internal const val MAX_NOVEL_CHARS = 12_000_000

internal fun InputStream.readBounded(limit: Int, onRead: () -> Unit = {}): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(32 * 1024)
    while (true) {
        onRead()
        val count = read(buffer)
        if (count < 0) break
        if (count > limit - output.size()) throw IOException("小说文件超过导入大小上限")
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

internal fun appendChapter(chapters: MutableList<ParsedNovelChapter>, title: String, content: String) {
    if (content.isBlank()) return
    if (content.length <= MAX_CHAPTER_CHARS) {
        chapters += ParsedNovelChapter(title, content)
        return
    }
    var offset = 0
    var part = 1
    while (offset < content.length) {
        val limit = minOf(offset + MAX_CHAPTER_CHARS, content.length)
        val end = if (limit == content.length) limit else {
            val line = content.lastIndexOf('\n', limit - 1)
            val lastCharacter = if (Character.isHighSurrogate(content[limit - 1])) limit - 1 else limit
            if (line >= offset + MAX_CHAPTER_CHARS / 2) line + 1 else lastCharacter
        }
        chapters += ParsedNovelChapter("$title（$part）", content.substring(offset, end))
        offset = end
        part++
    }
}
