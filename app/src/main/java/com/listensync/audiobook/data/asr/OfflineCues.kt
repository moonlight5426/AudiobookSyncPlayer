package com.listensync.audiobook.data.asr

import kotlin.math.roundToLong

internal object OfflineCues {
    private val punctuation = "。！？；…!?;"

    fun fromText(
        text: String,
        tokens: Array<String>,
        timestamps: FloatArray,
        chunkStartMs: Long,
        chunkEndMs: Long,
    ): List<TranscriptCue> {
        val phrases = split(text.trim())
        if (phrases.isEmpty()) return emptyList()
        val duration = chunkEndMs - chunkStartMs
        val usable = tokens.size == timestamps.size && timestamps.isNotEmpty() &&
            timestamps.all { it.isFinite() && it >= 0 } &&
            (1 until timestamps.size).all { timestamps[it] >= timestamps[it - 1] }

        val anchors = if (usable) tokens.indices.mapNotNull { index ->
            val token = tokens[index]
            val count = if (token.startsWith("<|")) 0 else token.count(Char::isLetterOrDigit)
            if (count > 0) count to (timestamps[index] * 1000.0).roundToLong().coerceIn(0, duration) else null
        } else emptyList()
        val total = phrases.sumOf { it.weight() }
        val anchorWeight = anchors.sumOf { it.first }

        fun boundary(weight: Int): Long {
            if (anchors.isEmpty()) return duration * weight / total
            if (weight >= total) return (anchors.last().second + 500).coerceAtMost(duration)
            val at = weight * anchorWeight.toLong() / total
            var seen = 0
            for ((length, time) in anchors) {
                seen += length
                if (seen > at) return time
            }
            return anchors.last().second
        }

        var offset = 0
        return phrases.map { phrase ->
            val start = boundary(offset)
            offset += phrase.weight()
            val end = boundary(offset)
            TranscriptCue(chunkStartMs + start, chunkStartMs + maxOf(start, end), phrase)
        }
    }

    private fun String.weight() = count(Char::isLetterOrDigit).coerceAtLeast(1)

    private fun split(text: String): List<String> = buildList {
        var start = 0
        for (index in text.indices) {
            val character = text[index]
            val length = index - start + 1
            val decimalPoint = character == '.' && text.getOrNull(index - 1)?.isDigit() == true &&
                text.getOrNull(index + 1)?.isDigit() == true
            val endOfSentence = (character in punctuation || character == '.') && !decimalPoint &&
                (text.getOrNull(index + 1)?.let { it in punctuation || it == '.' } != true)
            if (endOfSentence || (length >= 36 && (character.isWhitespace() || character in "，、,")) ||
                (length >= 56 && !Character.isHighSurrogate(character))
            ) {
                text.substring(start, index + 1).trim().takeIf(String::isNotEmpty)?.let { add(it) }
                start = index + 1
            }
        }
        text.substring(start).trim().takeIf(String::isNotEmpty)?.let { add(it) }
    }
}
