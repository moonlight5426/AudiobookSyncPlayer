package com.listensync.audiobook.data.asr

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal val testTokens = "a 0\nb 1\n".encodeToByteArray()

internal fun onnx(type: String = "sense_voice_ctc"): ByteArray {
    val meta = byteArrayOf(10, 10) + "model_type".encodeToByteArray() +
        byteArrayOf(18, type.length.toByte()) + type.encodeToByteArray()
    return byteArrayOf(8, 7, 58, 1, 0, 114, meta.size.toByte()) + meta
}

internal fun archive(
    vararg entries: Pair<String, ByteArray>, link: Char? = null,
): ByteArray {
    val bytes = ByteArrayOutputStream()
    TarArchiveOutputStream(BZip2CompressorOutputStream(bytes)).use { tar ->
        for ((name, data) in entries) {
            tar.putArchiveEntry(TarArchiveEntry(name, true).apply { size = data.size.toLong() })
            tar.write(data)
            tar.closeArchiveEntry()
        }
        if (link != null) {
            tar.putArchiveEntry(TarArchiveEntry("unsafe", link.code.toByte()).apply { linkName = "../outside" })
            tar.closeArchiveEntry()
        }
    }
    return bytes.toByteArray()
}

class OfflineModelArchiveTest {
    @get:Rule val temporary = TemporaryFolder()
    private val tokens = "dir/tokens.txt" to testTokens
    private val model = "dir/model.int8.onnx" to onnx()

    private fun unpack(data: ByteArray) = runBlocking {
        val dir = temporary.newFolder()
        extractModel(dir.resolve("input").apply { writeBytes(data) }, dir)
        OfflineModelFiles.validate(dir)
    }

    @Test fun prefersQuantizedAndRemovesOtherCandidates() {
        val result = unpack(archive(tokens, model, "model.onnx" to onnx("paraformer")))
        assertEquals(OfflineModelKind.SENSE_VOICE, result.kind)
        assertEquals(2, result.onnx.parentFile!!.list()!!.size)
    }

    @Test fun acceptsParaformerWithCustomName() {
        assertEquals(OfflineModelKind.PARAFORMER, unpack(archive(tokens, "speech.onnx" to onnx("paraformer"))).kind)
    }

    @Test fun rejectsTraversalAndAbsoluteNames() {
        for (name in listOf("../escape", "/tmp/escape", "a/../../escape", "C:/escape")) {
            assertThrows(IllegalArgumentException::class.java) { unpack(archive(tokens, model, name to testTokens)) }
        }
    }

    @Test fun rejectsHardAndSymbolicLinks() {
        for (type in "12") assertThrows(IllegalArgumentException::class.java) { unpack(archive(tokens, model, link = type)) }
    }

    @Test fun rejectsMissingRepeatedAndInvalidFiles() {
        for (data in listOf(archive(tokens), archive(model), archive(tokens, model, tokens),
            archive(tokens, model, model), archive(tokens, "x.onnx" to onnx("other")))) {
            assertThrows(IllegalArgumentException::class.java) { unpack(data) }
        }
    }

    @Test fun rejectsTruncatedArchiveAndOversizedStream() {
        assertThrows(java.io.IOException::class.java) { unpack(archive(tokens, model).copyOf(20)) }
        assertThrows(java.io.IOException::class.java) { copyModelFile(testTokens.inputStream(), temporary.newFile(), 3) }
    }
}
