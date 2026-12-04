package com.listensync.audiobook.data.novel

object NovelSentenceSplitter {
    data class Sentence(val start: Int, val end: Int, val text: String)

    private const val SENTENCE_END = "。！？!?…．"
    private const val SECONDARY = "，、；,;：:"
    private const val CLOSING = "”’）】」』》〉\"')]}»"

    fun split(text: String): List<Sentence> = buildList {
        var start = 0
        var index = 0
        var lastSoft = -1
        var hasText = false
        while (index < text.length) {
            val char = text[index]
            if (!char.isWhitespace()) hasText = true
            val length = index - start + 1
            if (char in SECONDARY && length >= 26) lastSoft = index + 1
            val decimal = char == '.' && text.getOrNull(index - 1)?.isDigit() == true &&
                text.getOrNull(index + 1)?.isDigit() == true
            val sentenceEnd = char in SENTENCE_END || (char == '.' && !decimal)
            val end = when {
                sentenceEnd -> {
                    var next = index + 1
                    while (next < text.length && (text[next] in SENTENCE_END || text[next] in CLOSING || text[next] == '.')) next++
                    while (next < text.length && text[next].isWhitespace()) next++
                    next
                }
                char == '\n' -> {
                    var next = index + 1
                    while (next < text.length && text[next].isWhitespace()) next++
                    next
                }
                length >= 58 && !Character.isHighSurrogate(char) -> if (lastSoft > start) lastSoft else index + 1
                else -> -1
            }
            if (end > start && hasText) {
                add(Sentence(start, end, text.substring(start, end)))
                start = end
                index = end
                lastSoft = -1
                hasText = false
            } else {
                index++
            }
        }
        if (start < text.length) {
            if (isNotEmpty() && text.substring(start).isBlank()) {
                val previous = removeAt(lastIndex)
                add(Sentence(previous.start, text.length, text.substring(previous.start)))
            } else {
                add(Sentence(start, text.length, text.substring(start)))
            }
        }
    }
}
