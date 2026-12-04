package com.listensync.audiobook.data.asr

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.AtomicFile
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.listensync.audiobook.data.network.awaitResult
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

data class ModelProgress(val stage: String, val fraction: Float? = null)

data class ModelStatus(val label: String? = null, val progress: ModelProgress? = null, val error: String? = null)

class OfflineModelRepository(
    private val context: Context,
    private val scope: CoroutineScope,
    private val client: OkHttpClient,
) {
    private val root = context.filesDir.resolve("asr_models")
    private val index = AtomicFile(root.resolve("active_model"))
    private val useModel = Mutex()
    private val initialized = CompletableDeferred<Unit>()
    private val _status = MutableStateFlow(ModelStatus())
    val status = _status.asStateFlow()
    private val _revision = MutableStateFlow(0)
    val revision = _revision.asStateFlow()
    private var installed: OfflineModel? = null
    private var cachedRecognizer: Pair<File, OfflineRecognizer>? = null
    private var idleRelease: Job? = null
    @Volatile private var trimRequested = false
    private var installation: Job? = null

    init {
        scope.launch {
            useModel.withLock {
                installed = withContext(Dispatchers.IO) {
                    val id = runCatching { index.readFully().decodeToString() }.getOrNull()
                        ?.takeIf { it.startsWith("model-") && it == File(it).name }
                    val active = id?.let(root::resolve)
                    root.listFiles()?.filter { it.name.startsWith("model-") && it != active }
                        ?.forEach(File::deleteRecursively)
                    active?.let { runCatching { OfflineModelFiles.validate(it) }.getOrNull() }
                }
                _status.update { it.copy(label = installed?.label) }
            }
            initialized.complete(Unit)
        }
    }

    fun download() = install("下载推荐模型") { staging, report ->
        val archive = staging.resolve("sensevoice.tar.bz2")
        val request = Request.Builder().url(MODEL_URL).build()
        client.newCall(request).awaitResult { response ->
            if (!response.isSuccessful) throw IOException("模型下载失败（HTTP ${response.code}）")
            val input = response.body?.byteStream() ?: throw IOException("模型下载响应为空")
            val digest = MessageDigest.getInstance("SHA-256")
            val count = copy(
                input, archive, MODEL_BYTES,
                onBytes = { bytes, size -> digest.update(bytes, 0, size) },
                onProgress = { total -> report(ModelProgress("下载推荐模型", (total.toDouble() / MODEL_BYTES).toFloat())) },
            )
            val matches = MessageDigest.isEqual(digest.digest(), MODEL_SHA256.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            if (count != MODEL_BYTES || !matches) throw IOException("模型下载不完整或校验失败")
        }

        report(ModelProgress("解压并校验模型"))
        val coroutine = currentCoroutineContext()
        val expected = setOf(OfflineModelFiles.TOKENS_NAME, "model.int8.onnx")
        val copied = mutableSetOf<String>()
        archive.inputStream().buffered().use { compressed ->
            TarArchiveInputStream(BZip2CompressorInputStream(compressed)).use { tar ->
                while (true) {
                    coroutine.ensureActive()
                    val entry = tar.nextEntry ?: break
                    val name = entry.name.substringAfterLast('/')
                    if (name !in expected) continue
                    if (!entry.isFile || entry.isLink || entry.isSymbolicLink || !copied.add(name)) {
                        throw IOException("模型归档结构无效")
                    }
                    val count = copy(tar, staging.resolve(name), sizeLimit(name), onProgress = { coroutine.ensureActive() })
                    if (count != entry.size) throw IOException("模型归档中的文件不完整")
                }
            }
        }
        if (copied != expected) throw IOException("模型归档缺少必要文件")
        archive.delete()
    }

    fun import(tree: Uri) = install("读取模型文件夹") { staging, report ->
        val files = modelDocuments(tree)
        val model = OfflineModelFiles.modelName(files.keys) ?: throw IOException("模型目录缺少 .onnx 文件")
        val coroutine = currentCoroutineContext()
        for (name in listOf(OfflineModelFiles.TOKENS_NAME, model)) {
            val document = files[name] ?: throw IOException("模型目录缺少 $name")
            val (uri, size) = document
            report(ModelProgress("复制 $name", if (size > 0) 0f else null))
            val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取 $name")
            stream.use {
                val copied = copy(it, staging.resolve(name), sizeLimit(name), onProgress = { total ->
                    coroutine.ensureActive()
                    report(ModelProgress("复制 $name", if (size > 0) (total.toDouble() / size).toFloat().coerceAtMost(1f) else null))
                })
                if (size > 0 && copied != size) throw IOException("$name 复制不完整")
            }
        }
    }

    fun cancelInstallation() {
        installation?.cancel()
    }

    internal suspend fun <T> withRecognizer(
        action: suspend (OfflineModel, OfflineRecognizer) -> T,
    ): T {
        initialized.await()
        return withContext(Dispatchers.IO) {
            useModel.withLock {
                idleRelease?.cancel()
                if (trimRequested) releaseRecognizer()
                val model = installed ?: throw AsrFailure("请在 ASR 设置中下载或导入离线模型", fatalForBatch = true)
                val directory = model.onnx.parentFile
                val cached = cachedRecognizer
                val recognizer = if (cached != null && cached.first == directory) {
                    cached.second
                } else {
                    releaseRecognizer()
                    createRecognizer(model).also { cachedRecognizer = requireNotNull(directory) to it }
                }
                try {
                    action(model, recognizer)
                } finally {
                    if (trimRequested) releaseRecognizer()
                    else idleRelease = scope.launch(Dispatchers.IO) {
                        delay(RECOGNIZER_IDLE_MS)
                        useModel.withLock { releaseRecognizer() }
                    }
                }
            }
        }
    }

    fun trimRecognizer() {
        trimRequested = true
        scope.launch(Dispatchers.IO) {
            useModel.withLock {
                if (trimRequested) releaseRecognizer()
            }
        }
    }

    // All native recognizer access, including release, holds useModel.
    private fun releaseRecognizer() {
        val cached = cachedRecognizer
        cachedRecognizer = null
        idleRelease?.cancel()
        idleRelease = null
        trimRequested = false
        cached?.second?.release()
    }

    private fun createRecognizer(model: OfflineModel): OfflineRecognizer {
        val config = OfflineModelConfig(
            tokens = model.tokens.absolutePath,
            numThreads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4),
            debug = false,
        )
        val path = model.onnx.absolutePath
        when (model.kind) {
            OfflineModelKind.SENSE_VOICE -> config.senseVoice = OfflineSenseVoiceModelConfig(
                model = path, language = "auto", useInverseTextNormalization = true,
            )
            OfflineModelKind.PARAFORMER -> {
                config.paraformer = OfflineParaformerModelConfig(model = path)
                config.modelType = "paraformer"
            }
        }
        return try {
            OfflineRecognizer(
                assetManager = null,
                config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = ASR_SAMPLE_RATE, featureDim = 80),
                    modelConfig = config,
                ),
            )
        } catch (error: LinkageError) {
            throw AsrFailure("设备无法加载 sherpa-onnx 本地库", error, fatalForBatch = true)
        }
    }

    private fun install(stage: String, work: suspend (File, (ModelProgress) -> Unit) -> Unit) {
        if (installation != null) return
        _status.update { it.copy(progress = ModelProgress(stage), error = null) }
        installation = scope.launch {
            try {
                initialized.await()
                withContext(Dispatchers.IO) {
                    val staging = root.resolve("model-${UUID.randomUUID()}")
                    if (!staging.mkdirs()) throw IOException("无法创建模型目录")
                    var published = false
                    try {
                        work(staging) { progress -> _status.update { it.copy(progress = progress) } }
                        val validated = OfflineModelFiles.validate(staging)
                        _status.update { it.copy(progress = ModelProgress("正在启用模型")) }
                        useModel.withLock {
                            currentCoroutineContext().ensureActive()
                            withContext(NonCancellable) {
                                val output = index.startWrite()
                                try {
                                    output.write(staging.name.encodeToByteArray())
                                    index.finishWrite(output)
                                } catch (error: Exception) {
                                    index.failWrite(output)
                                    throw error
                                }
                                val old = installed
                                releaseRecognizer()
                                installed = validated
                                published = true
                                _status.update { it.copy(label = validated.label) }
                                _revision.update { it + 1 }
                                old?.onnx?.parentFile?.deleteRecursively()
                            }
                        }
                    } finally {
                        if (!published) staging.deleteRecursively()
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _status.update { it.copy(error = error.message ?: "无法准备离线模型") }
            } finally {
                _status.update { it.copy(progress = null) }
                installation = null
            }
        }
    }

    private fun modelDocuments(tree: Uri): Map<String, Pair<Uri, Long>> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE,
        )
        return context.contentResolver.query(children, columns, null, null, null)?.use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    if (cursor.getString(2) == Document.MIME_TYPE_DIR) continue
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1)?.takeIf { it == File(it).name && it != "." && it != ".." } ?: continue
                    put(name, DocumentsContract.buildDocumentUriUsingTree(tree, id) to cursor.getLong(3))
                }
            }
        } ?: throw IOException("无法读取模型文件夹")
    }

    private fun sizeLimit(name: String) = if (name == OfflineModelFiles.TOKENS_NAME) {
        OfflineModelFiles.MAX_TOKENS_BYTES
    } else {
        OfflineModelFiles.MAX_ONNX_BYTES
    }

    private fun copy(
        source: InputStream,
        target: File,
        limit: Long,
        onBytes: (ByteArray, Int) -> Unit = { _, _ -> },
        onProgress: (Long) -> Unit,
    ): Long {
        val buffer = ByteArray(128 * 1024)
        var total = 0L
        target.outputStream().use { output ->
            while (true) {
                val size = source.read(buffer)
                if (size < 0) break
                total += size
                if (total > limit) throw IOException("模型文件大小超出限制")
                output.write(buffer, 0, size)
                onBytes(buffer, size)
                onProgress(total)
            }
        }
        return total
    }

    companion object {
        private const val RECOGNIZER_IDLE_MS = 120_000L
        private const val MODEL_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2"
        private const val MODEL_SHA256 = "7d1efa2138a65b0b488df37f8b89e3d91a60676e416f515b952358d83dfd347e"
        private const val MODEL_BYTES = 163002883L
    }
}
