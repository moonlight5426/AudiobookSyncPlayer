package com.listensync.audiobook.data.novel

import com.listensync.audiobook.data.db.Chapter
import com.listensync.audiobook.data.db.NovelChapterSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceChapterMatcherTest {
    private val chapters = listOf(
        NovelChapterCandidate(
            id = "n0",
            ordinal = 0,
            title = "封面与简介",
            content = "本书讲述人类文明与未知宇宙的首次接触，作者刘慈欣。",
        ),
        NovelChapterCandidate(
            id = "n1",
            ordinal = 1,
            title = "第一章 科学边界",
            content = "汪淼觉得，来找他的这四个人是一个奇怪的组合：两名警察和两名军人。他们走进客厅，客厅里光线很暗，电视机屏幕却亮着。",
        ),
        NovelChapterCandidate(
            id = "n2",
            ordinal = 2,
            title = "第二章 台球",
            content = "物理学家丁仪在台球桌旁摆好球杆，把黑球和白球分别放到桌面上。他敲击白球，白球准确地撞击了目标球。",
        ),
        NovelChapterCandidate(
            id = "n3",
            ordinal = 3,
            title = "第三章 射手与农场主",
            content = "宇宙中存在一个神枪手，他在靶子上每隔十厘米打一个洞。如果靶子上生活着一种二维智能生物，它们的科学家会怎么想呢？",
        ),
    )

    @Test
    fun matchesCorrectChapterDespiteTyposAndNarratorIntro() = runBlocking {
        // Simulates narrator intro + homophone errors ("往苗", "死个人", "紧茶", "君人", "黑听", "屏木").
        val asrText = "欢迎收听有声小说三体由某某播讲第1集，" +
            "往苗觉的来找他的这死个人是一个奇怪的组合，两名紧茶和两名君人，他们走进客厅，黑听里光线很暗，电视机屏木却亮着。"

        val hit = VoiceChapterMatcher.matchInBatches(
            asrText = asrText,
            pageSize = 2,
            loadPage = { offset, limit -> chapters.drop(offset).take(limit) },
        )

        assertNotNull(hit)
        assertEquals("n1", hit!!.novelId)
        assertEquals(1, hit.ordinal)
        assertTrue(hit.score >= VoiceChapterMatcher.MIN_CONFIDENCE)
    }

    @Test
    fun distinguishesSimilarTopicChaptersByMonotonicSequence() = runBlocking {
        val similarChapters = listOf(
            NovelChapterCandidate(
                id = "s0",
                ordinal = 0,
                title = "甲章 会议前",
                content = "丁仪和汪淼在客厅讨论台球与物理实验，大家都认为结果非常奇怪，科学家们无法解释。",
            ),
            NovelChapterCandidate(
                id = "s1",
                ordinal = 1,
                title = "乙章 靶场实验",
                content = "神枪手打出一个洞后，二维生物科学家开始总结规律，农场主每天上午十一点都会走过木屋给火鸡喂食。",
            ),
        )
        val asr = "神枪手打出一个洞后二维生物科学家开始总结规律农场主每天上午十一点都会走过木屋给火鸡喂食"
        val hit = VoiceChapterMatcher.matchInBatches(
            asrText = asr,
            loadPage = { offset, limit -> similarChapters.drop(offset).take(limit) },
        )
        assertNotNull(hit)
        assertEquals("s1", hit!!.novelId)
    }

    @Test
    fun returnsNullForUnrelatedOrTooShortSpeech() = runBlocking {
        val unrelated = VoiceChapterMatcher.matchInBatches(
            asrText = "今天天气真好我们去公园散步买菜做饭看电影吧完全不相关的内容",
            loadPage = { offset, limit -> chapters.drop(offset).take(limit) },
        )
        assertNull(unrelated)

        val tooShort = VoiceChapterMatcher.matchInBatches(
            asrText = "第一章",
            loadPage = { offset, limit -> chapters.drop(offset).take(limit) },
        )
        assertNull(tooShort)
    }

    @Test
    fun reusesOnePaginatedIndexAcrossEpisodesAndKeepsSearchPreferencesLocal() = runBlocking {
        val duplicate = chapters[2].copy(id = "n4", ordinal = 4)
        val entries = chapters + duplicate
        val requestedOffsets = mutableListOf<Int>()
        val index = VoiceChapterMatcher.buildIndex(pageSize = 2, loadPage = { offset, limit ->
            requestedOffsets += offset
            entries.drop(offset).take(limit)
        })

        assertEquals("n1", VoiceChapterMatcher.match(chapters[1].content, index)?.novelId)
        assertEquals("n4", VoiceChapterMatcher.match(chapters[2].content, index, preferredOrdinal = 4)?.novelId)
        assertEquals("n2", VoiceChapterMatcher.match(chapters[2].content, index, preferredOrdinal = 2)?.novelId)
        assertEquals("n3", VoiceChapterMatcher.match(chapters[3].content, index)?.novelId)
        assertNull(VoiceChapterMatcher.match("第一章", index))
        assertNull(VoiceChapterMatcher.match("完全陌生的内容八九点钟去市场买水果", index))
        assertEquals(listOf(0, 2, 4), requestedOffsets)
    }

    @Test
    fun indexKeepsUnicodeCodePointsAndBoundsStoredChapterPrefixes() = runBlocking {
        val unicode = NovelChapterCandidate("unicode", 0, "章节", "𠀀𠀁𠀂ＡＢＣ１２３四五六")
        val hidden = "山海神灵深渊宝塔无名剑客"
        val long = NovelChapterCandidate("long", 1, "序", "甲".repeat(5_000) + hidden)
        val index = VoiceChapterMatcher.buildIndex(loadPage = { _, _ -> listOf(unicode, long) })
        assertEquals("unicode", VoiceChapterMatcher.match("𠀀𠀁𠀂abc123四五六", index)?.novelId)
        assertNull(VoiceChapterMatcher.match(hidden, index))
        val empty = VoiceChapterMatcher.buildIndex(loadPage = { _, _ -> emptyList() })
        assertNull(VoiceChapterMatcher.match(unicode.content, empty))
    }

    @Test
    fun canCancelIndexBuildAndReuseAnIndexAfterACancelledSearch() = runBlocking {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                VoiceChapterMatcher.buildIndex(
                    loadPage = { _, _ -> error("Cancelled indexing must not load a page") },
                    checkCancelled = { throw CancellationException() },
                )
            }
        }
        val index = VoiceChapterMatcher.buildIndex(loadPage = { _, _ -> chapters })
        assertThrows(CancellationException::class.java) {
            VoiceChapterMatcher.match(chapters[1].content, index, checkCancelled = { throw CancellationException() })
        }
        assertEquals("n1", VoiceChapterMatcher.match(chapters[1].content, index)?.novelId)
    }

    @Test
    fun buildsConsistentAndPiecewiseAnchorShiftMappings() {
        val audio = (0 until 6).map { i -> Chapter("a$i", "book", i, "第${i + 1}集", "uri://$i", 60_000) }
        val novel = listOf(
            NovelChapterSummary("n0", 0, "封面"),
            NovelChapterSummary("n1", 1, "目录"),
            NovelChapterSummary("n2", 2, "第一章"),
            NovelChapterSummary("n3", 3, "第二章"),
            NovelChapterSummary("n4", 4, "第三章"),
            NovelChapterSummary("n5", 5, "第四章"),
            NovelChapterSummary("n6", 6, "第五章"),
            NovelChapterSummary("n7", 7, "第六章"),
            NovelChapterSummary("n8", 8, "第七章"),
        )

        // Consistent +2 shift: audio[0] -> novel[2], audio[3] -> novel[5].
        val consistent = VoiceChapterMatcher.buildAnchorShiftMappings(audio, novel, mapOf(0 to 2, 3 to 5))
        assertEquals(
            mapOf("n2" to "a0", "n3" to "a1", "n4" to "a2", "n5" to "a3", "n6" to "a4", "n7" to "a5"),
            consistent,
        )

        // Piecewise shift: audio[1] -> novel[3] (backward rescues audio[0] -> novel[2], skips front-matter n1),
        // and audio[4] -> novel[7] (extra novel chapter n6 skipped, audio[5] -> novel[8]).
        val piecewise = VoiceChapterMatcher.buildAnchorShiftMappings(audio, novel, mapOf(1 to 3, 4 to 7))
        assertEquals(
            mapOf("n2" to "a0", "n3" to "a1", "n4" to "a2", "n5" to "a3", "n7" to "a4", "n8" to "a5"),
            piecewise,
        )
    }
}
