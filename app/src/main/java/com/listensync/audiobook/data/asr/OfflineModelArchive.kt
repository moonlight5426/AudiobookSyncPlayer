package com.listensync.audiobook.data.asr

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

internal const val MAX_ARCHIVE = 600L * 1024 * 1024

internal fun copyModelFile(
    input: InputStream, file: File, limit: Long, expected: Long = -1,
    sha256: String? = null, progress: (Long) -> Unit = {},
) {
    if (expected > limit) throw IOException("模型文件过大")
    val digest = sha256?.let { MessageDigest.getInstance("SHA-256") }
    val buffer = ByteArray(128 * 1024)
    var total = 0L
    file.outputStream().use { output ->
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > limit) throw IOException("模型文件过大")
            output.write(buffer, 0, n)
            digest?.update(buffer, 0, n)
            progress(total)
        }
    }
    if (total == 0L || expected >= 0 && expected != total) throw IOException("模型文件不完整")
    if (sha256 != null) {
        val hash = sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        if (!MessageDigest.isEqual(requireNotNull(digest).digest(), hash)) throw IOException("SHA-256 校验失败")
    }
}

internal suspend fun extractModel(archive: File, staging: File) {
    require(archive.length() in 1..MAX_ARCHIVE) { "压缩包大小无效" }
    val context = currentCoroutineContext()
    val names = mutableSetOf<String>()
    var total = 0L
    var count = 0
    val compressed = BZip2CompressorInputStream(archive.inputStream().buffered())
    TarArchiveInputStream(compressed).use { tar ->
        while (true) {
            context.ensureActive()
            val entry = tar.nextEntry ?: break
            val path = entry.name
            require(++count <= 4096 && !path.startsWith('/') && '\\' !in path && ':' !in path &&
                ".." !in path.split('/') && !entry.isLink && !entry.isSymbolicLink && !entry.isSparse
            ) { "压缩包包含不安全的路径或链接" }
            require(entry.size in 0..(2L * 1024 * 1024 * 1024 - total)) { "解压内容过大" }
            total += entry.size
            if (entry.isDirectory) continue
            val name = path.substringAfterLast('/')
            val limit = when {
                name == OfflineModelFiles.TOKENS_NAME -> OfflineModelFiles.MAX_TOKENS_BYTES
                name.endsWith(".onnx", true) -> OfflineModelFiles.MAX_ONNX_BYTES
                else -> continue
            }
            require(entry.isFile && names.add(name.lowercase())) { "压缩包包含重复或无效模型文件" }
            copyModelFile(tar, staging.resolve(name), limit, entry.size) { context.ensureActive() }
        }
        // Read through the bzip2 footer so truncation after the last tar entry fails too.
        val buffer = ByteArray(8192)
        var padding = 0
        while (true) {
            context.ensureActive()
            val n = compressed.read(buffer)
            if (n < 0) break
            padding += n
            require(padding <= 1024 * 1024) { "压缩包尾部数据过大" }
        }
    }
    val model = OfflineModelFiles.validate(staging)
    staging.listFiles()?.filter { it != model.tokens && it != model.onnx && it != archive }?.forEach { it.delete() }
    archive.delete()
}
