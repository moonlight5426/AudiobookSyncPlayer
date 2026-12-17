package com.listensync.audiobook.data.asr

import android.net.Uri
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.listensync.audiobook.data.db.TranscriptSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class SherpaTranscriptionEngine(
    private val extractor: AudioChunkExtractor,
    model: OfflineModelSource,
    private val recognizer: OfflineRecognizer,
) : TranscriptionEngine {
    override val source = TranscriptSource.ASR_OFFLINE
    override val label = model.label

    override suspend fun transcribe(
        uri: Uri,
        durationMs: Long,
        clipStartMs: Long,
        clipEndMs: Long?,
        onProgress: (TranscriptionProgress) -> Unit,
    ): List<TranscriptCue> {
        val cues = mutableListOf<TranscriptCue>()
        var completed = 0f
        extractor.chunks(uri, durationMs, clipStartMs, clipEndMs) {
            completed = it
            if (it < 1f) onProgress(TranscriptionProgress("解码音频", it))
        }.collect { chunk ->
            onProgress(TranscriptionProgress("离线识别", completed))
            currentCoroutineContext().ensureActive()
            val stream = recognizer.createStream()
            try {
                stream.acceptWaveform(chunk.samples, ASR_SAMPLE_RATE)
                recognizer.decode(stream)
                currentCoroutineContext().ensureActive()
                val result = recognizer.getResult(stream)
                cues += OfflineCues.fromText(result.text, result.tokens, result.timestamps, chunk.startMs, chunk.endMs)
            } finally {
                stream.release()
            }
        }
        return cues
    }
}
