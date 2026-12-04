package com.listensync.audiobook.data.novel

import com.listensync.audiobook.data.db.Chapter
import com.listensync.audiobook.data.db.NovelChapterSummary
import kotlin.math.abs

data class NovelChapterCandidate(
    val id: String,
    val ordinal: Int,
    val title: String,
    val content: String,
)

data class VoiceMatchCandidate(
    val novelId: String,
    val ordinal: Int,
    val title: String,
    val score: Float,
)

/** One task's compact, normalized prefixes. Full chapter bodies are never retained. */
class NovelVoiceIndex internal constructor(internal val chapters: List<NovelVoiceFeatures>)

internal data class NovelVoiceFeatures(
    val id: String,
    val ordinal: Int,
    val title: String,
    val normalized: String,
)

object VoiceChapterMatcher {
    const val MIN_ASR_CHARS = 6
    const val MIN_CONFIDENCE = 0.12f
    internal const val MAX_NOVEL_SCAN_CHARS = 5_000
    private const val MAX_OCCURRENCES = 8
    private const val TOP_ROUGH_CANDIDATES = 8
    private val frontMatterTitle = Regex(
        """^(?:封面|版权|版权信息|内容简介|作品简介|内容提要|简介|作者简介|编者按|目录|扉页|出版说明|作品相关|文案|致谢|推荐序|自序|导读|cover|copyright|contents|toc|preface|foreword|blurb|synopsis|about\s+the\s+author)(?:[\s:：·—\-（(\[【]|$)""",
        RegexOption.IGNORE_CASE,
    )

    fun scoreChapter(
        asrNormalized: IntArray,
        asrGrams: Set<Long>,
        novelText: String,
    ): Float {
        if (asrNormalized.size < MIN_ASR_CHARS || asrGrams.isEmpty()) return 0f
        val novelNorm = normalize(novelText.take(MAX_NOVEL_SCAN_CHARS))
        if (novelNorm.size < 2) return 0f
        if (roughOverlap(novelNorm, asrGrams, asrNormalized.size) <= 0f) return 0f
        return chainScore(asrNormalized, buildAsrSeedIndex(asrNormalized), novelNorm)
    }

    suspend fun buildIndex(
        pageSize: Int = 40,
        loadPage: suspend (offset: Int, limit: Int) -> List<NovelChapterCandidate>,
        checkCancelled: () -> Unit = {},
    ): NovelVoiceIndex {
        require(pageSize > 0)
        val features = buildList {
            var offset = 0
            while (true) {
                checkCancelled()
                val page = loadPage(offset, pageSize)
                for (chapter in page) {
                    checkCancelled()
                    val text = chapter.title + '\n' + chapter.content.take(MAX_NOVEL_SCAN_CHARS)
                    val points = normalize(text)
                    if (points.size >= 2) {
                        add(NovelVoiceFeatures(chapter.id, chapter.ordinal, chapter.title, String(points, 0, points.size)))
                    }
                }
                if (page.size < pageSize) break
                offset += page.size
            }
        }
        return NovelVoiceIndex(features)
    }

    suspend fun matchInBatches(
        asrText: String,
        pageSize: Int = 40,
        loadPage: suspend (offset: Int, limit: Int) -> List<NovelChapterCandidate>,
        preferredOrdinal: Int? = null,
        checkCancelled: () -> Unit = {},
    ): VoiceMatchCandidate? {
        val asrNorm = normalize(asrText)
        if (asrNorm.size < MIN_ASR_CHARS) return null
        return match(asrNorm, buildIndex(pageSize, loadPage, checkCancelled), preferredOrdinal, checkCancelled)
    }

    fun match(
        asrText: String,
        index: NovelVoiceIndex,
        preferredOrdinal: Int? = null,
        checkCancelled: () -> Unit = {},
    ): VoiceMatchCandidate? = match(normalize(asrText), index, preferredOrdinal, checkCancelled)

    private fun match(
        asrNorm: IntArray,
        index: NovelVoiceIndex,
        preferredOrdinal: Int?,
        checkCancelled: () -> Unit,
    ): VoiceMatchCandidate? {
        if (asrNorm.size < MIN_ASR_CHARS) return null
        val asrGrams = collectGrams(asrNorm)
        val matched = HashSet<Long>()
        val topCandidates = ArrayList<RoughHit>(TOP_ROUGH_CANDIDATES)
        val order = compareByDescending<RoughHit> { it.rough }
            .thenBy { preferredOrdinal?.let { target -> abs(it.chapter.ordinal.toLong() - target) } ?: 0L }
        for (chapter in index.chapters) {
            checkCancelled()
            matched.clear()
            val rough = roughOverlap(chapter.normalized, asrGrams, asrNorm.size, matched)
            if (rough <= 0f) continue
            val hit = RoughHit(chapter, rough)
            val insertion = topCandidates.indexOfFirst { order.compare(hit, it) < 0 }
            if (insertion >= 0) topCandidates.add(insertion, hit)
            else if (topCandidates.size < TOP_ROUGH_CANDIDATES) topCandidates.add(hit)
            if (topCandidates.size > TOP_ROUGH_CANDIDATES) topCandidates.removeAt(topCandidates.lastIndex)
        }

        val asrIndex = buildAsrSeedIndex(asrNorm)
        val fineResults = topCandidates.map { hit ->
            checkCancelled()
            val points = hit.chapter.normalized.codePoints().toArray()
            val score = chainScore(asrNorm, asrIndex, points)
            VoiceMatchCandidate(hit.chapter.id, hit.chapter.ordinal, hit.chapter.title, score)
        }
        val bestScore = fineResults.maxOfOrNull(VoiceMatchCandidate::score) ?: return null
        if (bestScore < MIN_CONFIDENCE) return null

        return fineResults
            .filter { it.score >= bestScore - 0.02f }
            .minWithOrNull(
                compareBy<VoiceMatchCandidate> {
                    preferredOrdinal?.let { target -> abs(it.ordinal.toLong() - target) } ?: 0L
                }.thenByDescending(VoiceMatchCandidate::score),
            )
    }

    fun buildAnchorShiftMappings(
        audio: List<Chapter>,
        novelSummaries: List<NovelChapterSummary>,
        anchorMatches: Map<Int, Int>,
    ): Map<String, String> {
        val audioOrder = audio.sortedBy(Chapter::ordinal)
        val novelOrder = novelSummaries.sortedBy(NovelChapterSummary::ordinal)
        if (audioOrder.isEmpty() || novelOrder.isEmpty() || anchorMatches.isEmpty()) return emptyMap()

        val valid = anchorMatches.entries
            .filter { (aIdx, nIdx) -> aIdx in audioOrder.indices && nIdx in novelOrder.indices }
            .sortedBy { it.key }
        if (valid.isEmpty()) return emptyMap()

        // Keep the strongest monotonic anchor sequence (audioIndex increasing -> novelIndex strictly increasing).
        val monotonic = selectMonotonicAnchors(valid)
        val mapped = mutableMapOf<Int, Int>() // novelIndex -> audioIndex
        val usedAudio = mutableSetOf<Int>()

        fun link(novelIdx: Int, audioIdx: Int) {
            if (novelIdx in novelOrder.indices && audioIdx in audioOrder.indices &&
                novelIdx !in mapped && usedAudio.add(audioIdx)
            ) {
                mapped[novelIdx] = audioIdx
            }
        }

        for ((aIdx, nIdx) in monotonic) {
            link(nIdx, aIdx)
        }

        // Fill backward before the first monotonic anchor (skipping front matter like cover/TOC).
        val first = monotonic.first()
        for (offset in 1..first.first) {
            val a = first.first - offset
            val n = first.second - offset
            if (a < 0 || n < 0) break
            if (frontMatterTitle.containsMatchIn(novelOrder[n].title.trim())) break
            link(n, a)
        }

        // Fill between consecutive monotonic anchors.
        for (pair in monotonic.zipWithNext()) {
            val (aLeft, nLeft) = pair.first
            val (aRight, nRight) = pair.second
            val aGap = aRight - aLeft
            val nGap = nRight - nLeft
            val fillCount = minOf(aGap, nGap) - 1
            for (d in 1..fillCount) {
                link(nLeft + d, aLeft + d)
            }
        }

        // Fill forward after the last monotonic anchor.
        val last = monotonic.last()
        for (offset in 1 until (audioOrder.size - last.first)) {
            val a = last.first + offset
            val n = last.second + offset
            if (n >= novelOrder.size) break
            link(n, a)
        }

        return mapped.mapKeys { novelOrder[it.key].id }.mapValues { audioOrder[it.value].id }
    }

    private fun selectMonotonicAnchors(sortedByAudio: List<Map.Entry<Int, Int>>): List<Pair<Int, Int>> {
        val pairs = sortedByAudio.map { it.key to it.value }
        val dp = IntArray(pairs.size) { 1 }
        val prev = IntArray(pairs.size) { -1 }
        var bestIdx = 0
        for (i in pairs.indices) {
            for (j in 0 until i) {
                if (pairs[j].second < pairs[i].second && dp[j] + 1 > dp[i]) {
                    dp[i] = dp[j] + 1
                    prev[i] = j
                }
            }
            if (dp[i] > dp[bestIdx]) bestIdx = i
        }
        val chain = mutableListOf<Pair<Int, Int>>()
        var cur = bestIdx
        while (cur >= 0) {
            chain += pairs[cur]
            cur = prev[cur]
        }
        return chain.asReversed()
    }

    private data class RoughHit(
        val chapter: NovelVoiceFeatures,
        val rough: Float,
    )

    private class AsrPositions {
        var count = 0
        val positions = IntArray(MAX_OCCURRENCES)
        fun add(pos: Int) {
            if (count < MAX_OCCURRENCES) positions[count++] = pos
        }
    }

    private fun collectGrams(norm: IntArray): Set<Long> {
        val grams = HashSet<Long>(norm.size * 2)
        for (i in 0 until norm.size - 1) {
            grams += gram2(norm, i)
            if (i + 2 < norm.size) grams += gram3(norm, i)
        }
        return grams
    }

    private fun buildAsrSeedIndex(asrNorm: IntArray): HashMap<Long, AsrPositions> {
        val map = HashMap<Long, AsrPositions>(asrNorm.size * 2)
        for (i in 0 until asrNorm.size - 1) {
            map.getOrPut(gram2(asrNorm, i), ::AsrPositions).add(i)
            if (i + 2 < asrNorm.size) {
                map.getOrPut(gram3(asrNorm, i), ::AsrPositions).add(i)
            }
        }
        return map
    }

    private fun roughOverlap(novelNorm: IntArray, asrGrams: Set<Long>, asrLength: Int): Float {
        var hits = 0
        val matched = HashSet<Long>()
        for (i in 0 until novelNorm.size - 1) {
            val g2 = gram2(novelNorm, i)
            if (g2 in asrGrams && matched.add(g2)) hits += 1
            if (i + 2 < novelNorm.size) {
                val g3 = gram3(novelNorm, i)
                if (g3 in asrGrams && matched.add(g3)) hits += 2
            }
        }
        if (hits == 0) return 0f
        return (hits.toFloat() / asrLength).coerceIn(0f, 1f)
    }

    private fun roughOverlap(
        normalized: String,
        asrGrams: Set<Long>,
        asrLength: Int,
        matched: MutableSet<Long>,
    ): Float {
        var hits = 0
        var first = normalized.codePointAt(0)
        var offset = Character.charCount(first)
        var second = normalized.codePointAt(offset)
        offset += Character.charCount(second)
        while (true) {
            val pair = Long.MIN_VALUE or (first.toLong() shl 21) or second.toLong()
            if (pair in asrGrams && matched.add(pair)) hits++
            if (offset == normalized.length || hits >= asrLength) break
            val third = normalized.codePointAt(offset)
            val triple = (first.toLong() shl 42) or (second.toLong() shl 21) or third.toLong()
            if (triple in asrGrams && matched.add(triple)) hits += 2
            if (hits >= asrLength) break
            first = second
            second = third
            offset += Character.charCount(third)
        }
        return (hits.toFloat() / asrLength).coerceAtMost(1f)
    }

    private data class Seed(val novelIdx: Int, val asrIdx: Int, val len: Int)

    private fun chainScore(
        asrNorm: IntArray,
        asrIndex: HashMap<Long, AsrPositions>,
        novelNorm: IntArray,
    ): Float {
        val seeds = ArrayList<Seed>()
        for (nIdx in 0 until novelNorm.size - 1) {
            val tri = if (nIdx + 2 < novelNorm.size) asrIndex[gram3(novelNorm, nIdx)] else null
            val hit = tri ?: asrIndex[gram2(novelNorm, nIdx)] ?: continue
            val baseLen = if (tri != null) 3 else 2
            for (k in 0 until hit.count) {
                val aIdx = hit.positions[k]
                var run = baseLen
                while (run < 16 && nIdx + run < novelNorm.size && aIdx + run < asrNorm.size &&
                    novelNorm[nIdx + run] == asrNorm[aIdx + run]
                ) {
                    run++
                }
                seeds += Seed(nIdx, aIdx, run)
            }
        }
        if (seeds.isEmpty()) return 0f

        val scores = DoubleArray(seeds.size)
        val prefixBest = IntArray(asrNorm.size + 1) { -1 }
        var best = 0.0
        var begin = 0
        while (begin < seeds.size) {
            var end = begin + 1
            while (end < seeds.size && seeds[end].novelIdx == seeds[begin].novelIdx) end++
            for (i in begin until end) {
                val cur = seeds[i]
                val base = minOf(cur.len, 10) * if (cur.len == 2) 0.65 else 1.0
                var bestScore = base

                fun tryPrev(prevIdx: Int) {
                    if (prevIdx < 0) return
                    val prev = seeds[prevIdx]
                    val novelDelta = cur.novelIdx - prev.novelIdx
                    val asrDelta = cur.asrIdx - prev.asrIdx
                    if (novelDelta <= 0 || asrDelta <= 0) return
                    if (novelDelta > 16 + asrDelta * 3) return
                    val drift = abs(novelDelta - asrDelta)
                    if (drift > 18 + maxOf(novelDelta, asrDelta) * 0.9) return
                    val gain = (cur.asrIdx + cur.len - (prev.asrIdx + prev.len))
                        .coerceIn(0, minOf(cur.len, 10)) * if (cur.len == 2) 0.65 else 1.0
                    val candidate = scores[prevIdx] + gain - minOf(4.0, drift * 0.08)
                    if (candidate > bestScore) bestScore = candidate
                }

                for (near in maxOf(0, begin - 48) until begin) tryPrev(near)
                var node = cur.asrIdx
                while (node > 0) {
                    tryPrev(prefixBest[node])
                    node -= node and -node
                }
                scores[i] = bestScore
                if (bestScore > best) best = bestScore
            }
            for (i in begin until end) {
                var node = seeds[i].asrIdx + 1
                while (node < prefixBest.size) {
                    val other = prefixBest[node]
                    if (other < 0 || scores[i] > scores[other]) prefixBest[node] = i
                    node += node and -node
                }
            }
            begin = end
        }
        return (best / asrNorm.size.coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
    }

    internal fun normalize(text: String): IntArray {
        val points = IntArray(text.length)
        var index = 0
        var count = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            if (Character.isLetterOrDigit(point)) {
                val digit = Character.digit(point, 10)
                points[count++] = when {
                    digit >= 0 -> '0'.code + digit
                    point in 0xff21..0xff3a || point in 0xff41..0xff5a -> Character.toLowerCase(point - 0xfee0)
                    else -> Character.toLowerCase(point)
                }
            }
            index += Character.charCount(point)
        }
        return points.copyOf(count)
    }

    private fun gram2(array: IntArray, index: Int): Long =
        Long.MIN_VALUE or (array[index].toLong() shl 21) or array[index + 1].toLong()

    private fun gram3(array: IntArray, index: Int): Long =
        (array[index].toLong() shl 42) or (array[index + 1].toLong() shl 21) or array[index + 2].toLong()
}
