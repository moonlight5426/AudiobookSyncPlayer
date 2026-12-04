package com.listensync.audiobook.data.asr

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioChunkTest {
    @Test
    fun prefersSilenceAndKeepsEverySampleAndOffset() {
        val chunker = SilenceChunker(startMs = 700, sampleRate = 1000, minSeconds = 1, maxSeconds = 2)
        val input = FloatArray(2100) { if (it in 1400 until 1560) 0f else 0.5f }
        val chunks = input.mapNotNullBy(chunker::push) + listOfNotNull(chunker.finish())
        assertEquals(listOf(700L to 2240L, 2240L to 2800L), chunks.map { it.startMs to it.endMs })
        assertArrayEquals(input, chunks.flatMap { it.samples.toList() }.toFloatArray(), 0f)
        assertNull(chunker.finish())
    }

    @Test
    fun capsLoudAudioAtMaxLengthWithoutDrift() {
        val chunker = SilenceChunker(startMs = 5, sampleRate = 1000, minSeconds = 1, maxSeconds = 2)
        val chunks = FloatArray(4050) { 0.8f }.mapNotNullBy(chunker::push) + listOfNotNull(chunker.finish())
        assertEquals(listOf(2000, 2000, 50), chunks.map { it.samples.size })
        assertEquals(listOf(5L, 2005L, 4005L), chunks.map(AudioChunk::startMs))
        assertEquals(4055L, chunks.last().endMs)
    }

    @Test
    fun downsamplesBySamplePositionAndFlushesUpsampledTail() = runBlocking {
        val down = PcmResampler(48_000)
        val downValues = mutableListOf<Float>()
        repeat(9) { down.push(it.toFloat()) { sample -> downValues += sample } }
        down.finish { downValues += it }
        assertEquals(listOf(0f, 3f, 6f), downValues)

        val up = PcmResampler(8_000)
        val upValues = mutableListOf<Float>()
        up.push(0f) { upValues += it }
        up.push(1f) { upValues += it }
        up.finish { upValues += it }
        assertEquals(listOf(0f, 0.5f, 1f, 1f), upValues)
    }

    @Test
    fun writesMonoSixteenBitLittleEndianWaveHeaderAndSampleData() {
        val wave = AudioChunk(floatArrayOf(-1f, 0f, 1f), 0, 1).toWav()
        val reader = ByteBuffer.wrap(wave).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", wave.decodeToString(0, 4))
        assertEquals("WAVE", wave.decodeToString(8, 12))
        assertEquals(42, reader.getInt(4))
        assertEquals(1, reader.getShort(22).toInt())
        assertEquals(16000, reader.getInt(24))
        assertEquals(16, reader.getShort(34).toInt())
        assertEquals(6, reader.getInt(40))
        assertEquals(-32768, reader.getShort(44).toInt())
        assertEquals(32767, reader.getShort(48).toInt())
    }

    private fun FloatArray.mapNotNullBy(convert: (Float) -> AudioChunk?): List<AudioChunk> = buildList {
        for (sample in this@mapNotNullBy) convert(sample)?.let { add(it) }
    }
}
