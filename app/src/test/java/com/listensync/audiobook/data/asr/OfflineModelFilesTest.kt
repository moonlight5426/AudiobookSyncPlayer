package com.listensync.audiobook.data.asr

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineModelFilesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun recognizesSenseVoiceAndPrefersQuantizedModel() {
        val directory = modelDirectory()
        directory.resolve("model.onnx").writeBytes(model("paraformer"))
        directory.resolve("model.int8.onnx").writeBytes(model("sense_voice_ctc"))
        val result = OfflineModelFiles.validate(directory)
        assertEquals("model.int8.onnx", result.onnx.name)
        assertEquals(OfflineModelKind.SENSE_VOICE, result.kind)
    }

    @Test
    fun recognizesChineseParaformer() {
        val directory = modelDirectory()
        directory.resolve("speech.int8.onnx").writeBytes(model("paraformer"))
        directory.resolve("silero_vad.onnx").writeBytes(model("other"))
        assertEquals(OfflineModelKind.PARAFORMER, OfflineModelFiles.validate(directory).kind)
    }

    @Test
    fun rejectsMissingTokensDuplicateIdsAndWrongModelKind() {
        val directory = temporary.newFolder()
        directory.resolve("model.onnx").writeBytes(model("zipformer"))
        assertThrows(IllegalArgumentException::class.java) { OfflineModelFiles.validate(directory) }
        directory.resolve("tokens.txt").writeText("一个 0\n另一个 0\n")
        assertThrows(IllegalArgumentException::class.java) { OfflineModelFiles.validate(directory) }
        directory.resolve("tokens.txt").writeText("<blank> 0\n好 1\n")
        assertThrows(IllegalArgumentException::class.java) { OfflineModelFiles.validate(directory) }
    }

    @Test
    fun rejectsTruncatedOnnxMetadata() {
        val directory = modelDirectory()
        directory.resolve("model.onnx").writeBytes(model("sense_voice_ctc").dropLast(1).toByteArray())
        assertThrows(IOException::class.java) { OfflineModelFiles.validate(directory) }
    }

    private fun modelDirectory(): File = temporary.newFolder().also {
        it.resolve("tokens.txt").writeText("<blank> 0\n中 1\n文 2\n")
    }

    private fun model(type: String): ByteArray {
        val metadata = byteArrayOf(10, 10) + "model_type".encodeToByteArray() +
            byteArrayOf(18, type.length.toByte()) + type.encodeToByteArray()
        return byteArrayOf(8, 7, 58, 1, 0, 114, metadata.size.toByte()) + metadata
    }
}
