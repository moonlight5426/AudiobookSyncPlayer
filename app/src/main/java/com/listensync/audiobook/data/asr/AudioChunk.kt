package com.listensync.audiobook.data.asr

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

const val ASR_SAMPLE_RATE = 16_000

data class AudioChunk(
    val samples: FloatArray,
    val startMs: Long,
    val endMs: Long,
) {
    val durationMs: Long get() = endMs - startMs

    fun toWav(): ByteArray {
        val pcmBytes = samples.size * Short.SIZE_BYTES
        return ByteBuffer.allocate(44 + pcmBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".encodeToByteArray()).putInt(36 + pcmBytes)
            put("WAVEfmt ".encodeToByteArray()).putInt(16)
            putShort(1).putShort(1).putInt(ASR_SAMPLE_RATE).putInt(ASR_SAMPLE_RATE * 2)
            putShort(2).putShort(16)
            put("data".encodeToByteArray()).putInt(pcmBytes)
            for (sample in samples) putShort((sample.coerceIn(-1f, 1f) * 32768).roundToInt().coerceAtMost(32767).toShort())
        }.array()
    }
}

/** Accumulates at most one window and looks for two quiet frames near the end of it. */
internal class SilenceChunker(
    private val startMs: Long = 0,
    private val sampleRate: Int = ASR_SAMPLE_RATE,
    minSeconds: Int = 18,
    maxSeconds: Int = 28,
) {
    private val samples = FloatArray(sampleRate * maxSeconds)
    private val minSamples = sampleRate * minSeconds
    private val frameSize = (sampleRate / 50).coerceAtLeast(1)
    private var size = 0
    private var consumedSamples = 0L
    private var frameEnergy = 0.0
    private var frameSamples = 0
    private var quietFrames = 0
    private var quietCut = 0

    fun push(value: Float): AudioChunk? {
        samples[size++] = value
        frameEnergy += value * value
        frameSamples++
        if (frameSamples == frameSize) {
            quietFrames = if (frameEnergy / frameSamples < 0.000225) quietFrames + 1 else 0
            if (quietFrames >= 2 && size - frameSize >= minSamples) quietCut = size - frameSize
            frameSamples = 0
            frameEnergy = 0.0
        }
        if (size < samples.size) return null

        val cut = quietCut.takeIf { it > 0 } ?: size
        val chunk = chunkAt(cut)
        samples.copyInto(samples, startIndex = cut, endIndex = size)
        size -= cut
        frameEnergy = 0.0
        frameSamples = 0
        quietFrames = 0
        quietCut = 0
        return chunk
    }

    fun finish(): AudioChunk? {
        if (size == 0) return null
        val chunk = chunkAt(size)
        size = 0
        return chunk
    }

    private fun chunkAt(cut: Int): AudioChunk {
        val begin = startMs + consumedSamples * 1000 / sampleRate
        consumedSamples += cut
        val end = startMs + consumedSamples * 1000 / sampleRate
        return AudioChunk(samples.copyOf(cut), begin, end)
    }
}

/** Linear interpolation with a rational phase that survives codec buffer boundaries. */
internal class PcmResampler(private val inputRate: Int) {
    var framesRead = 0L
        private set
    private var previous = 0f
    private var nextOutput = 0L

    suspend fun push(sample: Float, output: suspend (Float) -> Unit) {
        val frame = framesRead * ASR_SAMPLE_RATE
        while (nextOutput <= frame) {
            val fraction = (nextOutput - frame + ASR_SAMPLE_RATE).toFloat() / ASR_SAMPLE_RATE
            output(if (framesRead == 0L) sample else previous + (sample - previous) * fraction)
            nextOutput += inputRate
        }
        previous = sample
        framesRead++
    }

    suspend fun finish(output: suspend (Float) -> Unit) {
        while (nextOutput < framesRead * ASR_SAMPLE_RATE) {
            output(previous)
            nextOutput += inputRate
        }
    }
}
