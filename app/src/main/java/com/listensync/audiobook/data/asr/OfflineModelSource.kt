package com.listensync.audiobook.data.asr

internal sealed interface OfflineModelSource {
    val key: String
    val tokens: String
    val path: String
    val kind: OfflineModelKind
    val label: String

    data class External(val model: OfflineModel) : OfflineModelSource {
        override val key = requireNotNull(model.onnx.parentFile).absolutePath
        override val tokens = model.tokens.absolutePath
        override val path = model.onnx.absolutePath
        override val kind = model.kind
        override val label = model.label
    }

    data object Bundled : OfflineModelSource {
        const val DIR = "bundled_asr_model"
        override val key = "asset:$DIR"
        override val tokens = "$DIR/tokens.txt"
        override val path = "$DIR/model.int8.onnx"
        override val kind = OfflineModelKind.SENSE_VOICE
        override val label = "内置模型 · sherpa-onnx / SenseVoice"
    }

    companion object {
        fun available(enabled: Boolean, files: Collection<String>) =
            enabled && files.containsAll(listOf("tokens.txt", "model.int8.onnx"))

        fun select(external: OfflineModel?, bundled: Boolean): OfflineModelSource? =
            external?.let { External(it) } ?: Bundled.takeIf { bundled }
    }
}
