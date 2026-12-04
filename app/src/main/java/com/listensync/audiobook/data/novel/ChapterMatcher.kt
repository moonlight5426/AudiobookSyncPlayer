package com.listensync.audiobook.data.novel

import com.listensync.audiobook.data.db.Chapter
import com.listensync.audiobook.data.db.NovelChapterSummary
import kotlin.math.abs

object ChapterMatcher {
    private const val DIGITS = "零〇一二三四五六七八九十百千万两0-9０-９"
    private val chapterUnits = setOf("章", "节", "回", "话", "集", "讲", "期")
    private val volumeUnits = setOf("卷", "部", "篇")

    private val chineseHeading = Regex("第\\s*([$DIGITS]+)\\s*([章节回卷集部篇话讲期])")
    private val bareChineseHeading = Regex("(?:^|[\\s_\\-—·:：(\\[【])([$DIGITS]+)\\s*([章节回话集讲期])")
    private val englishHeading = Regex("""\b(?:chapter|ch\.?|episode|ep\.?|part|track)\s*([0-9０-９]+)\b""", RegexOption.IGNORE_CASE)
    private val numberedPrefix = Regex("""^\s*([0-9０-９]+)(?:[\s.:：_、—-]+|$)""")
    private val chineseNumberedPrefix = Regex("""^\s*([零〇一二三四五六七八九十百千万两]+)(?:[\s.:：、—-]+)""")
    private val trailingNumber = Regex("""(?:^|[\s_\-—·.])([0-9０-９]{1,4})(?=$|[\s_\-—·.])""")
    private val extension = Regex("""\.(mp3|m4a|m4b|flac|ogg|wav|x?html?|txt)$""", RegexOption.IGNORE_CASE)
    private val special = Regex("""^(?:序章|序言|前言|楔子|引子|尾声|后记|终章|番外|prologue|epilogue)(?:[\s:：·—\-（(\[【]|$)""", RegexOption.IGNORE_CASE)
    private val frontMatter = Regex(
        """^(?:封面|版权|版权信息|内容简介|作品简介|内容提要|简介|作者简介|编者按|目录|扉页|出版说明|作品相关|文案|致谢|推荐序|自序|导读|cover|copyright|contents|toc|preface|foreword|blurb|synopsis|about\s+the\s+author)(?:[\s:：·—\-（(\[【]|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val chineseDigits = mapOf(
        '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
    )
    private val smallUnits = mapOf('十' to 10, '百' to 100, '千' to 1000)

    fun chapterNumber(title: String, bookTitle: String? = null): Int? {
        val plain = extension.replace(title.trim(), "")
        val stripped = stripBookTitle(plain, bookTitle)
        return extractNumber(stripped)?.first ?: extractNumber(plain)?.first
    }

    fun parseNumber(number: String): Int? {
        val text = number.trim()
        if (text.isEmpty() || text.length > 18) return null
        var total = 0L
        var section = 0L
        var pending: Long? = null
        for (character in text) {
            val digit = character.digitToIntOrNull() ?: chineseDigits[character]
            when {
                digit != null -> pending = (pending ?: 0L) * 10 + digit
                character == '万' -> {
                    total += (section + (pending ?: 0L)).coerceAtLeast(1) * 10_000
                    section = 0
                    pending = null
                }
                character in smallUnits -> {
                    section += (pending ?: 1L) * smallUnits.getValue(character)
                    pending = null
                }
                else -> return null
            }
            if (total + section + (pending ?: 0L) > Int.MAX_VALUE) return null
        }
        return (total + section + (pending ?: 0L)).toInt()
    }

    fun match(
        audio: List<Chapter>,
        novel: List<NovelChapterSummary>,
        bookTitle: String? = null,
    ): Map<String, String> {
        val audioOrder = audio.sortedBy(Chapter::ordinal)
        val novelOrder = novel.sortedBy(NovelChapterSummary::ordinal)
        if (audioOrder.isEmpty() || novelOrder.isEmpty()) return emptyMap()

        val normalizedBook = bookTitle?.let(::normalize).orEmpty()
        val audioNames = audioOrder.map { describe(it.title, bookTitle, isFirstNovelIntro = false) }
        val novelHasHeadings = novelOrder.drop(1).any { extractNumber(extension.replace(it.title.trim(), "")) != null }
        val novelNames = novelOrder.mapIndexed { idx, chapter ->
            val introMatchesBook = idx == 0 && novelOrder.size > 1 && normalizedBook.isNotEmpty() &&
                normalize(chapter.title) == normalizedBook && novelHasHeadings
            describe(chapter.title, bookTitle, isFirstNovelIntro = introMatchesBook)
        }

        val mapped = mutableMapOf<Int, Int>() // novelIndex -> audioIndex
        val usedAudio = mutableSetOf<Int>()

        fun link(novelIndex: Int, audioIndex: Int) {
            if (novelIndex !in mapped && usedAudio.add(audioIndex)) mapped[novelIndex] = audioIndex
        }

        // 1. Match by normalized chapter number (with disambiguation for repeated numbers).
        val audioByNumber = audioNames.indices.filter { audioNames[it].number != null }
            .groupBy { audioNames[it].number!! }
        val novelByNumber = novelNames.indices.filter { novelNames[it].number != null }
            .groupBy { novelNames[it].number!! }
        val novelHasRepeatedNumbers = novelByNumber.values.any { it.size > 1 }
        for ((number, novelIndices) in novelByNumber) {
            val audioIndices = audioByNumber[number] ?: continue
            if (novelIndices.size == 1 && audioIndices.size == 1) {
                val n = novelIndices.single()
                val a = audioIndices.single()
                if (compatible(novelNames[n], audioNames[a])) link(n, a)
                continue
            }
            val pairs = buildList {
                for (n in novelIndices) {
                    for (a in audioIndices) {
                        if (!compatible(novelNames[n], audioNames[a])) continue
                        val titleSim = titleMatchScore(novelNames[n], audioNames[a])
                        val posBonus = 0.15 * (1.0 - abs(
                            n.toDouble() / novelNames.size.coerceAtLeast(1) -
                                a.toDouble() / audioNames.size.coerceAtLeast(1),
                        ))
                        add(TitleMatch(n, a, titleSim + posBonus))
                    }
                }
            }.sortedByDescending(TitleMatch::score)
            for (pair in pairs) {
                if (pair.score >= 0.55 || (novelIndices.size == 1 || audioIndices.size == 1)) {
                    link(pair.novelIndex, pair.audioIndex)
                }
            }
        }

        // 2. Match exact normalized titles (after stripping chapter prefixes and book title).
        val audioByTitle = audioNames.indices.filter { it !in usedAudio && audioNames[it].title.isNotEmpty() }
            .groupBy { audioNames[it].title }
        val novelByTitle = novelNames.indices.filter { it !in mapped && novelNames[it].title.isNotEmpty() }
            .groupBy { novelNames[it].title }
        for ((title, novelIndices) in novelByTitle) {
            val n = novelIndices.singleOrNull() ?: continue
            val a = audioByTitle[title]?.singleOrNull() ?: continue
            val allowVolumeReset = novelHasRepeatedNumbers ||
                (novelNames[n].volumePrefix != null && audioNames[a].title == novelNames[n].title)
            if (compatible(novelNames[n], audioNames[a], ignoreNumberMismatch = allowVolumeReset)) {
                link(n, a)
            }
        }

        // 3. Fuzzy title match (containment + Dice) for remaining chapters.
        val index = mutableMapOf<String, MutableList<Int>>()
        for (a in audioNames.indices.filter { it !in usedAudio }) {
            for (gram in audioNames[a].grams.keys) {
                val bucket = index.getOrPut(gram, ::mutableListOf)
                if (bucket.size <= MAX_TITLE_BUCKET) bucket.add(a)
            }
        }
        val fuzzyPairs = buildList {
            for (n in novelNames.indices.filter { it !in mapped }) {
                val candidateIds = novelNames[n].grams.keys.flatMap { gram ->
                    index[gram]?.takeIf { it.size <= MAX_TITLE_BUCKET }.orEmpty()
                }.toSet()
                for (a in candidateIds) {
                    if (compatible(novelNames[n], audioNames[a], ignoreNumberMismatch = novelHasRepeatedNumbers)) {
                        val sim = similarity(novelNames[n], audioNames[a])
                        if (sim >= .66) add(TitleMatch(n, a, sim))
                    }
                }
            }
        }
        val novelBest = fuzzyPairs.groupBy(TitleMatch::novelIndex).mapValues { bestTitle(it.value) }
        val audioBest = fuzzyPairs.groupBy(TitleMatch::audioIndex).mapValues { bestTitle(it.value) }
        for (pair in novelBest.values.filterNotNull().sortedByDescending { it.score }) {
            if (audioBest[pair.audioIndex] == pair) link(pair.novelIndex, pair.audioIndex)
        }

        // 4. Filter obvious non-monotonic outliers if a strong monotonic consensus exists.
        pruneOutliers(mapped, usedAudio)

        // 5. Infer consensus offset and fill compatible chapters (including leading chapter 1 rescue).
        val shifts = mapped.entries.groupingBy { it.key - it.value }.eachCount()
        val dominant = shifts.entries.sortedWith(
            compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { abs(it.key) },
        ).firstOrNull()
        if (dominant != null &&
            ((dominant.value >= 2 && dominant.value * 3 >= mapped.size * 2) ||
                (mapped.size == 1 && dominant.value == 1))
        ) {
            val shift = dominant.key
            for (n in novelNames.indices) {
                val a = n - shift
                if (a in audioNames.indices && a !in usedAudio && n !in mapped &&
                    novelNames[n].special == audioNames[a].special &&
                    compatible(novelNames[n], audioNames[a], ignoreNumberMismatch = novelHasRepeatedNumbers) &&
                    respectsMonotonicBounds(mapped, n, a)
                ) {
                    link(n, a)
                }
            }
        }

        // 6. Fill exact 1:1 gaps between adjacent monotonic anchors.
        val sortedAnchors = mapped.entries.sortedBy { it.value }
        for (pair in sortedAnchors.zipWithNext()) {
            val (nLeft, aLeft) = pair.first
            val (nRight, aRight) = pair.second
            val aGap = aRight - aLeft
            val nGap = nRight - nLeft
            if (aGap > 1 && aGap == nGap) {
                for (d in 1 until aGap) {
                    val a = aLeft + d
                    val n = nLeft + d
                    if (a !in usedAudio && n !in mapped &&
                        compatible(novelNames[n], audioNames[a], ignoreNumberMismatch = novelHasRepeatedNumbers)
                    ) {
                        link(n, a)
                    }
                }
            }
        }

        // 7. Rescue leading unmapped audio chapters before the first anchor (e.g., audio[0] unnumbered).
        val firstAnchor = mapped.entries.minByOrNull { it.value }
        if (firstAnchor != null && firstAnchor.value > 0) {
            val aFirst = firstAnchor.value
            val nFirst = firstAnchor.key
            for (offset in 1..aFirst) {
                val a = aFirst - offset
                val n = nFirst - offset
                if (a < 0 || n < 0) break
                if (a !in usedAudio && n !in mapped &&
                    !novelNames[n].frontMatter &&
                    compatible(novelNames[n], audioNames[a], ignoreNumberMismatch = novelHasRepeatedNumbers) &&
                    respectsMonotonicBounds(mapped, n, a)
                ) {
                    link(n, a)
                }
            }
        }

        // 8. Last-resort sequential fallback if nothing matched at all.
        if (mapped.isEmpty()) {
            val bodyNovelStart = novelNames.indexOfFirst { !it.frontMatter }.takeIf { it >= 0 } ?: 0
            val count = minOf(audioNames.size, novelNames.size - bodyNovelStart)
            for (i in 0 until count) {
                val n = bodyNovelStart + i
                if (compatible(novelNames[n], audioNames[i])) link(n, i)
            }
        }

        return mapped.mapKeys { novelOrder[it.key].id }.mapValues { audioOrder[it.value].id }
    }

    fun matchesQuery(chapter: NovelChapterSummary, query: String): Boolean {
        val text = query.trim()
        if (text.isEmpty()) return true
        val number = parseNumber(text) ?: (chineseHeading.matchEntire(text) ?: englishHeading.matchEntire(text))
            ?.groupValues?.get(1)?.let(::parseNumber)
        if (number != null) return (chapterNumber(chapter.title) ?: (chapter.ordinal + 1)) == number
        val needle = normalize(text)
        return needle.isNotEmpty() && normalize(chapter.title).contains(needle)
    }

    private fun extractNumber(text: String): Pair<Int, Boolean>? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null

        val chinese = chineseHeading.findAll(trimmed).toList()
        val chapterChinese = chinese.lastOrNull { it.groupValues[2] in chapterUnits }
        if (chapterChinese != null) {
            parseNumber(chapterChinese.groupValues[1])?.let { return it to false }
        }

        val bareChinese = bareChineseHeading.findAll(trimmed).toList().lastOrNull()
        if (bareChinese != null) {
            parseNumber(bareChinese.groupValues[1])?.let { return it to false }
        }

        val english = englishHeading.findAll(trimmed).lastOrNull()
        if (english != null) {
            parseNumber(english.groupValues[1])?.let { return it to false }
        }

        val prefix = numberedPrefix.find(trimmed)
        if (prefix != null) {
            parseNumber(prefix.groupValues[1])?.let { return it to false }
        }

        val cnPrefix = chineseNumberedPrefix.find(trimmed)
        if (cnPrefix != null) {
            parseNumber(cnPrefix.groupValues[1])?.let { return it to false }
        }

        val volumeChinese = chinese.lastOrNull { it.groupValues[2] in volumeUnits }
        if (volumeChinese != null) {
            parseNumber(volumeChinese.groupValues[1])?.let { return it to true }
        }

        val trailing = trailingNumber.findAll(trimmed).lastOrNull()
        if (trailing != null) {
            parseNumber(trailing.groupValues[1])?.let { return it to false }
        }
        return null
    }

    private fun stripBookTitle(plain: String, bookTitle: String?): String {
        val rawBook = bookTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return plain
        val cleanedBook = normalize(rawBook)
        if (cleanedBook.length < 2) return plain
        // Strip leading decorated book title like "《三体》_001" or "三体 - 第一章"
        val candidates = listOf(rawBook, "《$rawBook》", "【$rawBook】", "[$rawBook]", "($rawBook)", "（$rawBook）")
        for (prefix in candidates) {
            if (plain.startsWith(prefix, ignoreCase = true) && plain.length > prefix.length) {
                val rest = plain.substring(prefix.length).trimStart(' ', '\t', '_', '-', '—', '·', ':', '：', '.', '、')
                if (rest.isNotEmpty()) return rest
            }
        }
        val normPlain = normalize(plain)
        if (normPlain.startsWith(cleanedBook) && normPlain.length > cleanedBook.length) {
            // Walk plain characters until we consumed cleanedBook.length normalized chars.
            var matched = 0
            var i = 0
            while (i < plain.length && matched < cleanedBook.length) {
                if (plain[i].isLetterOrDigit()) matched++
                i++
            }
            val rest = plain.substring(i).trimStart(' ', '\t', '_', '-', '—', '·', ':', '：', '.', '、', '》', '】', ']', ')', '）')
            if (rest.isNotEmpty()) return rest
        }
        return plain
    }

    private fun describe(raw: String, bookTitle: String?, isFirstNovelIntro: Boolean): ChapterName {
        val plain = extension.replace(raw.trim(), "")
        val stripped = stripBookTitle(plain, bookTitle)
        val extracted = extractNumber(stripped) ?: extractNumber(plain)
        val bodySource = if (stripped != plain) stripped else plain
        val titleBody = bodySource
            .let { chineseHeading.replace(it, "") }
            .let { bareChineseHeading.replace(it, "") }
            .let { englishHeading.replace(it, "") }
            .let { numberedPrefix.replace(it, "") }
            .let { chineseNumberedPrefix.replace(it, "") }
        val title = normalize(titleBody)
        val grams = title.windowed(2).groupingBy { it }.eachCount()
        val isFront = isFirstNovelIntro || frontMatter.containsMatchIn(plain)
        val isSpecial = !isFront && (special.containsMatchIn(plain) || special.containsMatchIn(bodySource))
        return ChapterName(
            number = extracted?.first,
            title = title,
            grams = grams,
            special = isSpecial,
            volume = extracted?.second == true,
            volumePrefix = chineseHeading.findAll(plain).firstOrNull { it.groupValues[2] in volumeUnits }?.value,
            frontMatter = isFront,
        )
    }

    private fun normalize(text: String) = text.lowercase().filter(Char::isLetterOrDigit)

    private fun compatible(
        novel: ChapterName,
        audio: ChapterName,
        ignoreNumberMismatch: Boolean = false,
    ): Boolean {
        if (novel.frontMatter != audio.frontMatter) return false
        if ((novel.volume || audio.volume) && novel.volume != audio.volume) return false
        if (novel.special != audio.special && (novel.number != null || audio.number != null)) return false
        if (ignoreNumberMismatch) return true
        return novel.number == null || audio.number == null || novel.number == audio.number
    }

    private fun titleMatchScore(first: ChapterName, second: ChapterName): Double {
        if (first.title.isEmpty() || second.title.isEmpty()) return 0.0
        if (first.title == second.title) return 1.0
        return similarity(first, second)
    }

    private fun similarity(first: ChapterName, second: ChapterName): Double {
        val shorter = minOf(first.title.length, second.title.length)
        val longer = maxOf(first.title.length, second.title.length)
        if (shorter < 3) return 0.0
        if (first.title.contains(second.title) || second.title.contains(first.title)) {
            return .68 + .29 * shorter / longer
        }
        val shared = first.grams.entries.sumOf { (gram, count) -> minOf(count, second.grams[gram] ?: 0) }
        return 2.0 * shared / (first.title.length + second.title.length - 2)
    }

    private fun bestTitle(matches: List<TitleMatch>): TitleMatch? {
        val ranked = matches.sortedByDescending(TitleMatch::score)
        val best = ranked.first()
        return best.takeIf { ranked.size == 1 || best.score - ranked[1].score >= .06 }
    }

    private fun pruneOutliers(mapped: MutableMap<Int, Int>, usedAudio: MutableSet<Int>) {
        if (mapped.size < 3) return
        val ordered = mapped.entries.sortedBy { it.value }.map { it.key to it.value }
        val shifts = ordered.groupingBy { it.first - it.second }.eachCount()
        val consensus = shifts.maxByOrNull { it.value } ?: return
        if (consensus.value * 2 < ordered.size) return
        // Remove entries that violate monotonic ordering relative to consensus anchors.
        val consensusEntries = ordered.filter { it.first - it.second == consensus.key }
        val minN = consensusEntries.first().first
        val minA = consensusEntries.first().second
        val maxN = consensusEntries.last().first
        val maxA = consensusEntries.last().second
        val toRemove = ordered.filter { (n, a) ->
            (a < minA && n > minN) || (a > maxA && n < maxN) ||
                (a in minA..maxA && (n < minN || n > maxN))
        }
        for ((n, a) in toRemove) {
            mapped.remove(n)
            usedAudio.remove(a)
        }
    }

    private fun respectsMonotonicBounds(mapped: Map<Int, Int>, novelIndex: Int, audioIndex: Int): Boolean {
        for ((n, a) in mapped) {
            if (a < audioIndex && n >= novelIndex) return false
            if (a > audioIndex && n <= novelIndex) return false
        }
        return true
    }

    private data class ChapterName(
        val number: Int?,
        val title: String,
        val grams: Map<String, Int>,
        val special: Boolean,
        val volume: Boolean,
        val volumePrefix: String?,
        val frontMatter: Boolean,
    )

    private data class TitleMatch(val novelIndex: Int, val audioIndex: Int, val score: Double)
    private const val MAX_TITLE_BUCKET = 80
}
