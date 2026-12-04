package com.listensync.audiobook.data.asr

import android.net.Uri
import com.listensync.audiobook.data.db.TranscriptSource
import com.listensync.audiobook.data.prefs.AsrSettings
import com.listensync.audiobook.data.network.awaitResult
import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal class WhisperTranscriptionEngine(
    private val extractor: AudioChunkExtractor,
    private val client: OkHttpClient,
    private val settings: AsrSettings,
) : TranscriptionEngine {
    override val source = TranscriptSource.ASR_CLOUD
    override val label = settings.model

    override suspend fun transcribe(
        uri: Uri,
        durationMs: Long,
        clipStartMs: Long,
        clipEndMs: Long?,
        onProgress: (TranscriptionProgress) -> Unit,
    ): List<TranscriptCue> {
        val endpoint = settings.endpoint()
        val cues = mutableListOf<TranscriptCue>()
        var completed = 0f
        onProgress(TranscriptionProgress("解码音频"))
        extractor.chunks(uri, durationMs, clipStartMs, clipEndMs) {
            completed = it
            if (it < 1f) onProgress(TranscriptionProgress("解码音频", it))
        }.collect { chunk ->
            onProgress(TranscriptionProgress("上传片段并识别", completed))
            val wav = chunk.toWav()
            check(wav.size < 25_000_000)
            val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", "chunk.wav", wav.toRequestBody("audio/wav".toMediaType()))
                .addFormDataPart("model", settings.model)
                .addFormDataPart("response_format", "verbose_json")
                .addFormDataPart("timestamp_granularities[]", "segment")
                .apply {
                    if (settings.language.isNotBlank() && settings.language != "auto") {
                        addFormDataPart("language", settings.language)
                    }
                }
                .build()
            val request = Request.Builder().url(endpoint).post(multipart).apply {
                if (settings.apiKey.isNotBlank()) header("Authorization", "Bearer ${settings.apiKey}")
            }.build()
            val json = client.newCall(request).awaitResult { response ->
                if (!response.isSuccessful) {
                    when (response.code) {
                        401, 403 -> throw AsrFailure("云端 API 认证失败，请检查 API Key", fatalForBatch = true)
                        429 -> throw IOException("云端请求达到限额，请稍后重试")
                        else -> throw IOException("云端转录请求失败（HTTP ${response.code}）")
                    }
                }
                val source = response.body?.source() ?: throw IOException("云端返回空响应")
                if (source.request(2L * 1024 * 1024 + 1)) throw IOException("云端转录响应过大")
                source.readUtf8()
            }
            cues += WhisperResponse.parse(json, chunk.startMs, chunk.endMs)
        }
        return cues
    }
}
