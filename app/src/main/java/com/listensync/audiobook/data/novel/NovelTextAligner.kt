package com.listensync.audiobook.data.novel

import com.listensync.audiobook.data.asr.TranscriptCue
import kotlin.math.abs
import kotlin.math.roundToLong

data class AlignmentResult(val cues: List<TranscriptCue>, val matchedRatio: Float, val isEstimated: Boolean)

object NovelTextAligner {
    const val LOW_MATCH_RATIO = 0.15f

    fun alignByDurationEstimate(novelText: String, chapterDurationMs: Long): AlignmentResult =
        estimate(NovelSentenceSplitter.split(novelText), chapterDurationMs.coerceAtLeast(0), 0f)

    fun alignWithAsr(
        novelText: String,
        asrCues: List<TranscriptCue>,
        chapterDurationMs: Long,
        checkCancelled: () -> Unit = {},
    ): AlignmentResult {
        val sentences = NovelSentenceSplitter.split(novelText)
        val duration = if (chapterDurationMs > 0) chapterDurationMs else asrCues.maxOfOrNull(TranscriptCue::endMs)?.coerceAtLeast(0) ?: 0
        val novel = normalize(novelText)
        val audio = audioCharacters(asrCues, duration)
        val anchors = if (duration > 0) selectChain(seedCandidates(novel.points, audio.points, checkCancelled), audio.times, checkCancelled) else emptyList()

        var endOfCoverage = 0
        var covered = 0
        for (anchor in anchors) {
            val end = anchor.novelIndex + anchor.length
            covered += (end - maxOf(endOfCoverage, anchor.novelIndex)).coerceAtLeast(0)
            endOfCoverage = maxOf(endOfCoverage, end)
        }
        val timed = anchors.size >= 2 && audio.times[anchors.first().audioIndex] < audio.times[anchors.last().audioIndex]
        val ratio = if (!timed || novel.points.isEmpty()) 0f else (covered.toFloat() / novel.points.size).coerceIn(0f, 1f)
        if (covered < minOf(5, novel.points.size) || ratio < LOW_MATCH_RATIO) {
            return estimate(sentences, duration, ratio)
        }

        val rates = anchors.zipWithNext().mapNotNull { (left, right) ->
            val elapsed = audio.times[right.audioIndex] - audio.times[left.audioIndex]
            val characters = right.novelIndex - left.novelIndex
            (elapsed.toDouble() / characters).takeIf { it in 18.0..1500.0 }
        }.sorted()
        val medianRate = if (rates.isEmpty()) duration.toDouble() / novel.points.size else rates[rates.size / 2]

        var nextAnchor = 0
        fun timeAt(character: Int): Long {
            while (nextAnchor < anchors.size && anchors[nextAnchor].novelIndex < character) nextAnchor++
            val left = anchors.getOrNull(nextAnchor - 1)
            val right = anchors.getOrNull(nextAnchor)
            val value = when {
                left == null && right != null -> audio.times[right.audioIndex] -
                    (right.novelIndex - character) * medianRate
                left != null && right == null -> audio.times[left.audioIndex] +
                    (character - left.novelIndex) * medianRate
                left != null && right != null -> {
                    val fraction = (character - left.novelIndex).toDouble() / (right.novelIndex - left.novelIndex)
                    val leftTime = audio.times[left.audioIndex]
                    leftTime + (audio.times[right.audioIndex] - leftTime) * fraction
                }
                else -> 0.0
            }
            return value.coerceIn(0.0, duration.toDouble()).roundToLong()
        }

        var position = 0L
        val cues = sentences.map { sentence ->
            val start = timeAt(lowerBound(novel.originalOffsets, sentence.start)).coerceAtLeast(position)
            val end = timeAt(lowerBound(novel.originalOffsets, sentence.end)).coerceAtLeast(start)
            position = end
            TranscriptCue(start, end, sentence.text)
        }
        return AlignmentResult(cues, ratio, false)
    }

    private fun estimate(
        sentences: List<NovelSentenceSplitter.Sentence>,
        duration: Long,
        ratio: Float,
    ): AlignmentResult {
        val weights = sentences.map { normalize(it.text).points.size.coerceAtLeast(1) }
        val total = weights.sum().coerceAtLeast(1)
        var read = 0
        var last = 0L
        val cues = sentences.mapIndexed { index, sentence ->
            read += weights[index]
            val end = if (index == sentences.lastIndex) duration else (duration * (read.toDouble() / total)).roundToLong()
            TranscriptCue(last, end, sentence.text).also { last = end }
        }
        return AlignmentResult(cues, ratio, true)
    }

    private data class Normalized(val points: IntArray, val originalOffsets: IntArray)
    private data class AudioCharacters(val points: IntArray, val times: LongArray)

    private fun normalize(text: String): Normalized {
        val points = IntArray(text.length)
        val offsets = IntArray(text.length)
        var index = 0
        var count = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            if (Character.isLetterOrDigit(point)) {
                val digit = Character.digit(point, 10)
                points[count] = when {
                    digit >= 0 -> '0'.code + digit
                    point in 0xff21..0xff3a || point in 0xff41..0xff5a -> Character.toLowerCase(point - 0xfee0)
                    else -> Character.toLowerCase(point)
                }
                offsets[count++] = index
            }
            index += Character.charCount(point)
        }
        return Normalized(points.copyOf(count), offsets.copyOf(count))
    }

    private fun audioCharacters(cues: List<TranscriptCue>, duration: Long): AudioCharacters {
        val capacity = cues.sumOf { it.text.length }
        val points = IntArray(capacity)
        val times = LongArray(capacity)
        var offset = 0
        var last = 0L
        for (cue in cues.sortedBy(TranscriptCue::startMs)) {
            val letters = normalize(cue.text).points
            val start = cue.startMs.coerceIn(0, duration)
            val end = cue.endMs.coerceIn(start, duration)
            for (index in letters.indices) {
                val time = start + ((end - start) * (index.toDouble() / letters.size)).roundToLong()
                points[offset] = letters[index]
                last = time.coerceAtLeast(last)
                times[offset++] = last
            }
        }
        return AudioCharacters(points.copyOf(offset), times.copyOf(offset))
    }

    private data class Anchor(val novelIndex: Int, val audioIndex: Int, val length: Int)

    private class Occurrences {
        var novelCount = 0
        var audioCount = 0
        var positions: IntArray? = null

        fun addAudio(position: Int) {
            if (audioCount >= MAX_OCCURRENCES) {
                if (audioCount == MAX_OCCURRENCES) audioCount++
                positions = null
                return
            }
            val buffer = positions ?: IntArray(MAX_OCCURRENCES).also { positions = it }
            buffer[audioCount++] = position
        }
    }

    private fun seedCandidates(novel: IntArray, audio: IntArray, checkCancelled: () -> Unit): List<Anchor> {
        if (novel.size < 2 || audio.size < 2) return emptyList()
        val seeds = HashMap<Long, Occurrences>()
        for (length in 2..3) {
            for (index in 0..novel.size - length) {
                if (index % 2048 == 0) checkCancelled()
                val hits = seeds.getOrPut(gram(novel, index, length), ::Occurrences)
                if (hits.novelCount <= MAX_OCCURRENCES) hits.novelCount++
            }
            for (index in 0..audio.size - length) {
                if (index % 2048 == 0) checkCancelled()
                val hits = seeds[gram(audio, index, length)] ?: continue
                if (hits.novelCount <= MAX_OCCURRENCES) hits.addAudio(index)
            }
        }
        val stride = (novel.size / 20_000).coerceAtLeast(1)
        return buildList {
            for (index in 0 until novel.lastIndex step stride) {
                val tri = if (index + 2 < novel.size) seeds[gram(novel, index, 3)] else null
                val hits = if (tri?.positions != null) tri else seeds[gram(novel, index, 2)]
                val positions = hits?.positions ?: continue
                val size = if (hits === tri) 3 else 2
                for (i in 0 until hits.audioCount) {
                    val offset = positions[i]
                    var run = size
                    while (run < 14 && index + run < novel.size && offset + run < audio.size &&
                        novel[index + run] == audio[offset + run]
                    ) run++
                    add(Anchor(index, offset, run))
                }
            }
        }
    }

    private fun gram(array: IntArray, index: Int, size: Int): Long {
        val first = array[index].toLong()
        val second = array[index + 1].toLong()
        return if (size == 2) Long.MIN_VALUE or (first shl 21) or second
        else (first shl 42) or (second shl 21) or array[index + 2].toLong()
    }

    private fun selectChain(candidates: List<Anchor>, times: LongArray, checkCancelled: () -> Unit): List<Anchor> {
        if (candidates.isEmpty()) return emptyList()
        val score = DoubleArray(candidates.size)
        val previous = IntArray(candidates.size) { -1 }
        // A prefix tree supplies distant predecessors. Nearby alternatives survive a bad long-range match.
        val prefixBest = IntArray(times.size + 1) { -1 }
        var best = 0
        var begin = 0
        while (begin < candidates.size) {
            var end = begin + 1
            while (end < candidates.size && candidates[end].novelIndex == candidates[begin].novelIndex) end++
            for (index in begin until end) {
                if (index % 1024 == 0) checkCancelled()
                val current = candidates[index]
                score[index] = minOf(current.length, 8) * if (current.length == 2) .65 else 1.0

                fun tryPredecessor(predecessor: Int) {
                    if (predecessor < 0) return
                    val prior = candidates[predecessor]
                    val novelDelta = current.novelIndex - prior.novelIndex
                    val audioDelta = current.audioIndex - prior.audioIndex
                    if (audioDelta <= 0) return
                    val elapsed = times[current.audioIndex] - times[prior.audioIndex]
                    // Nearby gaps tolerate a few edits. Larger gaps must still follow a plausible speech rate.
                    if (novelDelta > 8 + elapsed * .036) return
                    val drift = abs(novelDelta - audioDelta)
                    if (drift > 12 + maxOf(novelDelta, audioDelta) * .8) return
                    val newlyCovered = (current.novelIndex + current.length - (prior.novelIndex + prior.length))
                        .coerceIn(0, minOf(current.length, 8))
                    val gain = newlyCovered * if (current.length == 2) .65 else 1.0
                    val connected = score[predecessor] + gain + .12 - minOf(5.0, drift * .12)
                    if (connected > score[index]) {
                        score[index] = connected
                        previous[index] = predecessor
                    }
                }

                for (near in maxOf(0, begin - 72) until begin) tryPredecessor(near)
                var node = current.audioIndex
                while (node > 0) {
                    tryPredecessor(prefixBest[node])
                    node -= node and -node
                }
                if (score[index] > score[best]) best = index
            }
            for (index in begin until end) {
                var node = candidates[index].audioIndex + 1
                while (node < prefixBest.size) {
                    val other = prefixBest[node]
                    if (other < 0 || score[index] > score[other]) prefixBest[node] = index
                    node += node and -node
                }
            }
            begin = end
        }
        val chain = mutableListOf<Anchor>()
        while (best >= 0) {
            chain += candidates[best]
            best = previous[best]
        }
        return chain.asReversed()
    }

    private fun lowerBound(values: IntArray, target: Int): Int {
        var low = 0
        var high = values.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (values[mid] < target) low = mid + 1 else high = mid
        }
        return low
    }

    private const val MAX_OCCURRENCES = 4
}
