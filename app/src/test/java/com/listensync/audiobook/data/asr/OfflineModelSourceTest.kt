package com.listensync.audiobook.data.asr

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineModelSourceTest {
    @Test fun requiresBundledFlagAndBothAssets() {
        val files = listOf("tokens.txt", "model.int8.onnx")
        assertFalse(OfflineModelSource.available(false, files))
        assertFalse(OfflineModelSource.available(true, files.take(1)))
        assertTrue(OfflineModelSource.available(true, files))
        assertNull(OfflineModelSource.select(null, false))
    }

    @Test fun externalWinsUntilRestored() {
        val model = OfflineModel(File("dir/model.onnx"), File("dir/tokens.txt"), OfflineModelKind.PARAFORMER)
        for (enabled in listOf(false, true)) {
            assertEquals(File("dir").absolutePath, OfflineModelSource.select(model, enabled)?.key)
        }
        val restored = OfflineModelSource.select(null, true)
        assertEquals("asset:bundled_asr_model", restored?.key)
        assertEquals("bundled_asr_model/model.int8.onnx", restored?.path)
        assertEquals("bundled_asr_model/tokens.txt", restored?.tokens)
    }
}
