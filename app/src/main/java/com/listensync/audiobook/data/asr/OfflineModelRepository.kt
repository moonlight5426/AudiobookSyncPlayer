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
import com.listensync.audiobook.BuildConfig
import java.io.File
import java.io.IOException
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

data class ModelProgress(val stage: String, val fraction: Float? = null)

data class ModelStatus(
    val label: String? = null,
    val progress: ModelProgress? = null,
    val error: String? = null,
    val canRestore: Boolean = false,
)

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
    private var bundled = false
    private var installed: OfflineModelSource? = null
    private var cachedRecognizer: Pair<String, OfflineRecognizer>? = null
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
                    bundled = BuildConfig.HAS_BUNDLED_OFFLINE_MODEL && runCatching {
                        OfflineModelSource.available(true, context.assets.list(OfflineModelSource.Bundled.DIR).orEmpty().toList())
                    }.getOrDefault(false)
                    val external = active?.let { runCatching { OfflineModelFiles.validate(it) }.getOrNull() }
                    OfflineModelSource.select(external, bundled)
                }
                _status.update { it.copy(label = installed?.label, canRestore = bundled && installed is OfflineModelSource.External) }
            }
            initialized.complete(Unit)
        }
    }

    fun download(mirror: ModelMirror) = install("下载推荐模型") { staging, report ->
        downloadModel(client, staging, endpoints(mirror), report)
    }

    fun downloadCustom(url: String) = install("自定义直链") { staging, report ->
        requireNotNull(modelUrl(url)) { "请输入不含用户名和密码的 HTTP(S) 链接" }
        downloadModel(client, staging, listOf(ModelEndpoint("自定义直链", url, official = false)), report)
    }

    fun importArchive(uri: Uri) = install("读取模型压缩包") { staging, report ->
        val archive = staging.resolve("模型.tar.bz2")
        val coroutine = currentCoroutineContext()
        val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取压缩包")
        stream.use { input ->
            copyModelFile(input, archive, MAX_ARCHIVE) {
                coroutine.ensureActive()
                report(ModelProgress("读取模型压缩包 · ${it / 1024 / 1024} MiB"))
            }
        }
        report(ModelProgress("解压并校验模型"))
        extractModel(archive, staging)
    }

    fun restoreBundled() = changeModel("恢复内置模型") {
        useModel.withLock {
            val old = installed as? OfflineModelSource.External ?: return@withLock
            val next = OfflineModelSource.select(null, bundled) ?: return@withLock
            currentCoroutineContext().ensureActive()
            releaseRecognizer()
            index.delete()
            installed = next
            _status.update { it.copy(label = next.label, canRestore = false) }
            _revision.update { it + 1 }
            old.model.onnx.parentFile?.deleteRecursively()
        }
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
                copyModelFile(it, staging.resolve(name), sizeLimit(name), if (size > 0) size else -1) { total ->
                    coroutine.ensureActive()
                    report(ModelProgress("复制 $name", if (size > 0) (total.toDouble() / size).toFloat().coerceAtMost(1f) else null))
                }
            }
        }
    }

    fun cancelInstallation() {
        installation?.cancel()
    }

    internal suspend fun <T> withRecognizer(
        action: suspend (OfflineModelSource, OfflineRecognizer) -> T,
    ): T {
        initialized.await()
        return withContext(Dispatchers.IO) {
            useModel.withLock {
                idleRelease?.cancel()
                if (trimRequested) releaseRecognizer()
                val model = installed ?: throw AsrFailure("请在 ASR 设置中下载或导入离线模型", fatalForBatch = true)
                val key = model.key
                val cached = cachedRecognizer
                val recognizer = if (cached != null && cached.first == key) {
                    cached.second
                } else {
                    releaseRecognizer()
                    createRecognizer(model).also { cachedRecognizer = key to it }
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

    private fun createRecognizer(model: OfflineModelSource): OfflineRecognizer {
        val config = OfflineModelConfig(
            tokens = model.tokens,
            numThreads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4),
            debug = false,
        )
        val path = model.path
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
                assetManager = if (model is OfflineModelSource.Bundled) context.assets else null,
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
        changeModel(stage) {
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
                        installed = OfflineModelSource.External(validated)
                        published = true
                        _status.update { it.copy(label = validated.label, canRestore = bundled) }
                        _revision.update { it + 1 }
                        (old as? OfflineModelSource.External)?.model?.onnx?.parentFile?.deleteRecursively()
                    }
                }
            } finally {
                if (!published) staging.deleteRecursively()
            }
        }
    }

    private fun changeModel(stage: String, action: suspend () -> Unit) {
        if (installation != null) return
        _status.update { it.copy(progress = ModelProgress(stage), error = null) }
        installation = scope.launch {
            try {
                initialized.await()
                withContext(Dispatchers.IO) {
                    action()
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

    companion object {
        private const val RECOGNIZER_IDLE_MS = 120_000L
    }
}
