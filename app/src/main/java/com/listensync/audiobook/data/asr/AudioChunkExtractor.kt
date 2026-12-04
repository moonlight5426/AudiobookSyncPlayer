package com.listensync.audiobook.data.asr

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class AudioChunkExtractor(private val context: Context) {
    fun chunks(
        uri: Uri,
        knownDurationMs: Long,
        clipStartMs: Long = 0,
        clipEndMs: Long? = null,
        onDecodeProgress: (Float) -> Unit,
    ): Flow<AudioChunk> = flow {
        require(clipStartMs in 0..Long.MAX_VALUE / 1000)
        require(clipEndMs == null || clipEndMs > clipStartMs && clipEndMs <= Long.MAX_VALUE / 1000)
        val startUs = clipStartMs * 1000
        val endUs = clipEndMs?.times(1000)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("无法找到音轨")
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            if (startUs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val sourceDurationMs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION) / 1000
            } else 0
            val durationMs = clipEndMs?.minus(clipStartMs)
                ?: (sourceDurationMs - clipStartMs).takeIf { it > 0 } ?: knownDurationMs
            val sink = PcmSink(startUs, endUs) { chunk ->
                emit(if (clipEndMs != null && chunk.endMs > durationMs) chunk.copy(endMs = durationMs) else chunk)
                if (durationMs > 0) onDecodeProgress((chunk.endMs.toDouble() / durationMs).toFloat().coerceIn(0f, 1f))
            }

            if (format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_RAW) {
                readRaw(extractor, format, sink, endUs)
            } else {
                decode(extractor, format, sink, endUs)
            }
            sink.finish()
            if (!sink.hasSamples) throw IOException("此章节没有可解码的音频数据")
            onDecodeProgress(1f)
        } finally {
            extractor.release()
        }
    }

    private suspend fun readRaw(extractor: MediaExtractor, format: MediaFormat, sink: PcmSink, endUs: Long?) {
        val advertisedSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
        } else 0
        val buffer = ByteBuffer.allocateDirect(advertisedSize.coerceIn(256 * 1024, 2 * 1024 * 1024))
        while (true) {
            currentCoroutineContext().ensureActive()
            val timeUs = extractor.sampleTime
            if (endUs != null && timeUs >= endUs) break
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            buffer.position(0)
            buffer.limit(size)
            sink.accept(buffer, format, timeUs)
            if (!extractor.advance()) break
        }
    }

    private suspend fun decode(extractor: MediaExtractor, format: MediaFormat, sink: PcmSink, endUs: Long?) {
        val mime = checkNotNull(format.getString(MediaFormat.KEY_MIME))
        val decoder = MediaCodec.createDecoderByType(mime)
        try {
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var outputFormat = format
            var inputEnded = false
            var lastWork = SystemClock.elapsedRealtime()
            while (true) {
                currentCoroutineContext().ensureActive()
                var progressed = false
                if (!inputEnded) {
                    val index = decoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val input = checkNotNull(decoder.getInputBuffer(index))
                        input.clear()
                        val timeUs = extractor.sampleTime
                        val size = if (endUs != null && timeUs >= endUs) -1 else extractor.readSampleData(input, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, timeUs, 0)
                            extractor.advance()
                        }
                        progressed = true
                    }
                }
                when (val index = decoder.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        outputFormat = decoder.outputFormat
                        progressed = true
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (index >= 0) {
                        try {
                            val pcm = decoder.getOutputBuffer(index)
                            if (pcm != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                pcm.limit(info.offset + info.size)
                                pcm.position(info.offset)
                                sink.accept(pcm, outputFormat, info.presentationTimeUs)
                            }
                        } finally {
                            decoder.releaseOutputBuffer(index, false)
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        progressed = true
                    }
                }
                if (progressed) lastWork = SystemClock.elapsedRealtime()
                else if (SystemClock.elapsedRealtime() - lastWork > 15_000) throw IOException("音频解码超时")
            }
        } finally {
            decoder.release()
        }
    }

    private class PcmSink(
        private val startUs: Long,
        private val endUs: Long?,
        private val emit: suspend (AudioChunk) -> Unit,
    ) {
        private var inputRate = 0
        private var originUs = 0L
        private var lastEndMs = 0L
        private var resampler: PcmResampler? = null
        private var chunker: SilenceChunker = SilenceChunker()
        var hasSamples = false
            private set

        private val append: suspend (Float) -> Unit = { sample ->
            chunker.push(sample)?.let { submit(it) }
        }

        suspend fun accept(pcm: ByteBuffer, format: MediaFormat, timestampUs: Long) {
            val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            check(rate > 0 && channels > 0)
            val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            }
            val bytes = when (encoding) {
                AudioFormat.ENCODING_PCM_8BIT -> 1
                AudioFormat.ENCODING_PCM_16BIT -> 2
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
                else -> throw IOException("不支持此音频的 PCM 编码")
            }
            // Decode preroll for codec state, but keep only PCM frames within the chapter.
            val frameSize = channels * bytes
            val frames = framesInClip(timestampUs, pcm.remaining() / frameSize, rate, startUs, endUs)
            if (frames.isEmpty()) return
            pcm.position(pcm.position() + frames.first * frameSize)
            val relativeUs = (timestampUs + frames.first * 1_000_000L / rate - startUs).coerceAtLeast(0)
            val expectedUs = originUs + (resampler?.framesRead ?: 0L) * 1_000_000 / rate
            if (resampler == null || inputRate != rate || relativeUs - expectedUs > 180_000) {
                finish()
                val startMs = maxOf(lastEndMs, relativeUs / 1000)
                originUs = startMs * 1000
                inputRate = rate
                chunker = SilenceChunker(startMs)
                resampler = PcmResampler(rate)
            }
            val converter = checkNotNull(resampler)
            pcm.order(ByteOrder.LITTLE_ENDIAN)
            val coroutine = currentCoroutineContext()
            repeat(frames.last - frames.first + 1) { frame ->
                if (frame % 1024 == 0) coroutine.ensureActive()
                var sum = 0.0
                repeat(channels) {
                    sum += when (encoding) {
                        AudioFormat.ENCODING_PCM_8BIT -> ((pcm.get().toInt() and 255) - 128) / 128f
                        AudioFormat.ENCODING_PCM_16BIT -> pcm.short / 32768f
                        AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                            val low = pcm.get().toInt() and 255
                            val middle = pcm.get().toInt() and 255
                            ((pcm.get().toInt() shl 16) or (middle shl 8) or low) / 8388608f
                        }
                        AudioFormat.ENCODING_PCM_32BIT -> pcm.int / 2147483648f
                        else -> pcm.float
                    }
                }
                converter.push((sum / channels).toFloat().takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f, append)
            }
            hasSamples = true
        }

        suspend fun finish() {
            resampler?.finish(append)
            chunker.finish()?.let { submit(it) }
        }

        private suspend fun submit(chunk: AudioChunk) {
            lastEndMs = chunk.endMs
            emit(chunk)
        }
    }
}

internal fun framesInClip(timestampUs: Long, frameCount: Int, rate: Int, startUs: Long, endUs: Long?): IntRange {
    val spanUs = frameCount * 1_000_000L / rate + 1
    fun firstAt(boundaryUs: Long): Int {
        val deltaUs = (boundaryUs - timestampUs).coerceIn(0, spanUs)
        return ((deltaUs * rate + 999_999) / 1_000_000).toInt().coerceAtMost(frameCount)
    }
    return firstAt(startUs) until (endUs?.let(::firstAt) ?: frameCount)
}
