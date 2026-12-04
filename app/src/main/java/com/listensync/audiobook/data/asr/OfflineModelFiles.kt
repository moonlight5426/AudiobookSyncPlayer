package com.listensync.audiobook.data.asr

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

internal enum class OfflineModelKind(val label: String) {
    SENSE_VOICE("SenseVoice"),
    PARAFORMER("Paraformer"),
}

internal data class OfflineModel(val onnx: File, val tokens: File, val kind: OfflineModelKind) {
    val label: String get() = "sherpa-onnx / ${kind.label}"
}

internal object OfflineModelFiles {
    const val TOKENS_NAME = "tokens.txt"
    const val MAX_TOKENS_BYTES = 8L * 1024 * 1024
    const val MAX_ONNX_BYTES = 1400L * 1024 * 1024

    fun modelName(names: Collection<String>): String? {
        val candidates = names.filter { it.endsWith(".onnx", ignoreCase = true) }
            .filterNot { it.startsWith("vad", true) || it.startsWith("silero", true) }
        return candidates.firstOrNull { it.equals("model.int8.onnx", true) }
            ?: candidates.firstOrNull { it.equals("model.onnx", true) }
            ?: candidates.sortedWith(compareBy<String> { !it.endsWith(".int8.onnx", true) }.thenBy { it })
                .firstOrNull()
    }

    fun validate(directory: File): OfflineModel {
        val tokens = directory.resolve(TOKENS_NAME)
        require(tokens.isFile && tokens.length() in 1..MAX_TOKENS_BYTES) { "模型目录缺少有效的 tokens.txt" }
        val ids = mutableSetOf<Int>()
        tokens.useLines { lines ->
            lines.filter(String::isNotBlank).forEach { line ->
                val entry = line.trimEnd()
                val separator = entry.indexOfLast(Char::isWhitespace)
                val id = if (separator > 0) entry.substring(separator + 1).toIntOrNull() else null
                require(id != null && id in 0..1_000_000 && ids.add(id)) { "tokens.txt 格式无效" }
            }
        }
        require(0 in ids && ids.size > 1) { "tokens.txt 缺少有效的词表编号" }

        val model = modelName(directory.listFiles()?.filter { it.isFile }?.map(File::getName).orEmpty())
            ?.let(directory::resolve) ?: throw IllegalArgumentException("模型目录缺少 .onnx 文件")
        require(model.length() in 1..MAX_ONNX_BYTES) { "ONNX 模型文件大小无效" }
        return OfflineModel(model, tokens, identify(model))
    }

    private fun identify(model: File): OfflineModelKind {
        var hasGraph = false
        var kind: OfflineModelKind? = null
        RandomAccessFile(model, "r").use { file ->
            while (file.filePointer < file.length()) {
                val tag = varint(file::read)
                if (tag <= 0) throw IOException("ONNX 模型结构无效")
                when ((tag and 7).toInt()) {
                    0 -> varint(file::read)
                    1 -> skip(file, 8)
                    2 -> {
                        val bytes = varint(file::read)
                        when {
                            tag == 114L && bytes in 1..16_384 -> {
                                val entry = ByteArray(bytes.toInt())
                                file.readFully(entry)
                                kind = metadataKind(entry) ?: kind
                            }
                            else -> {
                                if (tag == 58L && bytes > 0) hasGraph = true
                                skip(file, bytes)
                            }
                        }
                    }
                    5 -> skip(file, 4)
                    else -> throw IOException("ONNX 模型结构无效")
                }
            }
        }
        require(hasGraph) { "ONNX 文件缺少模型图" }
        return requireNotNull(kind) { "请选择 sherpa-onnx 导出的 SenseVoice 或 Paraformer 模型" }
    }

    private fun metadataKind(entry: ByteArray): OfflineModelKind? {
        val input = ByteArrayInputStream(entry)
        var key = ""
        var value = ""
        while (input.available() > 0) {
            val tag = varint(input::read)
            if (tag != 10L && tag != 18L) return null
            val length = varint(input::read)
            if (length !in 0..input.available().toLong()) throw IOException("ONNX 模型元数据不完整")
            val field = ByteArray(length.toInt())
            if (field.isNotEmpty()) input.read(field)
            if (tag == 10L) key = field.decodeToString() else value = field.decodeToString()
        }
        if (key != "model_type") return null
        val type = value.lowercase().replace("_", "").replace("-", "")
        return when {
            type.startsWith("sensevoice") -> OfflineModelKind.SENSE_VOICE
            type.startsWith("paraformer") -> OfflineModelKind.PARAFORMER
            else -> null
        }
    }

    private fun skip(input: RandomAccessFile, bytes: Long) {
        if (bytes !in 0..(input.length() - input.filePointer)) throw IOException("ONNX 文件不完整")
        input.seek(input.filePointer + bytes)
    }

    private fun varint(read: () -> Int): Long {
        var result = 0L
        for (shift in 0..56 step 7) {
            val next = read()
            if (next == -1) throw IOException("ONNX 文件不完整")
            result = result or ((next and 127).toLong() shl shift)
            if (next and 128 == 0) return result
        }
        throw IOException("ONNX 模型结构无效")
    }
}
