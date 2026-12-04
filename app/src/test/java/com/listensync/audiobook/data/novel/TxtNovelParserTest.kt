package com.listensync.audiobook.data.novel

import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Test

class TxtNovelParserTest {
    @Test
    fun decodesUtf8BomAndSplitsChineseAndEnglishHeadings() {
        val raw = "\uFEFF楔子\r\n潮水涨起来了。\r\n\r\n\r\n远方有灯。\r\n第一百零二回 归途\r\n　　他向北走。\r\nChapter 103 — Night\r\nGood night."
        val book = TxtNovelParser.parse(raw.byteInputStream(), "潮声")
        assertEquals("潮声", book.title)
        assertEquals(listOf("楔子", "第一百零二回 归途", "Chapter 103 — Night"), book.chapters.map { it.title })
        assertEquals("潮水涨起来了。\n\n远方有灯。", book.chapters[0].content)
        assertEquals("　　他向北走。", book.chapters[1].content)
        assertEquals("Good night.", book.chapters[2].content)
    }

    @Test
    fun fallsBackToGb18030WithoutChangingPunctuation() {
        val raw = "第一章 风起\n“回家吧！”\n第2章 云开\n薄雾散去。"
        val book = TxtNovelParser.parse(raw.byteInputStream(Charset.forName("GB18030")), "风起")
        assertEquals(listOf("第一章 风起", "第2章 云开"), book.chapters.map { it.title })
        assertEquals("“回家吧！”", book.chapters.first().content)
    }

    @Test
    fun supportsBothUtf16ByteOrderMarks() {
        for (charset in listOf(Charsets.UTF_16BE, Charsets.UTF_16LE)) {
            val raw = "\uFEFF序章\n旧街。"
            assertEquals(
                listOf(ParsedNovelChapter("序章", "旧街。")),
                TxtNovelParser.parse(raw.byteInputStream(charset), "书").chapters,
            )
        }
    }

    @Test
    fun fallsBackToSingleChapterAndDoesNotTreatLongProseAsHeading() {
        val prose = "第一章" + "是经历了许多故事。".repeat(12)
        val book = TxtNovelParser.parse("一段原文。\n$prose".byteInputStream(), "文件名")
        assertEquals(listOf(ParsedNovelChapter("文件名", "一段原文。\n$prose")), book.chapters)
    }
}
