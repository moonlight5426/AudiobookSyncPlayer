package com.listensync.audiobook.data.asr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal object AsrCueJson {
    fun encode(cues: List<TranscriptCue>): String = JsonArray(cues.map { cue ->
        buildJsonObject {
            put("startMs", cue.startMs)
            put("endMs", cue.endMs)
            put("text", cue.text)
        }
    }).toString()

    fun decode(raw: String): List<TranscriptCue> = Json.parseToJsonElement(raw).jsonArray.map { element ->
        val cue = element.jsonObject
        val start = requireNotNull(cue["startMs"]?.jsonPrimitive?.longOrNull)
        val end = requireNotNull(cue["endMs"]?.jsonPrimitive?.longOrNull)
        require(start in 0..end)
        TranscriptCue(start, end, requireNotNull(cue["text"]?.jsonPrimitive?.contentOrNull))
    }
}
