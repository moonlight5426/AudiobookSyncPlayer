package com.listensync.audiobook.data.importer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import com.listensync.audiobook.R
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

internal data class AudioMetadata(
    val durationMs: Long = 0,
    val title: String? = null,
    val album: String? = null,
    val artist: String? = null,
    val artwork: ByteArray? = null,
)

internal class AudioMetadataReader(private val context: Context) {
    fun read(uri: Uri, readArtwork: Boolean): AudioMetadata {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            AudioMetadata(
                durationMs = retriever.text(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
                title = retriever.text(MediaMetadataRetriever.METADATA_KEY_TITLE),
                album = retriever.text(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                artist = retriever.text(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?: retriever.text(MediaMetadataRetriever.METADATA_KEY_AUTHOR)
                    ?: retriever.text(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                artwork = if (readArtwork) retriever.embeddedPicture?.let(ArtworkFiles::compress) else null,
            )
        } catch (_: IllegalArgumentException) {
            AudioMetadata()
        } catch (_: IllegalStateException) {
            AudioMetadata()
        } finally {
            retriever.release()
        }
    }

    private fun MediaMetadataRetriever.text(key: Int): String? =
        extractMetadata(key)?.trim()?.takeIf(String::isNotEmpty)
}

class ArtworkFiles(private val context: Context) {
    private val placeholder by lazy {
        val bitmap = createBitmap(256, 256)
        val cover = checkNotNull(ContextCompat.getDrawable(context, R.drawable.ic_cover_placeholder))
        cover.setBounds(0, 0, bitmap.width, bitmap.height)
        cover.draw(Canvas(bitmap))
        val result = encode(bitmap, 84)
        bitmap.recycle()
        result
    }

    fun file(bookId: String) = context.filesDir.resolve("covers").resolve("$bookId.jpg")

    fun write(bookId: String, artwork: ByteArray) {
        val target = file(bookId)
        target.parentFile?.mkdirs()
        target.writeBytes(artwork)
    }

    fun readForSession(bookId: String, hasArtwork: Boolean): ByteArray =
        if (hasArtwork) file(bookId).takeIf { it.isFile }
            ?.let { runCatching { it.readBytes() }.getOrNull() } ?: placeholder
        else placeholder

    companion object {
        private const val MAX_SIDE = 512
        private const val MAX_BYTES = 96 * 1024

        internal fun compress(bytes: ByteArray): ByteArray? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val largest = maxOf(bounds.outWidth, bounds.outHeight)
            if (largest <= 0) return null

            val options = BitmapFactory.Options().apply {
                inSampleSize = 1
                while (largest / inSampleSize >= MAX_SIDE * 2) inSampleSize *= 2
            }
            var bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
            try {
                if (maxOf(bitmap.width, bitmap.height) > MAX_SIDE) {
                    val scaled = scaled(bitmap, MAX_SIDE)
                    bitmap.recycle()
                    bitmap = scaled
                }
                for (quality in listOf(88, 76, 62, 48)) {
                    val encoded = encode(bitmap, quality)
                    if (encoded.size <= MAX_BYTES) return encoded
                }
                val smaller = scaled(bitmap, 256)
                return try {
                    encode(smaller, 62).takeIf { it.size <= MAX_BYTES }
                } finally {
                    if (smaller !== bitmap) smaller.recycle()
                }
            } finally {
                bitmap.recycle()
            }
        }

        private fun scaled(bitmap: Bitmap, limit: Int): Bitmap {
            val ratio = limit.toFloat() / maxOf(bitmap.width, bitmap.height)
            return bitmap.scale(
                (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
                (bitmap.height * ratio).roundToInt().coerceAtLeast(1),
            )
        }

        private fun encode(bitmap: Bitmap, quality: Int): ByteArray =
            ByteArrayOutputStream().apply { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, this) }
                .toByteArray()
    }
}
