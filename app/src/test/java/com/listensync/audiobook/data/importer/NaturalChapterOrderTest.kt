package com.listensync.audiobook.data.importer

import org.junit.Assert.assertEquals
import org.junit.Test

class NaturalChapterOrderTest {
    @Test
    fun sortsChineseChapterNamesNumerically() {
        val shuffled = listOf("第10章.mp3", "第2章.mp3", "第1章.mp3", "第11章.mp3")
        assertEquals(
            listOf("第1章.mp3", "第2章.mp3", "第10章.mp3", "第11章.mp3"),
            shuffled.sortedWith(NaturalChapterOrder),
        )
    }

    @Test
    fun comparesEachNumericRunIncludingNestedDirectories() {
        val shuffled = listOf("卷10/第1章.wav", "卷2/第10章.wav", "卷2/第2章.wav")
        assertEquals(
            listOf("卷2/第2章.wav", "卷2/第10章.wav", "卷10/第1章.wav"),
            shuffled.sortedWith(NaturalChapterOrder),
        )
    }

    @Test
    fun supportsLongNumbersLeadingZeroesAndFullWidthDigits() {
        val shuffled = listOf(
            "第1000000000000000000000000章.mp3", "第10章.mp3", "第02章.mp3", "第２章.mp3", "第1章.mp3",
        )
        assertEquals(
            listOf("第1章.mp3", "第２章.mp3", "第02章.mp3", "第10章.mp3", "第1000000000000000000000000章.mp3"),
            shuffled.sortedWith(NaturalChapterOrder),
        )
    }

    @Test
    fun caseInsensitiveOrderHasDeterministicTies() {
        val shuffled = listOf("chapter2.wav", "chapter10.wav", "Chapter2.wav")
        assertEquals(listOf("Chapter2.wav", "chapter2.wav", "chapter10.wav"), shuffled.sortedWith(NaturalChapterOrder))
    }
}
