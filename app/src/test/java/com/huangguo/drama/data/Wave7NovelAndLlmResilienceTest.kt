package com.huangguo.drama.data

import com.huangguo.drama.data.remote.GeneratedStoryboardBundle
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.domain.NovelChapterParser
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.LlmModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Wave7NovelAndLlmResilienceTest {

    private lateinit var tempDir: File
    private lateinit var generator: LlmScriptGenerator

    @Before
    fun setUp() {
        tempDir = File(
            System.getProperty("java.io.tmpdir"),
            "wave7_resilience_${UUID.randomUUID().toString().take(8)}"
        ).apply { mkdirs() }
        generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient())).apply {
            defaultBudgetGate = { _, _ -> }
        }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    // -------------------------------------------------------------------------
    // 1. BOM Priority (UTF-32LE / UTF-32BE before UTF-16LE) & UTF-8 Tolerance
    // -------------------------------------------------------------------------

    @Test
    fun `decodeTextBytes detects UTF-32LE and UTF-32BE BOM before UTF-16LE`() {
        val sample = "第一章 星海归来\n暴雨倾盆，林渊推开铁门。"

        val utf32LeBom = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00)
        val utf32LeBytes = utf32LeBom + sample.toByteArray(Charset.forName("UTF-32LE"))
        assertEquals(sample, NovelChapterParser.decodeTextBytes(utf32LeBytes))

        val utf32BeBom = byteArrayOf(0x00, 0x00, 0xFE.toByte(), 0xFF.toByte())
        val utf32BeBytes = utf32BeBom + sample.toByteArray(Charset.forName("UTF-32BE"))
        assertEquals(sample, NovelChapterParser.decodeTextBytes(utf32BeBytes))

        val utf16LeBom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val utf16LeBytes = utf16LeBom + sample.toByteArray(Charsets.UTF_16LE)
        assertEquals(sample, NovelChapterParser.decodeTextBytes(utf16LeBytes))
    }

    @Test
    fun `decodeTextBytes tolerates isolated bad UTF-8 byte without falling back entire book to GB18030`() {
        val part1 = "第一章 雨夜重逢\n暴雨倾盆，青石板泛着冷光，林渊撑伞站在长街尽头。"
        val part2 = "\n第二章 暗流涌动\n城主府内灯火通明，宾客推杯换盏。"
        val corruptedUtf8 = part1.toByteArray(Charsets.UTF_8) +
            byteArrayOf(0xFF.toByte()) +
            part2.toByteArray(Charsets.UTF_8)

        val decoded = NovelChapterParser.decodeTextBytes(corruptedUtf8)
        assertTrue("Expected UTF-8 text preserved, got: $decoded", decoded.contains("第一章 雨夜重逢"))
        assertTrue("Expected second chapter preserved, got: $decoded", decoded.contains("第二章 暗流涌动"))
        assertTrue("Expected replacement char for isolated bad byte", decoded.contains('\uFFFD'))

        // Pure GB18030 must still decode cleanly as GB18030
        val gbSample = "第一章 沧海初见\n长风卷起细雪，客栈门扉吱呀作响。"
        val gbDecoded = NovelChapterParser.decodeTextBytes(gbSample.toByteArray(Charset.forName("GB18030")))
        assertEquals(gbSample, gbDecoded)
    }

    // -------------------------------------------------------------------------
    // 2. HTML/HTM Routing, Ruby Stripping & PDF/OLE2 Binary Header Rejection
    // -------------------------------------------------------------------------

    @Test
    fun `parseFile routes html and htm files through extractPlainTextFromHtml and strips ruby rt rp`() {
        val htmlContent = """
            <!DOCTYPE html>
            <html>
            <head>
                <title>长安夜行录</title>
                <style>body { color: #111; }</style>
                <script>console.log("ignore me");</script>
            </head>
            <body>
                <h1>第一章 暗夜来客</h1>
                <p>林渊推门而入，低声道：“<ruby>長<rp>(</rp><rt>ちょう</rt><rp>)</rp>安<rp>(</rp><rt>あん</rt><rp>)</rp></ruby>城今夜必有大事。”</p>
                <h2>第二章 密卷失踪</h2>
                <p>大理寺灯火通明，案卷不翼而飞。</p>
            </body>
            </html>
        """.trimIndent()

        val htmlFile = File(tempDir, "changan.html").apply {
            writeText(htmlContent, Charsets.UTF_8)
        }
        val htmFile = File(tempDir, "changan.htm").apply {
            writeText(htmlContent, Charsets.UTF_8)
        }

        for (file in listOf(htmlFile, htmFile)) {
            val parsed = NovelChapterParser.parseFile(file, mergeTinyChaptersUnderChars = 0)
            assertEquals(2, parsed.chapters.size)
            assertEquals("第一章 暗夜来客", parsed.chapters[0].title)
            assertTrue(parsed.chapters[0].content.contains("長安城今夜必有大事"))
            assertFalse(parsed.chapters[0].content.contains("ちょう"))
            assertFalse(parsed.chapters[0].content.contains("ignore me"))
            assertEquals("第二章 密卷失踪", parsed.chapters[1].title)
        }
    }

    @Test
    fun `parseFile rejects PDF and OLE2 doc binary headers with clear Chinese error`() {
        val fakePdfAsTxt = File(tempDir, "disguised_pdf.txt").apply {
            writeBytes("%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\n".toByteArray(Charsets.US_ASCII))
        }
        try {
            NovelChapterParser.parseFile(fakePdfAsTxt)
            fail("Expected IllegalArgumentException for %PDF- binary file")
        } catch (e: IllegalArgumentException) {
            assertTrue("Expected Chinese PDF error, got: ${e.message}", e.message.orEmpty().contains("PDF"))
        }

        val fakeOle2Doc = File(tempDir, "legacy_novel.doc").apply {
            writeBytes(
                byteArrayOf(
                    0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
                    0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte(),
                    0x00, 0x00
                )
            )
        }
        try {
            NovelChapterParser.parseFile(fakeOle2Doc)
            fail("Expected IllegalArgumentException for OLE2 .doc binary file")
        } catch (e: IllegalArgumentException) {
            assertTrue("Expected Chinese .doc error, got: ${e.message}", e.message.orEmpty().contains(".doc"))
        }
    }

    // -------------------------------------------------------------------------
    // 3. DOCX <mc:Fallback>/<rt> Skip & EPUB Zip Bomb Byte-Limit Guard
    // -------------------------------------------------------------------------

    @Test
    fun `parseDocx skips mc Fallback duplicate nodes and ruby rt annotations`() {
        val docXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">
              <w:body>
                <w:p><w:r><w:t>第一章 破局</w:t></w:r></w:p>
                <w:p>
                  <w:r><w:t>主文开始，</w:t></w:r>
                  <mc:AlternateContent>
                    <mc:Choice Requires="wps">
                      <w:r><w:t>保留新版文本</w:t></w:r>
                    </mc:Choice>
                    <mc:Fallback>
                      <w:r><w:t>重复回退文本不应出现</w:t></w:r>
                    </mc:Fallback>
                  </mc:AlternateContent>
                  <w:ruby>
                    <w:rt><w:r><w:t>zhu yin</w:t></w:r></w:rt>
                    <w:rubyBase><w:r><w:t>注音正文</w:t></w:r></w:rubyBase>
                  </w:ruby>
                </w:p>
              </w:body>
            </w:document>
        """.trimIndent()

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("word/document.xml"))
            zos.write(docXml.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val parsed = NovelChapterParser.parseDocx(
            inputStream = ByteArrayInputStream(baos.toByteArray()),
            defaultTitle = "测试文档"
        )
        assertEquals(1, parsed.chapters.size)
        val content = parsed.chapters.first().content
        assertTrue(content.contains("主文开始，保留新版文本注音正文"))
        assertFalse("mc:Fallback content must be skipped", content.contains("重复回退文本不应出现"))
        assertFalse("w:rt ruby content must be skipped", content.contains("zhu yin"))
    }

    @Test
    fun `parseEpub enforces single entry byte limit against Zip Bomb`() {
        val epubFile = File(tempDir, "zip_bomb.epub")
        ZipOutputStream(FileOutputStream(epubFile)).use { zos ->
            fun addTextEntry(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            addTextEntry(
                "META-INF/container.xml",
                """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent()
            )
            addTextEntry(
                "OEBPS/content.opf",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>巨型压缩测试</dc:title>
                  </metadata>
                  <manifest>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                  </spine>
                </package>
                """.trimIndent()
            )
            // Write a highly compressible 26MB chapter entry (compresses to ~26KB on disk)
            zos.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            val chunk = ByteArray(64 * 1024) { 'A'.code.toByte() }
            val chunksNeeded = (NovelChapterParser.MAX_ZIP_ENTRY_BYTES / chunk.size) + 2
            repeat(chunksNeeded) {
                zos.write(chunk)
            }
            zos.closeEntry()
        }

        try {
            NovelChapterParser.parseFile(epubFile)
            fail("Expected IllegalArgumentException for oversized EPUB zip entry")
        } catch (e: IllegalArgumentException) {
            assertTrue("Expected size limit error message, got: ${e.message}", e.message.orEmpty().contains("安全上限"))
        }
    }

    // -------------------------------------------------------------------------
    // 4. LlmScriptGenerator: <think> Stripping, Unclosed Fence & Lenient JSON
    // -------------------------------------------------------------------------

    @Test
    fun `extractJsonPayload strips reasoning think blocks and handles unclosed code fences`() {
        val reasoningWithClosedFence = """
            <think>
            先规划分镜结构，假设一个临时草稿 {"draft": true}。
            </think>
            ```json
            {
              "episodes": [
                {
                  "episodeNumber": 1,
                  "title": "第1集：逆风翻盘",
                }
              ],
            }
            ```
        """.trimIndent()

        val extractedClosed = generator.extractJsonPayload(reasoningWithClosedFence)
        assertFalse(extractedClosed.contains("<think>"))
        assertFalse(extractedClosed.contains("draft"))
        val decodedClosed = generator.lenientJson.decodeFromString<GeneratedStoryboardBundle>(extractedClosed)
        assertEquals(1, decodedClosed.episodes.size)
        assertEquals("第1集：逆风翻盘", decodedClosed.episodes.first().title)

        val unclosedFenceWithNulls = """
            模型内部推理过程...
            </think>
            ```json
            {
              "storyMemorySummary": null,
              "episodes": [
                {
                  "episodeNumber": 2,
                  "title": "第2集：未闭合围栏容错",
                  "synopsis": null,
                },
              ]
            }
        """.trimIndent()

        val extractedUnclosed = generator.extractJsonPayload(unclosedFenceWithNulls)
        val decodedUnclosed = generator.lenientJson.decodeFromString<GeneratedStoryboardBundle>(extractedUnclosed)
        assertEquals(1, decodedUnclosed.episodes.size)
        assertEquals(2, decodedUnclosed.episodes.first().episodeNumber)
        assertEquals("第2集：未闭合围栏容错", decodedUnclosed.episodes.first().title)
        assertEquals("", decodedUnclosed.episodes.first().synopsis)
    }

    // -------------------------------------------------------------------------
    // 5. LlmScriptGenerator.extractStoryBible (Offline, Online, Fallback, Cancel)
    // -------------------------------------------------------------------------

    @Test
    fun `extractStoryBible returns structured local summary when offline or apiKey is blank`() = runTest {
        val offlineConfig = LlmModelConfig(baseUrl = "", apiKey = "")
        val sampleText = """
            第一章 雨夜退婚
            暴雨如注，林渊冷笑一声，将玉佩拍在红木长桌上。
            苏晚晴抬头望向众人，沉声道：“三年前的账，今晚一并清算。”
        """.trimIndent()

        val result = generator.extractStoryBible(
            config = offlineConfig,
            title = "雨夜清算",
            genre = DramaGenre.GOD_OF_WAR,
            sampledNovelText = sampleText
        )

        assertTrue(result.isSuccess)
        val bible = result.getOrThrow()
        assertTrue(bible.contains("雨夜清算"))
        assertTrue(bible.contains(DramaGenre.GOD_OF_WAR.label))
        assertTrue(bible.contains("林渊"))
        assertTrue(bible.contains("苏晚晴"))
    }

    @Test
    fun `extractStoryBible calls remote LLM strips think block and falls back gracefully on HTTP error`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val llmReply = """
                {
                  "choices": [
                    {
                      "message": {
                        "content": "<think>提炼世界观中...</think>\n【核心人物】谢无咎（大理寺少卿）、云璃（江湖奇女子）\n【时代与世界观】盛唐长安探案背景\n【核心设定】青铜密令牵出皇城暗案"
                      }
                    }
                  ]
                }
            """.trimIndent()
            server.enqueue(MockResponse().setResponseCode(200).setBody(llmReply))
            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"message":"upstream down"}}"""))

            val onlineConfig = LlmModelConfig(
                baseUrl = server.url("/v1").toString(),
                modelName = "deepseek-reasoner",
                apiKey = "sk-test-wave7"
            )

            val onlineResult = generator.extractStoryBible(
                config = onlineConfig,
                title = "长安诡案",
                genre = DramaGenre.ANCIENT_MYSTERY,
                sampledNovelText = "谢无咎沉声道：此案关乎青铜密令。"
            )
            assertTrue(onlineResult.isSuccess)
            val onlineBible = onlineResult.getOrThrow()
            assertFalse(onlineBible.contains("<think>"))
            assertTrue(onlineBible.contains("谢无咎"))
            assertTrue(onlineBible.contains("盛唐长安探案背景"))

            // HTTP 500 fallback should still produce structured local Story Bible
            val fallbackResult = generator.extractStoryBible(
                config = onlineConfig,
                title = "长安诡案",
                genre = DramaGenre.ANCIENT_MYSTERY,
                sampledNovelText = "谢无咎沉声道：此案关乎青铜密令。"
            )
            assertTrue(fallbackResult.isSuccess)
            assertTrue(fallbackResult.getOrThrow().contains("长安诡案"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `extractStoryBible rethrows CancellationException when cancelled`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val config = LlmModelConfig(
                baseUrl = server.url("/v1").toString(),
                modelName = "deepseek-chat",
                apiKey = "sk-cancel-test"
            )

            val deferred = async(Dispatchers.IO) {
                generator.extractStoryBible(
                    config = config,
                    title = "取消传播测试",
                    genre = DramaGenre.CYBER_SCI_FI,
                    sampledNovelText = "林渊冷笑一声，切入量子矩阵。"
                )
                fail("Cancellation must not return a local Story Bible fallback")
            }
            try {
                assertEquals("POST", server.takeRequest(5, TimeUnit.SECONDS)?.method)
            } finally {
                deferred.cancel(CancellationException("user cancelled"))
                withTimeout(3_000L) { deferred.join() }
            }
            assertTrue(deferred.isCancelled)
            assertEquals(1, server.requestCount)
        }
    }
}
