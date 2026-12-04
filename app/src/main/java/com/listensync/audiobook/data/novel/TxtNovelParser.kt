package com.listensync.audiobook.data.novel

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

object TxtNovelParser {
    private val heading = Regex(
        """^(?:第[ \t]*[零〇一二三四五六七八九十百千万两0-9０-９]+[ \t]*[章节回卷集部篇话]|Chapter[ \t]+[0-9]+\b|序章|序言|前言|楔子|引子|尾声|后记|终章|番外|Prologue\b|Epilogue\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val excessLines = Regex("\n{3,}")

    fun parse(input: InputStream, fallbackTitle: String, checkCancelled: () -> Unit = {}): ParsedNovel {
        val bytes = input.readBounded(16 * 1024 * 1024, checkCancelled)
        val text = decode(bytes).replace("\r\n", "\n").replace('\r', '\n')
        require(text.length <= MAX_NOVEL_CHARS) { "小说正文超过导入大小上限" }
        val chapters = mutableListOf<ParsedNovelChapter>()
        var currentTitle = fallbackTitle
        val body = StringBuilder()

        fun flush() {
            val normalized = excessLines.replace(body.toString().trim('\n'), "\n\n")
            appendChapter(chapters, currentTitle, normalized)
            body.clear()
        }

        for ((index, line) in text.lineSequence().withIndex()) {
            if (index % 256 == 0) checkCancelled()
            val candidate = line.trim()
            if (isHeading(candidate)) {
                flush()
                currentTitle = candidate
            } else {
                if (body.isNotEmpty()) body.append('\n')
                body.append(line)
            }
        }
        flush()
        if (chapters.isEmpty()) throw IOException("小说文件没有可导入的正文")
        return ParsedNovel(fallbackTitle, chapters)
    }

    private fun isHeading(line: String): Boolean {
        if (line.length > 64 || line.endsWith('。') || line.endsWith('，')) return false
        val prefix = heading.find(line) ?: return false
        // Generic headings such as “前言” can also occur at the start of ordinary prose.
        if (prefix.value.first() != '第' && !prefix.value.startsWith("Chapter", ignoreCase = true)) {
            val trailing = line.substring(prefix.value.length)
            if (trailing.isNotEmpty() && trailing.first() !in " \t：:·—-（(【[0123456789一二三四五六七八九十") return false
        }
        return true
    }

    private fun decode(bytes: ByteArray): String = when {
        bytes.startsWith(0xef, 0xbb, 0xbf) -> strict(bytes, Charsets.UTF_8, 3)
        bytes.startsWith(0xff, 0xfe) -> strict(bytes, Charsets.UTF_16LE, 2)
        bytes.startsWith(0xfe, 0xff) -> strict(bytes, Charsets.UTF_16BE, 2)
        else -> try {
            strict(bytes, Charsets.UTF_8)
        } catch (_: CharacterCodingException) {
            strict(bytes, Charset.forName("GB18030"))
        }
    }

    private fun strict(bytes: ByteArray, charset: Charset, offset: Int = 0): String =
        charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()

    private fun ByteArray.startsWith(vararg values: Int): Boolean =
        size >= values.size && values.indices.all { (this[it].toInt() and 255) == values[it] }
}
