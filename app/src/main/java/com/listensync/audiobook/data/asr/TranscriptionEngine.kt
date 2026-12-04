package com.listensync.audiobook.data.asr

import android.net.Uri
import com.listensync.audiobook.data.db.TranscriptSource

data class TranscriptCue(val startMs: Long, val endMs: Long, val text: String)

data class TranscriptionProgress(val stage: String, val fraction: Float = 0f)

interface TranscriptionEngine {
    val source: TranscriptSource
    val label: String

    suspend fun transcribe(
        uri: Uri,
        durationMs: Long,
        clipStartMs: Long = 0,
        clipEndMs: Long? = null,
        onProgress: (TranscriptionProgress) -> Unit,
    ): List<TranscriptCue>
}
