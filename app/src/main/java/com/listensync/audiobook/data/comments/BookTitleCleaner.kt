package com.listensync.audiobook.data.comments

import com.listensync.audiobook.data.novel.ChapterMatcher
import java.text.Normalizer

object BookTitleCleaner {
    private val groups = Regex("""【[^】]+】|\[[^\]]+\]|（[^）]+）|\([^)]*\)""")
    private val noise = Regex(
        """全集|全本|完整版|无删减|完结|已完|连载|更新至|有声书|有声小说|多人剧|广播剧|演播|播讲|朗读|主播|MP3|M4B|M4A|FLAC|OGG|WAV""",
        RegexOption.IGNORE_CASE,
    )
    private val audioMarker = Regex("""[._\s-]*(?<![a-z])(?:mp3|m4a|m4b|flac|ogg|wav)(?![a-z])""", RegexOption.IGNORE_CASE)
    private val wrapper = Regex("""^[【\[(（\s]*(?:全集|全本|已完结|完结|连载|有声小说|有声书|多人剧|广播剧)[《】\])）\s._：:·|—-]+""")
    private val audioTail = Regex("""(?:[\s._：:·|—-]*(?:有声小说|有声书|多人剧|广播剧|已完结|完结|全集|全本|完整版|无删减))+\s*$""")
    private val credits = Regex("""\s*(?:[|｜_—·]|\s{2,})[^|｜_—·]{0,48}(?:演播|播讲|朗读|主播).*$|\s+(?:演播|播讲|朗读|主播)[：:].*$""")
    private val separators = " \t\n\r.·_—-：:|｜《》〈〉"

    fun clean(raw: String): String {
        val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val filtered = groups.replace(normalized) { group -> if (noise.containsMatchIn(group.value)) " " else group.value }
        val candidate = wrapper.replace(audioTail.replace(audioMarker.replace(credits.replace(filtered, ""), ""), ""), "")
            .replace(Regex("""\s+"""), " ").trim { it in separators }
        return candidate.ifBlank { normalized.trim() }
    }
}

object ChapterRelevance {
    private val explicitNumber = Regex(
        """第\s*[零〇一二三四五六七八九十百千万两0-9０-９]+\s*[章节回卷集部篇话]|\bchapter\s+[0-9０-９]+\b|(?<![0-9０-９])[0-9０-９]+\s*[章回话]""",
        RegexOption.IGNORE_CASE,
    )
    private val ordinal = Regex("""^\s*[0-9０-９]+[.、_：:\s-]+""")
    private val extension = Regex("""\.(mp3|m4a|m4b|flac|ogg|wav)$""", RegexOption.IGNORE_CASE)
    private val generic = setOf("章节", "本章", "正文", "音频", "有声书", "未知", "小说")

    fun keywords(query: CommentQuery): List<String> {
        val labels = if (!query.customChapterSearchOverride.isNullOrBlank()) listOf(query.chapterTitleForSearch)
        else listOfNotNull(query.novelChapterTitle, query.chapterTitle)
        return labels.map { normalizeCommentText(ordinal.replace(explicitNumber.replace(extension.replace(it, ""), ""), "")) }
            .filter { it.length in 2..60 && it !in generic && it.any(Char::isLetter) }
            .distinct()
    }

    fun matches(content: String, query: CommentQuery, preferredKeyword: String? = null): Boolean {
        val normalized = normalizeCommentText(content)
        val custom = preferredKeyword?.let(::normalizeCommentText)?.takeIf(String::isNotEmpty)
        if (custom != null) return custom in normalized
        val chapter = query.chapterNumberForSearch
        if (chapter != null && explicitNumber.findAll(content).any { match ->
                val label = match.value
                ChapterMatcher.chapterNumber(label).let { number ->
                    (number ?: ChapterMatcher.parseNumber(label.dropLast(1).trim())) == chapter
                }
            }
        ) return true
        return keywords(query).any { it in normalized }
    }
}

internal fun normalizeCommentText(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().filter(Char::isLetterOrDigit)

internal data class CommentBookMatch(val id: String, val title: String, val alternate: String? = null)

internal fun bestBookMatch(query: CommentQuery, candidates: List<CommentBookMatch>): CommentBookMatch? {
    val target = normalizeCommentText(query.bookTitleForSearch)
    if (target.isEmpty()) return null
    fun score(title: String): Double {
        val normalized = normalizeCommentText(title)
        if (normalized == target) return 1.0
        if (minOf(normalized.length, target.length) < 2) return 0.0
        val shorter = minOf(normalized.length, target.length)
        val longer = maxOf(normalized.length, target.length)
        if (normalized.contains(target) || target.contains(normalized)) return .55 + .39 * shorter / longer
        val grams = target.windowed(2).groupingBy { it }.eachCount()
        val shared = normalized.windowed(2).groupingBy { it }.eachCount().entries
            .sumOf { (gram, count) -> minOf(count, grams[gram] ?: 0) }
        return 2.0 * shared / (target.length + normalized.length - 2)
    }
    fun titleScore(value: String): Double {
        val main = value.substringBefore('：').substringBefore(':')
        return maxOf(score(value), if (main != value) score(main) * .97 else 0.0)
    }
    return candidates.asSequence().map { candidate ->
        candidate to maxOf(titleScore(candidate.title), candidate.alternate?.let { titleScore(it) * .99 } ?: 0.0)
    }.filter { it.second >= .73 }.maxByOrNull { it.second }?.first
}
