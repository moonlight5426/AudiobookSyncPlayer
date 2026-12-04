package com.listensync.audiobook.data.asr

import java.io.IOException
import kotlin.math.roundToLong
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

internal object WhisperResponse {
    fun parse(json: String, chunkStartMs: Long, chunkEndMs: Long): List<TranscriptCue> {
        val payload = try {
            Json.parseToJsonElement(json) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: throw IOException("云端返回了无效的 JSON")
        if (payload["error"]?.let { it != JsonNull } == true) throw IOException("云端服务返回了识别错误")

        val segments = when (val value = payload["segments"]) {
            null, JsonNull -> emptyList()
            is JsonArray -> value.mapNotNull { element ->
                val segment = element as? JsonObject ?: throw IOException("云端文稿分段格式无效")
                val text = segment.string("text") ?: throw IOException("云端文稿分段缺少文本")
                if (text.isBlank()) return@mapNotNull null
                val start = segment.number("start")
                val end = segment.number("end")
                if (start < 0.0 || end < start) throw IOException("云端文稿时间戳无效")
                val limit = (chunkEndMs - chunkStartMs).toDouble()
                TranscriptCue(
                    chunkStartMs + (start * 1000).coerceIn(0.0, limit).roundToLong(),
                    chunkStartMs + (end * 1000).coerceIn(0.0, limit).roundToLong(),
                    text.trim(),
                )
            }
            else -> throw IOException("云端文稿分段格式无效")
        }
        if (segments.isNotEmpty()) return segments.sortedBy(TranscriptCue::startMs)

        val text = payload.string("text")
        if (text == null && payload["segments"] !is JsonArray) {
            throw IOException("云端响应缺少文稿")
        }
        return if (text.isNullOrBlank()) emptyList() else listOf(TranscriptCue(chunkStartMs, chunkEndMs, text.trim()))
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.number(key: String): Double =
        (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite)
            ?: throw IOException("云端文稿时间戳无效")
}
