package com.huangguo.drama

import com.huangguo.drama.data.DiagnosticBundleExporter
import com.huangguo.drama.domain.NovelChapterParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Wave12WholeRepoHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- NovelChapterParser: 25 MB plain-text file size guard ---

    @Test
    fun parseFile_rejectsOversizedPlainTextMarkdownAndHtmlFiles() {
        val oversizedBytes = NovelChapterParser.MAX_PLAIN_TEXT_FILE_BYTES + 1L
        for (ext in listOf("txt", "md", "html")) {
            val oversizedFile = tempFolder.newFile("oversized.$ext")
            RandomAccessFile(oversizedFile, "rw").use { raf ->
                raf.setLength(oversizedBytes)
            }
            try {
                NovelChapterParser.parseFile(oversizedFile)
                fail("Expected IllegalArgumentException for oversized .$ext file")
            } catch (e: IllegalArgumentException) {
                assertTrue(
                    "Unexpected message for .$ext: ${e.message}",
                    e.message.orEmpty().contains("25MB") || e.message.orEmpty().contains("安全上限")
                )
            }
        }
    }

    // --- NovelChapterParser: EPUB duplicate spine deduplication ---

    @Test
    fun parseEpub_deduplicatesRepeatedSpineEntries() {
        val containerXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
        """.trimIndent()

        val opfXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>重复书脊测试</dc:title>
              </metadata>
              <manifest>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="ch1_alias" href="ch1.xhtml#section2" media-type="application/xhtml+xml"/>
                <item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="ch1"/>
                <itemref idref="ch1"/>
                <itemref idref="ch1_alias"/>
                <itemref idref="ch2"/>
              </spine>
            </package>
        """.trimIndent()

        val ch1Html = """
            <html><head><title>第一章 初遇</title></head><body>
            <h1>第一章 初遇</h1>
            <p>${"雨夜青石巷中，少年握紧手中长剑，静静注视着远处的灯火与暗影交错。".repeat(4)}</p>
            </body></html>
        """.trimIndent()

        val ch2Html = """
            <html><head><title>第二章 决意</title></head><body>
            <h1>第二章 决意</h1>
            <p>${"天明时分，钟声回荡在古城上空，他推开木门踏上了通往北境的漫长旅途。".repeat(4)}</p>
            </body></html>
        """.trimIndent()

        val epubFile = writeZipFile(
            name = "duplicate_spine.epub",
            entries = linkedMapOf(
                "META-INF/container.xml" to containerXml,
                "OEBPS/content.opf" to opfXml,
                "OEBPS/ch1.xhtml" to ch1Html,
                "OEBPS/ch2.xhtml" to ch2Html
            )
        )

        val parsed = NovelChapterParser.parseFile(epubFile)
        assertEquals("重复书脊测试", parsed.bookTitle)
        assertEquals(2, parsed.chapters.size)
        assertEquals("第一章 初遇", parsed.chapters[0].title)
        assertEquals("第二章 决意", parsed.chapters[1].title)
    }

    // --- NovelChapterParser: EPUB DOCTYPE / ENTITY rejection ---

    @Test
    fun parseEpub_rejectsDoctypeInContainerXml() {
        val maliciousContainer = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE container [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
        """.trimIndent()

        val epubFile = writeZipFile(
            name = "xxe_container.epub",
            entries = linkedMapOf("META-INF/container.xml" to maliciousContainer)
        )

        try {
            NovelChapterParser.parseFile(epubFile)
            fail("Expected IllegalArgumentException for DOCTYPE in container.xml")
        } catch (e: IllegalArgumentException) {
            assertTrue(
                "Unexpected message: ${e.message}",
                e.message.orEmpty().contains("DOCTYPE")
            )
        }
    }

    @Test
    fun parseEpub_rejectsDoctypeInOpfDocument() {
        val validContainer = """
            <?xml version="1.0" encoding="UTF-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
        """.trimIndent()

        val maliciousOpf = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE package [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>&xxe;</dc:title>
              </metadata>
              <manifest/>
              <spine/>
            </package>
        """.trimIndent()

        val epubFile = writeZipFile(
            name = "xxe_opf.epub",
            entries = linkedMapOf(
                "META-INF/container.xml" to validContainer,
                "OEBPS/content.opf" to maliciousOpf
            )
        )

        try {
            NovelChapterParser.parseFile(epubFile)
            fail("Expected IllegalArgumentException for DOCTYPE in OPF")
        } catch (e: IllegalArgumentException) {
            assertTrue(
                "Unexpected message: ${e.message}",
                e.message.orEmpty().contains("DOCTYPE")
            )
        }
    }

    // --- DiagnosticBundleExporter: bounded RandomAccessFile tail read ---

    @Test
    fun readBoundedText_returnsFullContentForSmallLog() {
        val smallLog = tempFolder.newFile("small.log")
        val content = "Line 1: startup ok\nLine 2: 中文日志正常\n"
        smallLog.writeText(content, Charsets.UTF_8)

        val read = DiagnosticBundleExporter.readBoundedText(smallLog, maxChars = 1024)
        assertEquals(content, read)
    }

    @Test
    fun readBoundedText_tailReadsLargeUtf8LogWithoutLoadingPrefix() {
        val largeLog = tempFolder.newFile("large_crash.log")
        val prefixLine = "HEAD_MARKER_SHOULD_BE_SKIPPED_" + "A".repeat(200) + "\n"
        val utf8BodyLine = "日志记录：视频渲染管线状态正常，帧同步稳定。\n"
        val tailMarker = "TAIL_MARKER_FINAL_STACK_TRACE_987654321\n"

        largeLog.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(prefixLine)
            repeat(500) {
                writer.write(utf8BodyLine)
            }
            writer.write(tailMarker)
        }

        // maxChars = 512 => maxReadBytes = 2048 < file size (~33 KB), forcing RandomAccessFile seek
        val bounded = DiagnosticBundleExporter.readBoundedText(largeLog, maxChars = 512)
        assertTrue("Expected truncation header, got: ${bounded.take(80)}", bounded.startsWith("...[truncated "))
        assertFalse("Prefix should not be present in tail-read output", bounded.contains("HEAD_MARKER_SHOULD_BE_SKIPPED"))
        assertTrue("Tail marker must be preserved", bounded.endsWith(tailMarker))
        val bodyAfterHeader = bounded.substringAfter("...\n")
        assertTrue(
            "Tail body length (${bodyAfterHeader.length}) should not exceed maxChars (512)",
            bodyAfterHeader.length <= 512
        )
    }

    private fun writeZipFile(name: String, entries: Map<String, String>): File {
        val file = tempFolder.newFile(name)
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            for ((entryName, content) in entries) {
                zos.putNextEntry(ZipEntry(entryName))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return file
    }
}
