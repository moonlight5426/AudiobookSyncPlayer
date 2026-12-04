package com.listensync.audiobook.data.importer

import java.io.EOFException
import java.io.IOException
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal data class EmbeddedChapter(val title: String, val clipStartMs: Long, val clipEndMs: Long) {
    val durationMs: Long get() = clipEndMs - clipStartMs
}

internal object M4bChapterParser {
    private const val MAX_ATOMS = 20_000
    private const val MAX_ENTRIES = 20_000
    private const val MAX_TITLE_BYTES = 1_024

    fun parse(bytes: ByteArray, durationMs: Long = 0): List<EmbeddedChapter> =
        parse(Reader(bytes.size.toLong()) { position, buffer ->
            buffer.put(bytes, position.toInt(), buffer.remaining())
        }, durationMs)

    /** Reads metadata and text samples by position. Audio/video payloads are skipped. */
    fun parse(
        channel: FileChannel,
        startOffset: Long = 0,
        length: Long = channel.size() - startOffset,
        durationMs: Long = 0,
    ): List<EmbeddedChapter> {
        if (startOffset < 0 || length < 0 || length > Long.MAX_VALUE - startOffset) return emptyList()
        return parse(Reader(length) { position, buffer ->
            var absolute = startOffset + position
            while (buffer.hasRemaining()) {
                val count = channel.read(buffer, absolute)
                if (count <= 0) throw EOFException()
                absolute += count
            }
        }, durationMs)
    }

    private data class Atom(val type: String, val start: Long, val end: Long)
    private data class Header(val timescale: Long, val duration: Long) {
        val durationMs: Long get() = scaleMs(duration, timescale)
    }
    private data class Marker(val startMs: Long, val title: String)

    private fun parse(reader: Reader, knownDurationMs: Long): List<EmbeddedChapter> = safely parseMovie@{
        val movie = reader.children(0, reader.length).firstOrNull { it.type == "moov" } ?: return@parseMovie emptyList()
        val children = reader.children(movie)
        val header = safely { children.first("mvhd")?.let(reader::header) }
        val duration = knownDurationMs.takeIf { it > 0 } ?: header?.durationMs ?: 0
        val nero = safely {
            val chpl = children.first("udta")?.let { reader.children(it).first("chpl") } ?: children.first("chpl")
            chpl?.let { chapters(reader.nero(it), duration) }
        }
        if (!nero.isNullOrEmpty()) return@parseMovie nero

        val tracks = children.filter { it.type == "trak" }.mapNotNull { safely { reader.children(it) } }
        val references = tracks.flatMap { track ->
            safely {
                val chap = track.first("tref")?.let { reader.children(it).first("chap") } ?: return@safely emptyList()
                val input = reader.read(chap, 0, minOf(chap.end - chap.start, MAX_ENTRIES * 4L).toInt())
                List(input.remaining() / 4) { input.u32() }
            }.orEmpty()
        }.toSet()
        for (track in tracks) {
            val result = safely {
                val tkhd = track.first("tkhd") ?: return@safely emptyList()
                val version = reader.read(tkhd, 0, 1).u8()
                val trackId = reader.read(tkhd, if (version == 1) 20 else 12, 4).u32()
                if (trackId == 0L || trackId !in references) return@safely emptyList()
                reader.quickTime(track, header, duration)
            }
            if (!result.isNullOrEmpty()) return@parseMovie result
        }
        emptyList()
    }.orEmpty()

    private fun Reader.nero(atom: Atom): List<Marker> {
        // Nero v0 stores the count after the full-box header. v1 adds a reserved word.
        val input = read(atom, 0, minOf(atom.end - atom.start, 9L + 255 * (9 + 255)).toInt())
        val version = input.int ushr 24
        require(version in 0..1)
        if (version == 1) input.int
        return List(input.u8()) {
            val time = input.long
            val title = input.text(input.u8())
            Marker(if (time < 0) -1 else time / 10_000, title)
        }
    }

    private data class TimeRun(val count: Int, val delta: Long)
    private data class ChunkRun(val first: Int, val samples: Int)
    private data class Edit(val movieStartMs: Long = 0, val mediaStartMs: Long = 0, val durationMs: Long? = null)

    private fun Reader.quickTime(track: List<Atom>, movie: Header?, duration: Long): List<EmbeddedChapter> {
        val media = children(track.required("mdia"))
        val handler = media.first("hdlr")?.let { read(it, 8, 4).text(4, Charsets.ISO_8859_1) }
        if (handler != null && handler !in setOf("text", "tx3g", "sbtl", "subt")) return emptyList()
        val header = header(media.required("mdhd"))
        val tables = children(children(media.required("minf")).required("stbl"))
        val edit = track.first("edts")?.let { children(it).first("elst") }
            ?.let { edit(it, movie?.timescale ?: header.timescale, header.timescale) } ?: Edit()

        val timing = table(tables.required("stts"), 8) { TimeRun(it.count(), it.u32()) }
        val chunks = tables.first("co64")?.let { table(it, 8) { row -> row.long } }
            ?: table(tables.required("stco"), 4) { it.u32() }
        val mapping = table(tables.required("stsc"), 12) {
            val entry = ChunkRun(it.count(), it.count())
            it.u32() // Sample description index.
            entry
        }
        require(mapping.firstOrNull()?.first == 1 && mapping.last().first <= chunks.size)
        require(mapping.all { it.samples > 0 } && mapping.zipWithNext().all { (a, b) -> a.first < b.first })

        val sizeAtom = tables.required("stsz")
        val sizeHeader = read(sizeAtom, 4, 8)
        val fixedSize = sizeHeader.u32()
        val sampleCount = sizeHeader.count()
        require(timing.sumOf { it.count } == sampleCount && timing.all { it.count > 0 })
        if (sampleCount == 0) return emptyList()
        val sizes = if (fixedSize == 0L) read(sizeAtom, 12, sampleCount * 4) else null
        val markers = ArrayList<Marker>(sampleCount)
        var chunkRun = 0
        var timeRun = 0
        var remainingInRun = timing.first().count
        var ticks = 0L
        var samplesRead = 0
        for ((index, offset) in chunks.withIndex()) {
            if (mapping.getOrNull(chunkRun + 1)?.first == index + 1) chunkRun++
            var position = offset
            repeat(mapping[chunkRun].samples) {
                require(samplesRead < sampleCount)
                val size = sizes?.u32() ?: fixedSize
                require(position >= 0 && size <= length - position)
                val delta = timing[timeRun].delta
                val start = scaleMs(ticks, header.timescale)
                ticks += delta
                if (--remainingInRun == 0 && timeRun + 1 < timing.size) {
                    remainingInRun = timing[++timeRun].count
                }
                if (delta > 0 && size >= 2 && scaleMs(ticks, header.timescale) > edit.mediaStartMs) {
                    val relative = (start - edit.mediaStartMs).coerceAtLeast(0)
                    if (edit.durationMs == null || relative < edit.durationMs) {
                        val titleLength = read(position, 2).short.toInt() and 0xffff
                        if (titleLength <= size - 2) {
                            val bytes = titleLength.coerceAtMost(MAX_TITLE_BYTES)
                            val title = read(position + 2, bytes).text(bytes)
                            markers += Marker(edit.movieStartMs + relative, title)
                        }
                    }
                }
                position += size
                samplesRead++
            }
        }
        require(samplesRead == sampleCount)
        val textEnd = edit.movieStartMs + (edit.durationMs
            ?: (scaleMs(ticks, header.timescale) - edit.mediaStartMs).coerceAtLeast(0))
        return chapters(markers, duration.takeIf { it > 0 } ?: textEnd)
    }

    /** A chapter track can be shifted by an empty edit and trimmed to a single media segment. */
    private fun Reader.edit(atom: Atom, movieScale: Long, mediaScale: Long): Edit {
        val version = read(atom, 0, 1).u8()
        require(version in 0..1)
        val edits = table(atom, if (version == 1) 20 else 12) {
            val duration = if (version == 1) it.long else it.u32()
            val mediaTime = if (version == 1) it.long else it.int.toLong()
            require(duration >= 0 && mediaTime >= -1 && it.int == 0x00010000)
            duration to mediaTime
        }
        val empty = edits.takeWhile { it.second == -1L }
        val (length, start) = edits.drop(empty.size).singleOrNull() ?: return Edit()
        require(start >= 0)
        return Edit(scaleMs(empty.sumOf { it.first }, movieScale), scaleMs(start, mediaScale), scaleMs(length, movieScale))
    }

    private fun chapters(markers: List<Marker>, durationMs: Long): List<EmbeddedChapter> {
        val sorted = markers.filter { it.startMs in 0 until durationMs }.sortedBy(Marker::startMs)
            .distinctBy(Marker::startMs)
        return sorted.mapIndexed { index, marker ->
            EmbeddedChapter(
                marker.title.ifBlank { "第 ${index + 1} 章" },
                marker.startMs,
                sorted.getOrNull(index + 1)?.startMs ?: durationMs,
            )
        }
    }

    private class Reader(val length: Long, private val fill: (Long, ByteBuffer) -> Unit) {
        fun read(position: Long, size: Int): ByteBuffer {
            require(position >= 0 && size >= 0 && size <= length - position)
            return ByteBuffer.allocate(size).apply { fill(position, this); flip() }
        }

        fun read(atom: Atom, offset: Int, size: Int): ByteBuffer {
            require(offset >= 0 && size >= 0 && offset.toLong() + size <= atom.end - atom.start)
            return read(atom.start + offset, size)
        }

        fun children(parent: Atom) = children(parent.start, parent.end)

        fun children(start: Long, end: Long): List<Atom> = buildList {
            var position = start
            while (end - position >= 8) {
                require(size < MAX_ATOMS)
                val header = read(position, 8)
                val size32 = header.u32()
                val type = header.text(4, Charsets.ISO_8859_1)
                val headerSize = if (size32 == 1L) 16 else 8
                require(end - position >= headerSize)
                val size = when (size32) {
                    0L -> end - position
                    1L -> read(position + 8, 8).long
                    else -> size32
                }
                require(size >= headerSize && size <= end - position)
                add(Atom(type, position + headerSize, position + size))
                position += size
            }
            // Some QuickTime containers end their child list with a four-byte zero.
            require(position == end || end - position == 4L && read(position, 4).int == 0)
        }

        fun header(atom: Atom): Header {
            val version = read(atom, 0, 1).u8()
            require(version in 0..1)
            val input = if (version == 1) read(atom, 20, 12) else read(atom, 12, 8)
            val timescale = input.u32()
            val duration = if (version == 1) input.long else input.u32().takeUnless { it == 0xffffffffL } ?: 0
            require(timescale > 0)
            return Header(timescale, duration.coerceAtLeast(0))
        }

        fun <T> table(atom: Atom, rowSize: Int, row: (ByteBuffer) -> T): List<T> {
            val count = read(atom, 4, 4).count()
            val entries = read(atom, 8, count * rowSize)
            return List(count) { row(entries) }
        }
    }

    private fun List<Atom>.first(type: String) = firstOrNull { it.type == type }
    private fun List<Atom>.required(type: String) = requireNotNull(first(type))

    private fun ByteBuffer.u8() = get().toInt() and 0xff
    private fun ByteBuffer.u32() = int.toLong() and 0xffffffffL
    private fun ByteBuffer.count() = int.also { require(it in 0..MAX_ENTRIES) }
    private fun ByteBuffer.text(length: Int, charset: java.nio.charset.Charset? = null): String {
        require(length <= remaining())
        val bytes = ByteArray(length).also { get(it) }
        val bom = bytes.size >= 2 && ((bytes[0].toInt() == -2 && bytes[1].toInt() == -1) ||
            (bytes[0].toInt() == -1 && bytes[1].toInt() == -2))
        return bytes.toString(charset ?: if (bom) Charsets.UTF_16 else Charsets.UTF_8)
            .trim { it == '\u0000' || it == '\uFEFF' || it.isWhitespace() }
    }

    private fun scaleMs(value: Long, timescale: Long): Long {
        val seconds = value / timescale
        require(seconds <= (Long.MAX_VALUE - 999) / 1000)
        return seconds * 1000 + value % timescale * 1000 / timescale
    }

    private inline fun <T> safely(action: () -> T): T? = try {
        action()
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: BufferUnderflowException) {
        null
    }
}
