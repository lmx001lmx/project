package com.huangguo.drama.domain

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.BuiltInSfxSynthesizer
import com.huangguo.drama.media.SfxCueType
import com.huangguo.drama.media.SrtSubtitleExporter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
class DocxMarkdownFidelityAndSfxTest {

    private lateinit var testDir: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        testDir = File(context.cacheDir, "docx_md_fidelity_sfx_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        testDir.deleteRecursively()
    }

    // --- 1. DOCX parsing & Zip Slip / XXE defense ---

    @Test
    fun parseDocxExtractsChaptersAndCleansNoise() {
        val documentXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>第一章 雨夜密档</w:t></w:r></w:p>
                <w:p><w:r><w:t>暴雨拍打着旧档案室的玻璃窗，林深推开门走入室内。</w:t></w:r></w:p>
                <w:p><w:r><w:t>求月票求订阅！</w:t></w:r></w:p>
                <w:p><w:r><w:t>第二章 暗巷追踪</w:t></w:r></w:p>
                <w:p><w:r><w:t>苏晚举起手电筒，照亮了墙角残留的金属徽章。</w:t></w:r></w:p>
              </w:body>
            </w:document>
        """.trimIndent()

        val docxBytes = buildZipBytes(
            mapOf("word/document.xml" to documentXml.toByteArray(Charsets.UTF_8))
        )

        val result = NovelChapterParser.parseDocx(
            inputStream = ByteArrayInputStream(docxBytes),
            defaultTitle = "雨夜档案",
            cleanNoise = true,
            mergeTinyChaptersUnderChars = 0
        )

        assertEquals("雨夜档案", result.bookTitle)
        assertEquals(2, result.chapters.size)
        assertEquals("第一章 雨夜密档", result.chapters[0].title)
        assertTrue(result.chapters[0].content.contains("林深推开门走入室内"))
        assertFalse(result.chapters[0].content.contains("求月票"))
        assertEquals("第二章 暗巷追踪", result.chapters[1].title)
        assertTrue(result.chapters[1].content.contains("金属徽章"))
        assertTrue(result.totalWordCount > 0)
    }

    @Test
    fun parseDocxBlocksZipSlipAndXxePayloads() {
        val safeDocXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body><w:p><w:r><w:t>正文</w:t></w:r></w:p></w:body>
            </w:document>
        """.trimIndent()

        val zipSlipBytes = buildZipBytes(
            linkedMapOf(
                "word/document.xml" to safeDocXml.toByteArray(Charsets.UTF_8),
                "../../evil.txt" to "malicious".toByteArray(Charsets.UTF_8)
            )
        )
        try {
            NovelChapterParser.parseDocx(ByteArrayInputStream(zipSlipBytes))
            fail("Expected IllegalArgumentException for Zip Slip entry")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("不安全"))
        }

        val xxeXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body>
            </w:document>
        """.trimIndent()
        val xxeBytes = buildZipBytes(
            mapOf("word/document.xml" to xxeXml.toByteArray(Charsets.UTF_8))
        )
        try {
            NovelChapterParser.parseDocx(ByteArrayInputStream(xxeBytes))
            fail("Expected IllegalArgumentException for XXE DOCTYPE")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("DOCTYPE"))
        }
    }

    @Test
    fun docxChecksTheEntireXmlAcrossReaderBoundaries() {
        val prefix = "<!--" + "x".repeat(9 * 8192 - 11) + "-->"
        val body = "<document><p><t>正文内容</t></p></document>"
        for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16)) {
            fun doc(xml: String) = ByteArrayInputStream(buildZipBytes(mapOf(
                "word/document.xml" to xml.toByteArray(charset)
            )))
            assertTrue(NovelChapterParser.parseDocx(doc(prefix + body)).totalWordCount > 0)
            try {
                NovelChapterParser.parseDocx(doc(prefix + "<!DOCTYPE document>" + body))
                fail("Late DTD must be rejected for $charset")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message.orEmpty().contains("DOCTYPE"))
            }
        }
    }

    // --- 2. Markdown parsing & symbol cleaning & fallback ---

    @Test
    fun parseMarkdownSplitsByHeadingsAndCleansMarkdownSyntax() {
        val md = """
            # 长夜孤灯

            ## 第一章 雨夜归来
            **林深**推开木门，*雨水*顺着风衣滴落。
            > “你终于把`密信`带回来了。”
            - 桌上放着一把锈迹斑斑的钥匙。

            ## 第二章 迷雾重重
            1. 苏晚翻开泛黄的笔记本。
            * 窗外突然划过一道闪电。
        """.trimIndent()

        val result = NovelChapterParser.parseMarkdown(
            rawText = md,
            defaultTitle = "未命名小说",
            cleanNoise = true,
            mergeTinyChaptersUnderChars = 0
        )

        assertEquals("长夜孤灯", result.bookTitle)
        assertEquals(2, result.chapters.size)
        assertEquals("第一章 雨夜归来", result.chapters[0].title)
        assertTrue(result.chapters[0].content.contains("林深推开木门，雨水顺着风衣滴落。"))
        assertTrue(result.chapters[0].content.contains("“你终于把密信带回来了。”"))
        assertTrue(result.chapters[0].content.contains("桌上放着一把锈迹斑斑的钥匙。"))
        assertFalse(result.chapters[0].content.contains("**"))
        assertFalse(result.chapters[0].content.contains("`"))
        assertFalse(result.chapters[0].content.contains("> "))

        assertEquals("第二章 迷雾重重", result.chapters[1].title)
        assertTrue(result.chapters[1].content.contains("苏晚翻开泛黄的笔记本。"))
        assertTrue(result.chapters[1].content.contains("窗外突然划过一道闪电。"))
    }

    @Test
    fun parseMarkdownFallsBackToRegularChapterSplitWhenNoHeadings() {
        val mdWithoutHeadings = """
            第一章 初入古镇
            **青石板路**在雨后泛着微光，行人寥寥无几。

            第二章 旧馆秘闻
            > 掌柜压低声音说道：“昨晚有人来打听过你。”
        """.trimIndent()

        val result = NovelChapterParser.parseMarkdown(
            rawText = mdWithoutHeadings,
            defaultTitle = "古镇疑云",
            cleanNoise = true,
            mergeTinyChaptersUnderChars = 0
        )

        assertEquals("古镇疑云", result.bookTitle)
        assertEquals(2, result.chapters.size)
        assertEquals("第一章 初入古镇", result.chapters[0].title)
        assertFalse(result.chapters[0].content.contains("**"))
        assertEquals("第二章 旧馆秘闻", result.chapters[1].title)
        assertFalse(result.chapters[1].content.contains("> "))
    }

    // --- 3. NovelFidelityChecker ---

    @Test
    fun novelFidelityCheckerDetectsDialogueCoverageMissingCharactersAndSuggestions() {
        val episode = Episode(
            id = "ep_1",
            projectId = "proj_1",
            episodeNumber = 1,
            title = "雨夜对峙",
            synopsis = "林深与苏晚在码头和顾沉对峙。",
            sourceNovelText = """
                暴雨倾盆而下，林深挡在苏晚身前，冷冷盯着阴影中的顾沉。
                “把证据交出来，今晚谁也别想离开码头！”顾沉沉声说道。
                林深冷笑一声：“你以为毁掉账本就能掩盖真相吗？”
            """.trimIndent()
        )

        val characters = listOf(
            CharacterAsset(
                id = "char_linshen",
                projectId = "proj_1",
                name = "林深",
                roleTag = "男主",
                appearancePrompt = "黑发青年",
                wardrobePrompt = "黑色风衣"
            ),
            CharacterAsset(
                id = "char_suwan",
                projectId = "proj_1",
                name = "苏晚",
                roleTag = "女主",
                appearancePrompt = "长发女子",
                wardrobePrompt = "米色大衣"
            ),
            CharacterAsset(
                id = "char_guchen",
                projectId = "proj_1",
                name = "顾沉",
                roleTag = "反派",
                appearancePrompt = "西装男子",
                wardrobePrompt = "深灰西装"
            )
        )

        val shots = listOf(
            StoryboardShot(
                id = "shot_1",
                episodeId = "ep_1",
                projectId = "proj_1",
                shotIndex = 0,
                characterIds = listOf("char_linshen", "char_guchen"),
                visualPrompt = "暴雨夜码头全景，林深与顾沉对峙",
                dialogue = "把证据交出来，今晚谁也别想离开码头！",
                narration = "暴雨倾盆而下。",
                durationSeconds = 6
            ),
            StoryboardShot(
                id = "shot_2",
                episodeId = "ep_1",
                projectId = "proj_1",
                shotIndex = 1,
                characterIds = listOf("char_linshen"),
                visualPrompt = "林深特写，神色冷静",
                dialogue = "你别得意太早。",
                narration = "",
                durationSeconds = 5
            )
        )

        val report = NovelFidelityChecker.analyze(episode, shots, characters)

        assertEquals(2, report.shotCount)
        assertEquals(11, report.estimatedTotalDurationSec)
        assertTrue(
            "Expected partial coverage in 40..80, got ${report.dialogueCoveragePercent}",
            report.dialogueCoveragePercent in 40..80
        )
        assertEquals(listOf("苏晚"), report.missingCharacterNames)
        assertTrue(report.suggestions.any { it.contains("苏晚") })
        assertTrue(report.summary.contains("2 个分镜"))
        assertTrue(report.summary.contains("11 秒"))
    }

    // --- 4. WebVTT, LRC & SRT round-trip parsing ---

    @Test
    fun exportWebVttExportLrcAndParseSrtEntriesRoundTrip() {
        val shots = listOf(
            StoryboardShot(
                id = "s1",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 0,
                visualPrompt = "空镜雨夜",
                dialogue = "",
                narration = "",
                durationSeconds = 2
            ),
            StoryboardShot(
                id = "s2",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 1,
                visualPrompt = "室内对话",
                dialogue = "这封信绝不能落到他们手里，我们必须立刻出发。",
                narration = "夜色渐深。",
                durationSeconds = 4
            ),
            StoryboardShot(
                id = "s3",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 2,
                visualPrompt = "转身离去",
                dialogue = "走吧！",
                narration = "",
                durationSeconds = 3
            )
        )

        val vttFile = File(testDir, "episode.vtt")
        SrtSubtitleExporter.exportWebVtt(shots, vttFile)
        assertTrue(vttFile.exists())
        val vttText = vttFile.readText(Charsets.UTF_8)
        assertTrue(vttText.startsWith("WEBVTT"))
        assertTrue(vttText.contains("00:00:02.000 -->"))
        assertTrue(vttText.contains("【旁白】夜色渐深。"))
        assertTrue(vttText.contains("走吧！"))

        val lrcFile = File(testDir, "episode.lrc")
        SrtSubtitleExporter.exportLrc(shots, lrcFile)
        assertTrue(lrcFile.exists())
        val lrcText = lrcFile.readText(Charsets.UTF_8)
        assertTrue(lrcText.contains("[00:02.00]【旁白】夜色渐深。"))
        assertTrue(lrcText.contains("[00:06.00]走吧！"))

        val srtFile = File(testDir, "episode.srt")
        SrtSubtitleExporter.exportSrt(shots = shots, outputFile = srtFile)
        val rawSrtWithBomAndCrlf = "\uFEFF" + srtFile.readText(Charsets.UTF_8).replace("\n", "\r\n")
        val parsedEntries = SrtSubtitleExporter.parseSrtEntries(rawSrtWithBomAndCrlf)

        assertEquals(3, parsedEntries.size)
        assertEquals(1, parsedEntries[0].index)
        assertEquals(2_000L, parsedEntries[0].startMs)
        assertTrue(parsedEntries[0].text.contains("【旁白】夜色渐深。"))
        assertEquals(2, parsedEntries[1].index)
        assertTrue(parsedEntries[1].text.contains("\n")) // wrapped multi-line CJK dialogue
        assertEquals(3, parsedEntries[2].index)
        assertEquals(6_000L, parsedEntries[2].startMs)
        assertEquals(9_000L, parsedEntries[2].endMs)
        assertEquals("走吧！", parsedEntries[2].text)
    }

    // --- 5. Six new cinematic SFX WAV synthesis ---

    @Test
    fun sixNewCinematicSfxGenerateValidNonSilentDistinctWavs() {
        val newCues = listOf(
            SfxCueType.RAIN_AMBIENT,
            SfxCueType.THUNDER_RUMBLE,
            SfxCueType.SWORD_CLASH,
            SfxCueType.FOOTSTEPS,
            SfxCueType.DOOR_CREAK,
            SfxCueType.WIND_HOWL
        )

        val signatures = mutableSetOf<Long>()
        for (cue in newCues) {
            assertEquals(cue, SfxCueType.fromId(cue.id))

            val wavFile = File(testDir, "sfx_${cue.id}.wav")
            val generated = BuiltInSfxSynthesizer.generateSfxWav(cue, wavFile)
            assertNotNull("Expected WAV file for ${cue.id}", generated)
            assertTrue(wavFile.exists())

            val bytes = wavFile.readBytes()
            assertTrue("WAV too short for ${cue.id}", bytes.size > 44)
            assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
            assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
            assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))

            val header = ByteBuffer.wrap(bytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
            val dataSize = header.getInt(40)
            assertEquals(44 + dataSize, bytes.size)
            assertEquals(16_000, header.getInt(24))
            assertEquals(1.toShort(), header.getShort(22))
            assertEquals(16.toShort(), header.getShort(34))

            val pcm = ByteBuffer.wrap(bytes, 44, dataSize).order(ByteOrder.LITTLE_ENDIAN)
            val sampleCount = dataSize / 2
            assertTrue(sampleCount > 8_000)

            var sumSq = 0.0
            var hash = 17L
            for (i in 0 until sampleCount) {
                val sample = pcm.getShort(i * 2).toDouble()
                sumSq += sample * sample
                if (i % 64 == 0) {
                    hash = hash * 31L + sample.toLong()
                }
            }
            val rms = sqrt(sumSq / sampleCount.toDouble())
            assertTrue("Expected audible non-silent RMS for ${cue.id}, got $rms", rms > 200.0)
            signatures.add(hash)
        }

        assertEquals(6, signatures.size)
    }

    private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
