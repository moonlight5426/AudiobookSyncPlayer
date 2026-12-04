package com.listensync.audiobook.data.novel

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.nio.file.Files
import java.util.zip.ZipInputStream
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import org.xmlpull.v1.XmlPullParserException

object EpubNovelParser {
    private const val ENTRY_LIMIT = 24 * 1024 * 1024
    private const val XML_LIMIT = 5 * 1024 * 1024
    private const val TOTAL_LIMIT = 128L * 1024 * 1024
    private const val ENTRY_COUNT_LIMIT = 8000

    fun parse(
        input: InputStream,
        fallbackTitle: String,
        cacheDirectory: File,
        checkCancelled: () -> Unit = {},
    ): ParsedNovel {
        val staging = Files.createTempDirectory(cacheDirectory.toPath(), "epub-").toFile()
        try {
            val files = unpack(input, staging, checkCancelled)
            val container = xml(files, "META-INF/container.xml")
            val root = findRootFile(container)
            val opfPath = archivePath(root)
            val book = readPackage(xml(files, opfPath), opfPath)
            val toc = readToc(files, book)
            val chapters = mutableListOf<ParsedNovelChapter>()
            var characters = 0
            for (id in book.spine) {
                checkCancelled()
                val resource = book.manifest[id] ?: throw IOException("EPUB 阅读顺序引用了缺失的文件")
                if (resource.mediaType !in setOf("application/xhtml+xml", "text/html")) continue
                val page = readPage(xml(files, resource.reference.path), checkCancelled)
                characters += page.text.length
                if (characters > MAX_NOVEL_CHARS) throw IOException("EPUB 正文超过导入大小上限")
                val entries = toc[resource.reference.path].orEmpty()
                val title = entries.firstOrNull { it.reference.fragment == null }?.title
                    ?: page.heading ?: page.title ?: "第 ${chapters.size + 1} 章"
                appendPage(chapters, page, title, entries)
            }
            if (chapters.isEmpty()) throw IOException("EPUB 没有可导入的章节正文")
            return ParsedNovel(book.title ?: fallbackTitle, chapters)
        } catch (error: XmlPullParserException) {
            throw IOException("EPUB 包含无法解析的 XML 或 XHTML", error)
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun unpack(input: InputStream, directory: File, checkCancelled: () -> Unit): Map<String, File> {
        val files = mutableMapOf<String, File>()
        var total = 0L
        var entries = 0
        val buffer = ByteArray(32 * 1024)
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                checkCancelled()
                val entry = zip.nextEntry ?: break
                if (++entries > ENTRY_COUNT_LIMIT) throw IOException("EPUB 内文件数量超过上限")
                val name = archivePath(entry.name)
                if (entry.isDirectory) {
                    if (zip.read() != -1) throw IOException("EPUB 目录条目包含不支持的数据")
                    continue
                }
                if (name in files) throw IOException("EPUB 存在重复的归档路径")
                if (entry.size > ENTRY_LIMIT) throw IOException("EPUB 单个归档文件超过大小上限")
                // Store contents under generated names. ZIP paths are only used as lookup keys.
                val file = directory.resolve(entries.toString())
                var size = 0
                file.outputStream().buffered().use { output ->
                    while (true) {
                        checkCancelled()
                        val count = zip.read(buffer)
                        if (count < 0) break
                        size += count
                        total += count
                        if (size > ENTRY_LIMIT || total > TOTAL_LIMIT) throw IOException("EPUB 解压大小超过上限")
                        output.write(buffer, 0, count)
                    }
                }
                files[name] = file
            }
        }
        return files
    }

    private fun findRootFile(parser: XmlPullParser): String {
        var fallback: String? = null
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && parser.name == "rootfile") {
                val path = parser.attr("full-path")?.takeIf(String::isNotBlank) ?: continue
                if (parser.attr("media-type") == "application/oebps-package+xml") return path
                fallback = fallback ?: path
            }
        }
        return fallback ?: throw IOException("EPUB 缺少 OPF 根文档")
    }

    private fun readPackage(parser: XmlPullParser, packagePath: String): Package {
        var title: String? = null
        var metadataDepth = -1
        var manifestDepth = -1
        var spineDepth = -1
        var tocId: String? = null
        val resources = mutableMapOf<String, Resource>()
        val spine = mutableListOf<Pair<String, Boolean>>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> when {
                    parser.name == "metadata" -> metadataDepth = parser.depth
                    parser.name == "manifest" -> manifestDepth = parser.depth
                    parser.name == "spine" -> {
                        spineDepth = parser.depth
                        tocId = parser.attr("toc")
                    }
                    metadataDepth != -1 && parser.name == "title" && title == null ->
                        title = elementText(parser).takeIf(String::isNotBlank)
                    manifestDepth != -1 && parser.name == "item" -> {
                        val id = parser.attr("id") ?: continue
                        val href = parser.attr("href") ?: continue
                        val reference = reference(packagePath, href) ?: continue
                        val media = parser.attr("media-type").orEmpty()
                        val isNav = parser.attr("properties").orEmpty().split(WHITESPACE).contains("nav")
                        resources[id] = Resource(reference, media, isNav)
                    }
                    spineDepth != -1 && parser.name == "itemref" -> parser.attr("idref")?.let {
                        spine += it to (parser.attr("linear") != "no")
                    }
                }
                XmlPullParser.END_TAG -> when (parser.depth) {
                    metadataDepth -> metadataDepth = -1
                    manifestDepth -> manifestDepth = -1
                    spineDepth -> spineDepth = -1
                }
            }
        }
        val ordered = spine.filter { it.second }.ifEmpty { spine }.map { it.first }
        if (ordered.isEmpty()) throw IOException("EPUB 缺少 spine 阅读顺序")
        return Package(title, resources, ordered, tocId)
    }

    private fun readToc(files: Map<String, File>, book: Package): Map<String, List<TocEntry>> {
        val nav = book.manifest.values.firstOrNull { it.navigation }?.reference?.path
        val fromNav = nav?.takeIf(files::containsKey)?.let { readNavigation(xml(files, it), it) }.orEmpty()
        if (fromNav.isNotEmpty()) return fromNav.groupBy { it.reference.path }
        val ncx = (book.manifest[book.tocId]
            ?: book.manifest.values.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }
            ?: book.manifest.values.firstOrNull { it.reference.path.endsWith(".ncx", ignoreCase = true) })
            ?.reference?.path
        return ncx?.takeIf(files::containsKey)?.let { readNcx(xml(files, it), it) }
            .orEmpty().groupBy { it.reference.path }
    }

    private fun readNavigation(parser: XmlPullParser, path: String): List<TocEntry> = buildList {
        var tocDepth = -1
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) {
                val type = parser.getAttributeValue("http://www.idpf.org/2007/ops", "type").orEmpty()
                if (parser.name == "nav" && ("toc" in type.split(WHITESPACE) || parser.attr("role") == "doc-toc")) {
                    tocDepth = parser.depth
                } else if (tocDepth != -1 && parser.name == "a") {
                    val link = parser.attr("href")?.let { reference(path, it) }
                    val label = elementText(parser)
                    if (link != null && label.isNotBlank()) add(TocEntry(link, label))
                }
            } else if (parser.eventType == XmlPullParser.END_TAG && parser.depth == tocDepth) {
                tocDepth = -1
            }
        }
    }

    private fun readNcx(parser: XmlPullParser, path: String): List<TocEntry> = buildList {
        data class Point(var title: String = "", var target: Reference? = null)
        val points = ArrayDeque<Point>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "navPoint" -> points.addLast(Point())
                    "text" -> if (points.isNotEmpty()) points.last().title = elementText(parser)
                    "content" -> if (points.isNotEmpty()) points.last().target = parser.attr("src")?.let { reference(path, it) }
                }
            } else if (parser.eventType == XmlPullParser.END_TAG && parser.name == "navPoint" && points.isNotEmpty()) {
                val point = points.removeLast()
                point.target?.let { if (point.title.isNotBlank()) add(TocEntry(it, point.title)) }
            }
        }
    }

    private fun readPage(parser: XmlPullParser, checkCancelled: () -> Unit): Page {
        val text = PageText()
        val anchors = mutableMapOf<String, Int>()
        var title: String? = null
        var heading: String? = null
        var headingDepth = -1
        var headingOffset = 0
        var bodyDepth = -1
        var hiddenDepth = -1
        var preDepth = -1
        var events = 0

        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (++events % 256 == 0) checkCancelled()
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.lowercase()
                    if (hiddenDepth != -1) continue
                    if (name == "body") bodyDepth = parser.depth
                    if (bodyDepth == -1 && name == "title" && title == null) {
                        title = elementText(parser).takeIf(String::isNotBlank)
                        continue
                    }
                    if (bodyDepth == -1) continue
                    if (name in setOf("script", "style", "noscript")) {
                        hiddenDepth = parser.depth
                        continue
                    }
                    if (name in BLOCKS) text.lineBreak()
                    val id = parser.attr("id") ?: parser.getAttributeValue("http://www.w3.org/XML/1998/namespace", "id")
                        ?: if (name == "a") parser.attr("name") else null
                    id?.let { anchors.putIfAbsent(it, text.length) }
                    if (name == "br") text.lineBreak(consecutive = true)
                    if (name == "pre") preDepth = parser.depth
                    if (heading == null && headingDepth == -1 && name in setOf("h1", "h2")) {
                        headingDepth = parser.depth
                        headingOffset = text.length
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (hiddenDepth != -1) {
                        if (parser.depth == hiddenDepth) hiddenDepth = -1
                        continue
                    }
                    if (bodyDepth == -1) continue
                    if (parser.depth == headingDepth) {
                        heading = text.since(headingOffset).trim().takeIf(String::isNotBlank)
                        headingDepth = -1
                    }
                    if (parser.depth == preDepth) preDepth = -1
                    if (parser.name.lowercase() in BLOCKS) text.lineBreak()
                    if (parser.depth == bodyDepth) bodyDepth = -1
                }
                XmlPullParser.TEXT -> if (bodyDepth != -1 && hiddenDepth == -1) {
                    text.append(parser.text.orEmpty(), verbatim = preDepth != -1)
                }
            }
        }
        return Page(text.toString(), heading, title, anchors)
    }

    private fun appendPage(chapters: MutableList<ParsedNovelChapter>, page: Page, title: String, toc: List<TocEntry>) {
        val cuts = toc.mapNotNull { item ->
            page.anchors[item.reference.fragment]?.let { it to item.title }
        }.distinctBy { it.first }.sortedBy { it.first }
        var start = 0
        var heading = title
        for ((offset, label) in cuts) {
            if (start < offset) appendChapter(chapters, heading, page.text.substring(start, offset).trim('\n'))
            start = offset
            heading = label
        }
        appendChapter(chapters, heading, page.text.substring(start).trim('\n'))
    }

    private fun elementText(parser: XmlPullParser): String {
        val depth = parser.depth
        val output = StringBuilder()
        while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (parser.depth == depth) break
                XmlPullParser.TEXT -> output.append(parser.text)
            }
        }
        return output.toString().replace(WHITESPACE, " ").trim().take(300)
    }

    private fun reference(current: String, raw: String): Reference? {
        val value = raw.trim()
        val beforeHash = value.substringBefore('#').substringBefore('?')
        val fragment = if ('#' in value) decodePath(value.substringAfter('#')).takeIf(String::isNotEmpty) else null
        if (beforeHash.isEmpty()) return Reference(current, fragment)
        if (beforeHash.startsWith("//") || SCHEME.containsMatchIn(beforeHash)) return null
        val decoded = decodePath(beforeHash)
        validatePath(decoded)
        val segments = ArrayDeque(current.split('/').dropLast(1))
        for (part in decoded.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeLast() else throw IOException("EPUB 引用路径超出归档根目录")
                else -> segments.add(part)
            }
        }
        if (segments.isEmpty()) throw IOException("EPUB 引用路径无效")
        return Reference(segments.joinToString("/"), fragment)
    }

    private fun archivePath(raw: String): String {
        validatePath(raw)
        val parts = raw.split('/')
        if (".." in parts) throw IOException("EPUB 包含不安全的归档路径")
        return parts.filterNot { it.isEmpty() || it == "." }.joinToString("/")
            .takeIf(String::isNotEmpty) ?: throw IOException("EPUB 归档路径无效")
    }

    private fun validatePath(path: String) {
        if (path.startsWith('/') || '\\' in path || '\u0000' in path || SCHEME.containsMatchIn(path)) {
            throw IOException("EPUB 包含不安全的路径")
        }
    }

    private fun decodePath(path: String): String = try {
        URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
    } catch (_: IllegalArgumentException) {
        throw IOException("EPUB 路径编码无效")
    }

    private fun xml(files: Map<String, File>, path: String): XmlPullParser {
        val file = files[path] ?: throw IOException("EPUB 缺少引用的文档")
        if (file.length() > XML_LIMIT) throw IOException("EPUB 单个文本章节超过大小上限")
        val content = file.inputStream().use { stream ->
            val bytes = stream.readBounded(XML_LIMIT)
            when {
                bytes.size >= 2 && bytes[0].toInt() and 255 == 255 && bytes[1].toInt() and 255 == 254 ->
                    bytes.toString(Charsets.UTF_16LE)
                bytes.size >= 2 && bytes[0].toInt() and 255 == 254 && bytes[1].toInt() and 255 == 255 ->
                    bytes.toString(Charsets.UTF_16BE)
                else -> bytes.toString(Charsets.UTF_8)
            }.removePrefix("\uFEFF")
        }
        return XmlPullParserFactory.newInstance().newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            if (getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
                setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            }
            setInput(withoutDoctype(content).reader())
            for ((name, value) in ENTITIES) defineEntityReplacementText(name, value)
        }
    }

    private fun XmlPullParser.attr(name: String): String? = getAttributeValue(null, name)

    private data class Reference(val path: String, val fragment: String?)
    private data class Resource(val reference: Reference, val mediaType: String, val navigation: Boolean)
    private data class Package(val title: String?, val manifest: Map<String, Resource>, val spine: List<String>, val tocId: String?)
    private data class TocEntry(val reference: Reference, val title: String)
    private data class Page(val text: String, val heading: String?, val title: String?, val anchors: Map<String, Int>)

    private class PageText {
        private val value = StringBuilder()
        private var space = false
        val length get() = value.length

        fun lineBreak(consecutive: Boolean = false) {
            space = false
            if (value.isEmpty()) return
            if (value.last() != '\n' || (consecutive && !value.endsWith("\n\n"))) value.append('\n')
        }

        fun append(text: String, verbatim: Boolean) {
            if (verbatim) {
                value.append(text)
                space = false
                return
            }
            for (character in text) {
                if (character in " \t\r\n") {
                    space = value.isNotEmpty() && value.last() != '\n'
                } else {
                    if (space) value.append(' ')
                    value.append(character)
                    space = false
                }
            }
        }

        fun since(offset: Int) = value.substring(offset)
        override fun toString() = value.toString()
    }

    private val BLOCKS = setOf("p", "div", "section", "article", "li", "blockquote", "h1", "h2", "h3", "h4",
        "h5", "h6", "pre", "tr", "dt", "dd", "ul", "ol", "hr")
    private val WHITESPACE = Regex("\\s+")
    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private fun withoutDoctype(xml: String): String {
        var start = 0
        while (start < xml.length) {
            when {
                xml[start].isWhitespace() -> start++
                xml.startsWith("<?", start) -> {
                    val close = xml.indexOf("?>", start + 2)
                    if (close < 0) throw IOException("EPUB XML 声明不完整")
                    start = close + 2
                }
                xml.startsWith("<!--", start) -> {
                    val close = xml.indexOf("-->", start + 4)
                    if (close < 0) throw IOException("EPUB XML 注释不完整")
                    start = close + 3
                }
                else -> break
            }
        }
        if (!xml.startsWith("<!DOCTYPE", start, ignoreCase = true)) return xml
        var quote: Char? = null
        var subset = 0
        for (index in start + 9 until xml.length) {
            val character = xml[index]
            if (quote != null) {
                if (character == quote) quote = null
                continue
            }
            when (character) {
                '\'', '"' -> quote = character
                '[' -> subset++
                ']' -> subset--
                '>' -> if (subset == 0) return xml.removeRange(start, index + 1)
            }
        }
        throw IOException("EPUB XML 文档类型声明不完整")
    }

    private val ENTITIES = mapOf(
        "nbsp" to "\u00a0", "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘", "rsquo" to "’",
        "mdash" to "—", "ndash" to "–", "hellip" to "…", "laquo" to "«", "raquo" to "»",
        "middot" to "·", "bull" to "•", "copy" to "©", "reg" to "®", "trade" to "™",
        "ensp" to "\u2002", "emsp" to "\u2003", "thinsp" to "\u2009",
    )
}
