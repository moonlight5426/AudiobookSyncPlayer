package com.listensync.audiobook.data.novel

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubNovelParserTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun readsSpineOrderNcxTitlesAndCleansMarkup() {
        val bytes = epub(mapOf(
            "OPS/Text/1.xhtml" to page("HTML title") { "<h2>回退章名</h2><div>第一段<br/>换行</div><li>列表项</li>" },
            "OPS/Text/2.xhtml" to page("Other title") {
                "<p>&ldquo;开门&rdquo;&nbsp;！ &#x6211;</p><script>丢弃脚本</script><style>丢弃样式</style>"
            },
            "OPS/toc.ncx" to """
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap>
                  <navPoint id="chapter2"><navLabel><text>目录标题</text></navLabel><content src="Text/2.xhtml"/></navPoint>
                </navMap></ncx>
            """.trimIndent(),
            "OPS/contents.opf" to opf(
                """<item id="a" href="Text/1.xhtml" media-type="application/xhtml+xml"/>
                   <item id="b" href="Text/2.xhtml" media-type="application/xhtml+xml"/>
                   <item id="toc" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""",
                """<spine toc="toc"><itemref idref="b"/><itemref idref="a"/></spine>""",
            ),
        ))
        val book = EpubNovelParser.parse(bytes.inputStream(), "fallback", temporary.root)
        assertEquals("目录里的书", book.title)
        assertEquals(listOf("目录标题", "回退章名"), book.chapters.map { it.title })
        assertEquals("“开门”\u00a0！ 我", book.chapters.first().content)
        assertEquals("回退章名\n第一段\n换行\n列表项", book.chapters.last().content)
        assertFalse(book.chapters.any { "丢弃" in it.content })
        assertTrue(temporary.root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun usesEpub3NavFragmentLinksToSplitASingleSpineDocument() {
        val book = EpubNovelParser.parse(epub(mapOf(
            "OPS/Text/long.xhtml" to page("页面名") {
                "<section id='one'><p>第一节。</p></section><section id='two'><p>第二节。</p></section>"
            },
            "OPS/Nav/nav.xhtml" to page("目录") {
                """<nav epub:type="toc" xmlns:epub="http://www.idpf.org/2007/ops"><ol>
                    <li><a href="../Text/long.xhtml#one"><span>山径</span></a></li>
                    <li><a href="../Text/long.xhtml#two">溪边</a></li>
                   </ol></nav>"""
            },
            "OPS/contents.opf" to opf(
                """<item id="long" href="Text/long.xhtml" media-type="application/xhtml+xml"/>
                   <item id="nav" href="Nav/nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""",
                """<spine><itemref idref="long"/></spine>""",
            ),
        )).inputStream(), "fallback", temporary.root)
        assertEquals(listOf(ParsedNovelChapter("山径", "第一节。"), ParsedNovelChapter("溪边", "第二节。")), book.chapters)
    }

    @Test
    fun fallsBackToHtmlTitleAndDoesNotLoadExternalDoctype() {
        val chapter = """<!DOCTYPE html SYSTEM "https://example.invalid/external.dtd">""" +
            page("HTML 章名") { "<p>引文 &mdash; &#8220;原话&#8221;</p>" }
        val book = EpubNovelParser.parse(epub(mapOf(
            "OPS/Text/a.xhtml" to chapter,
            "OPS/contents.opf" to opf(
                """<item id="a" href="Text/a.xhtml" media-type="application/xhtml+xml"/>""",
                """<spine><itemref idref="a"/></spine>""",
            ),
        )).inputStream(), "fallback", temporary.root)
        assertEquals(listOf(ParsedNovelChapter("HTML 章名", "引文 — “原话”")), book.chapters)
    }

    @Test
    fun rejectsZipSlipAndReferencesEscapingTheArchive() {
        for (name in listOf("../outside.xhtml", "/outside.xhtml", "OPS/../../outside.xhtml", "C:\\outside.xhtml")) {
            val malicious = epub(mapOf(name to "data"))
            assertThrows(name, IOException::class.java) {
                EpubNovelParser.parse(malicious.inputStream(), "test", temporary.root)
            }
        }
        val escapingHref = epub(mapOf("OPS/contents.opf" to opf(
            """<item id="a" href="../../outside.xhtml" media-type="application/xhtml+xml"/>""",
            """<spine><itemref idref="a"/></spine>""",
        )))
        assertThrows(IOException::class.java) { EpubNovelParser.parse(escapingHref.inputStream(), "test", temporary.root) }
        assertTrue(temporary.root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun stopsWhenDecompressedEntryExceedsLimit() {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("huge.xhtml"))
            val buffer = ByteArray(64 * 1024)
            repeat(385) { zip.write(buffer) }
            zip.closeEntry()
        }
        assertThrows(IOException::class.java) { EpubNovelParser.parse(bytes.toByteArray().inputStream(), "test", temporary.root) }
        assertTrue(temporary.root.listFiles().orEmpty().isEmpty())
    }

    private fun epub(files: Map<String, String>): ByteArray {
        val container = """
            <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                <rootfiles><rootfile full-path="OPS/contents.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>
        """.trimIndent()
        return ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                val mime = "application/epub+zip".encodeToByteArray()
                zip.putNextEntry(ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mime.size.toLong()
                    crc = CRC32().apply { update(mime) }.value
                })
                zip.write(mime)
                zip.closeEntry()
                for ((path, body) in files + ("META-INF/container.xml" to container)) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(body.encodeToByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()
    }

    private fun page(title: String, body: () -> String) =
        """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>$title</title></head><body>${body()}</body></html>"""

    private fun opf(manifest: String, spine: String) =
        """<package xmlns="http://www.idpf.org/2007/opf"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
        <dc:title>目录里的书</dc:title></metadata><manifest>$manifest</manifest>$spine</package>"""
}
