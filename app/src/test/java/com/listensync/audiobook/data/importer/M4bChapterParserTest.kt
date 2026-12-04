package com.listensync.audiobook.data.importer

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class M4bChapterParserTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun neroSortsAndFiltersMarkersAndUsesMovieDuration() {
        val table = nero(1, 30_000L to "第三章", 0L to "第一章", 12_345L to "第二章",
            12_345L to "重复", 60_000L to "文件末尾", -1L to "无效")
        val bytes = atom("moov", movieHeader(60_000), atom("udta", table))
        assertEquals(
            listOf(
                EmbeddedChapter("第一章", 0, 12_345),
                EmbeddedChapter("第二章", 12_345, 30_000),
                EmbeddedChapter("第三章", 30_000, 60_000),
            ),
            M4bChapterParser.parse(bytes),
        )
    }

    @Test fun neroVersionZeroTakesPrecedenceOverTheQuickTimeTrack() {
        val bytes = quickTime(neroTable = nero(0, 0L to "Nero", 8_000L to "Nero 2"))
        assertEquals(
            listOf(EmbeddedChapter("Nero", 0, 8_000), EmbeddedChapter("Nero 2", 8_000, 12_000)),
            M4bChapterParser.parse(bytes, durationMs = 12_000),
        )
    }

    @Test fun quickTimeUsesReferencedTrackAndBothChunkOffsetSizes() {
        val expected = listOf(
            EmbeddedChapter("开篇", 0, 2_500),
            EmbeddedChapter("山谷", 2_500, 5_000),
            EmbeddedChapter("归途", 5_000, 10_000),
        )
        assertEquals(expected, M4bChapterParser.parse(quickTime()))
        assertEquals(expected, M4bChapterParser.parse(quickTime(wide = true)))
        assertEquals(expected, M4bChapterParser.parse(quickTime(neroTable = atom("chpl", ints(1 shl 24)))))
        assertTrue(M4bChapterParser.parse(quickTime(referencedTrack = 5)).isEmpty())
    }

    @Test fun quickTimeAppliesTheChapterTrackEdit() {
        val edit = ints(0, 2, 1_000, -1, 0x10000, 8_000, 2_500, 0x10000)
        assertEquals(
            listOf(EmbeddedChapter("山谷", 1_000, 3_500), EmbeddedChapter("归途", 3_500, 10_000)),
            M4bChapterParser.parse(quickTime(edit = edit)),
        )
    }

    @Test fun fileChannelSkipsLargePayloadAndRespectsTheAssetSlice() {
        val assetOffset = 64L
        val payloadSize = 400L * 1024 * 1024
        val metadata = atom("moov", movieHeader(7_500), atom("udta", nero(1, 0L to "第一章")))
        RandomAccessFile(directory.newFile(), "rw").use { file ->
            file.seek(assetOffset)
            file.writeInt(1) // Extended atom size.
            file.writeBytes("mdat")
            file.writeLong(payloadSize)
            file.seek(assetOffset + payloadSize)
            file.write(metadata)
            file.writeInt(1) // Outside the asset slice.
            assertEquals(
                listOf(EmbeddedChapter("第一章", 0, 7_500)),
                M4bChapterParser.parse(file.channel, assetOffset, payloadSize + metadata.size),
            )
        }
    }

    @Test fun missingOrTruncatedTablesFallBackWithoutThrowing() {
        assertTrue(M4bChapterParser.parse(atom("moov", movieHeader(2_000))).isEmpty())
        assertTrue(M4bChapterParser.parse(byteArrayOf(0, 0, 0, 22, 109, 111, 111, 118)).isEmpty())
        assertTrue(M4bChapterParser.parse(atom("moov", movieHeader(100), atom("udta", nero(1, 100L to "无效")))).isEmpty())
        val movie = quickTime()
        assertTrue(M4bChapterParser.parse(movie.copyOf(movie.size - 1)).isEmpty())
    }

    private fun quickTime(
        wide: Boolean = false,
        neroTable: ByteArray? = null,
        referencedTrack: Int = 7,
        edit: ByteArray? = null,
    ): ByteArray {
        val samples = listOf("开篇".toByteArray(), "山谷".toByteArray(Charsets.UTF_16), "归途".toByteArray()).map { text ->
            binary { writeShort(text.size); write(text) }
        }
        val media = atom("mdat", *samples.toTypedArray())
        val secondChunk = 8 + samples[0].size + samples[1].size
        val offsets = if (wide) {
            atom("co64", binary { writeInt(0); writeInt(2); writeLong(8); writeLong(secondChunk.toLong()) })
        } else atom("stco", ints(0, 2, 8, secondChunk))
        val table = atom("stbl",
            atom("stts", ints(0, 2, 2, 2_500, 1, 5_000)),
            atom("stsc", ints(0, 2, 1, 2, 1, 2, 1, 1)),
            offsets,
            atom("stsz", ints(0, 0, 3, *samples.map { it.size }.toIntArray())),
        )
        val audioTrack = atom("trak", atom("tkhd", ints(3, 0, 0, 1)), atom("tref", atom("chap", ints(referencedTrack))))
        val textTrack = atom("trak",
            atom("tkhd", ints(0, 0, 0, 7)),
            edit?.let { atom("edts", atom("elst", it)) } ?: byteArrayOf(),
            atom("mdia", atom("mdhd", ints(0, 0, 0, 1_000, 10_000)),
                atom("hdlr", ints(0, 0), "text".toByteArray()),
                atom("minf", table)),
        )
        return media + atom("moov", movieHeader(10_000), audioTrack, textTrack,
            neroTable?.let { atom("udta", it) } ?: byteArrayOf(),
        )
    }

    private fun movieHeader(duration: Int) = atom("mvhd", ints(0, 0, 0, 1_000, duration))

    private fun nero(version: Int, vararg chapters: Pair<Long, String>) = atom("chpl", binary {
        writeInt(version shl 24)
        if (version == 1) writeInt(0)
        writeByte(chapters.size)
        for ((millis, title) in chapters) {
            val utf8 = title.toByteArray()
            writeLong(millis * 10_000)
            writeByte(utf8.size)
            write(utf8)
        }
    })

    private fun atom(type: String, vararg payload: ByteArray): ByteArray = binary {
        writeInt(8 + payload.sumOf { it.size })
        writeBytes(type)
        payload.forEach { write(it) }
    }

    private fun ints(vararg values: Int) = binary { values.forEach { writeInt(it) } }

    private fun binary(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().apply { DataOutputStream(this).write() }.toByteArray()
}
