package com.listensync.audiobook.data.asr

import com.listensync.audiobook.data.network.awaitResult
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

enum class ModelMirror(val label: String) {
    AUTO("自动（国内优先）"), HF("HF-Mirror"), GITHUB("GitHub 官方"),
}

internal fun modelUrl(value: String) = value.trim().toHttpUrlOrNull()?.takeIf {
    it.username.isEmpty() && it.password.isEmpty() &&
        value.trim().startsWith("${it.scheme}://", ignoreCase = true) &&
        value.trim().substringAfter("://").firstOrNull() != '/' &&
        '@' !in value.substringAfter("://").substringBefore('/').substringBefore('?') &&
        '\\' !in value
}

private const val NAME = "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2"
private val hfHashes = mapOf(
    "tokens.txt" to "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc",
    "model.int8.onnx" to "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51",
)
private const val HF = "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main"
internal const val MODEL_BYTES = 163002883L
internal const val MODEL_SHA256 = "7d1efa2138a65b0b488df37f8b89e3d91a60676e416f515b952358d83dfd347e"

internal data class ModelEndpoint(val label: String, val url: String, val direct: Boolean = false, val official: Boolean = true)

internal fun endpoints(mirror: ModelMirror): List<ModelEndpoint> {
    val sources = linkedMapOf(
        ModelMirror.HF to HF,
        ModelMirror.GITHUB to "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$NAME",
    )
    return sources.filterKeys { mirror == ModelMirror.AUTO || mirror == it }
        .map { (key, url) -> ModelEndpoint(key.label, url, direct = key == ModelMirror.HF) }
}

internal suspend fun downloadModel(
    client: OkHttpClient, staging: File, sources: List<ModelEndpoint>,
    report: (ModelProgress) -> Unit,
) {
    val errors = mutableListOf<String>()
    val context = currentCoroutineContext()
    for ((index, source) in sources.withIndex()) {
        context.ensureActive()
        val stage = "${source.label}（${index + 1}/${sources.size}）"
        var reason = "连接失败"
        suspend fun fetch(url: String, file: File, limit: Long, pinned: Boolean = false) {
            val address = requireNotNull(modelUrl(url)) { "链接无效" }
            reason = "连接失败"
            val message = "$stage · 下载 ${file.name}"
            report(ModelProgress(message))
            client.newCall(Request.Builder().url(address).build()).awaitResult { response ->
                if (!response.isSuccessful) {
                    reason = "HTTP ${response.code}"
                    throw IOException(reason)
                }
                reason = "文件不完整或校验失败"
                val body = requireNotNull(response.body)
                val length = body.contentLength()
                if (pinned && length >= 0 && length != MODEL_BYTES) throw IOException(reason)
                val expected = if (pinned) MODEL_BYTES else length
                val digest = when {
                    pinned -> MODEL_SHA256
                    source.direct && source.official -> hfHashes.getValue(file.name)
                    else -> null
                }
                copyModelFile(body.byteStream(), file, limit, expected, digest) {
                    context.ensureActive()
                    report(ModelProgress(message, if (expected > 0) it.toFloat() / expected else null))
                }
            }
        }
        try {
            if (source.direct) {
                fetch("${source.url}/tokens.txt", staging.resolve("tokens.txt"), OfflineModelFiles.MAX_TOKENS_BYTES)
                fetch("${source.url}/model.int8.onnx", staging.resolve("model.int8.onnx"), OfflineModelFiles.MAX_ONNX_BYTES)
                OfflineModelFiles.validate(staging)
            } else {
                val archive = staging.resolve("模型.tar.bz2")
                fetch(source.url, archive, if (source.official) MODEL_BYTES else MAX_ARCHIVE, source.official)
                reason = "压缩包或模型无效"
                report(ModelProgress("$stage · 解压并校验"))
                extractModel(archive, staging)
            }
            return
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            context.ensureActive()
            staging.listFiles()?.forEach { if (!it.deleteRecursively()) throw IOException("无法清理临时模型") }
            errors += "${source.label}：${if (failure is SocketTimeoutException) "连接超时" else reason}"
        }
    }
    throw IOException(errors.joinToString("；") + "。请切换镜像、使用自定义直链或导入本地压缩包/文件夹。")
}
