package com.huangguo.drama.media

import androidx.media3.common.util.UnstableApi
import com.huangguo.drama.domain.NovelChapterParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

@androidx.annotation.OptIn(UnstableApi::class)
class Wave6NovelAndAudioStreamingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseFile_docxDisguisedAsTxtAndExtensionless_routesToDocxParser() {
        val documentXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>第一章 夜雨渡口</w:t></w:r></w:p>
                <w:p><w:r><w:t>滂沱大雨倾泻在青石码头，少年握紧佩剑静候渡船靠岸。远处的灯火在江雾中若隐若现，仿佛藏着不为人知的秘密。</w:t></w:r></w:p>
                <w:p><w:r><w:t>第二章 剑影惊澜</w:t></w:r></w:p>
                <w:p><w:r><w:t>船舱木门忽然被风推开，一道寒光掠过水面。少年横剑格挡，清脆的金属交鸣震散了四周的雨幕。</w:t></w:r></w:p>
              </w:body>
            </w:document>
        """.trimIndent()

        val disguisedTxt = File(tempFolder.root, "saf_docx_export.txt")
        writeZipArchive(
            file = disguisedTxt,
            entries = mapOf(
                "[Content_Types].xml" to "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>",
                "word/document.xml" to documentXml
            )
        )

        val extensionless = File(tempFolder.root, "saf_docx_no_suffix")
        disguisedTxt.copyTo(extensionless, overwrite = true)

        for (target in listOf(disguisedTxt, extensionless)) {
            val parsed = NovelChapterParser.parseFile(
                file = target,
                mergeTinyChaptersUnderChars = 0
            )
            assertEquals("伪装 DOCX (${target.name}) 应解析出 2 章", 2, parsed.chapters.size)
            assertEquals("第一章 夜雨渡口", parsed.chapters[0].title)
            assertTrue(parsed.chapters[0].content.contains("青石码头"))
            assertFalse("不应出现 ZIP 二进制乱码", parsed.chapters[0].content.contains("PK"))
            assertEquals("第二章 剑影惊澜", parsed.chapters[1].title)
            assertTrue(parsed.chapters[1].content.contains("横剑格挡"))
        }
    }

    @Test
    fun parseFile_epubDisguisedAsTxtAndExtensionless_routesToEpubParser() {
        val containerXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
        """.trimIndent()

        val contentOpf = """
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>星海纪元</dc:title>
              </metadata>
              <manifest>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="ch1"/>
                <itemref idref="ch2"/>
              </spine>
            </package>
        """.trimIndent()

        val ch1Xhtml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
              <head><title>第一章 启航轨道</title></head>
              <body>
                <h1>第一章 启航轨道</h1>
                <p>引力井边缘的深空港灯火通明，探索舰缓缓脱离对接架，主引擎点亮幽蓝尾焰。</p>
              </body>
            </html>
        """.trimIndent()

        val ch2Xhtml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
              <head><title>第二章 跃迁信号</title></head>
              <body>
                <h1>第二章 跃迁信号</h1>
                <p>舰桥雷达捕获到一段规律脉冲，导航官迅速锁定坐标，准备执行首次超空间跃迁。</p>
              </body>
            </html>
        """.trimIndent()

        val disguisedTxt = File(tempFolder.root, "saf_epub_export.txt")
        writeZipArchive(
            file = disguisedTxt,
            entries = mapOf(
                "mimetype" to "application/epub+zip",
                "META-INF/container.xml" to containerXml,
                "OEBPS/content.opf" to contentOpf,
                "OEBPS/ch1.xhtml" to ch1Xhtml,
                "OEBPS/ch2.xhtml" to ch2Xhtml
            )
        )

        val extensionless = File(tempFolder.root, "saf_epub_no_suffix")
        disguisedTxt.copyTo(extensionless, overwrite = true)

        for (target in listOf(disguisedTxt, extensionless)) {
            val parsed = NovelChapterParser.parseFile(
                file = target,
                mergeTinyChaptersUnderChars = 0
            )
            assertEquals("星海纪元", parsed.bookTitle)
            assertEquals("伪装 EPUB (${target.name}) 应解析出 2 章", 2, parsed.chapters.size)
            assertEquals("第一章 启航轨道", parsed.chapters[0].title)
            assertTrue(parsed.chapters[0].content.contains("深空港灯火通明"))
            assertFalse("不应残留 HTML 标签或 ZIP 头", parsed.chapters[0].content.contains("<html>"))
            assertEquals("第二章 跃迁信号", parsed.chapters[1].title)
            assertTrue(parsed.chapters[1].content.contains("超空间跃迁"))
        }
    }

    @Test
    fun splitBySilence_streamingWavWithSilenceGaps_outputsValid16BitPcmWavSlices() {
        val sampleRate = 16_000
        val channels = 2
        val sourceWav = File(tempFolder.root, "streaming_stereo_chapter.wav")
        // 3 段有声正弦波（各 3500ms）+ 2 段静音气口（各 600ms），总时长 11700ms，立体声 16-bit PCM
        writeMultiSegmentPcm16Wav(
            file = sourceWav,
            sampleRate = sampleRate,
            channels = channels,
            parts = listOf(
                WavePart(durationMs = 3_500L, frequencyHz = 440.0, amplitude = 0.50),
                WavePart(durationMs = 600L, frequencyHz = 0.0, amplitude = 0.0),
                WavePart(durationMs = 3_500L, frequencyHz = 587.33, amplitude = 0.50),
                WavePart(durationMs = 600L, frequencyHz = 0.0, amplitude = 0.0),
                WavePart(durationMs = 3_500L, frequencyHz = 659.25, amplitude = 0.50)
            )
        )

        val outputDir = File(tempFolder.root, "streaming_clips")
        val result = AudioFirstChapterSplitter.splitBySilence(
            projectId = "proj_stream",
            episodeId = "ep_stream_1",
            sourceWavFile = sourceWav,
            outputDir = outputDir,
            targetShotMs = 4_500L,
            maxShotMs = 9_000L,
            minShotMs = 1_500L,
            windowMs = 50L,
            silenceRmsThreshold = 0.015,
            minSilenceMs = 350L
        )

        assertNull("合法 16-bit PCM WAV 不应产生错误诊断信息", result.diagnosticMessage)
        assertEquals(AudioFirstChapterSplitter.MODE_SILENCE, result.mode)
        assertEquals(11_700L, result.totalDurationMs)
        assertEquals(3, result.segments.size)
        assertEquals(3, result.shots.size)

        // 切点应分别落在两段静音区间内
        assertTrue(result.segments[0].endMs in 3_500L..4_100L)
        assertTrue(result.segments[1].endMs in 7_600L..8_200L)
        assertEquals(11_700L, result.segments[2].endMs)

        var totalSegDuration = 0L
        for (segment in result.segments) {
            val clipped = segment.clippedWavFile
            assertNotNull("切片 WAV 文件不应为空", clipped)
            assertValid16BitPcmWav(
                wavFile = clipped!!,
                expectedSampleRate = sampleRate,
                expectedChannels = channels,
                expectedDurationMs = segment.durationMs
            )
            totalSegDuration += segment.durationMs
        }
        assertEquals(11_700L, totalSegDuration)
    }

    @Test
    fun splitBySilence_non16BitAndNonPcmWav_returnsClearDiagnosticMessage() {
        val outputDir = File(tempFolder.root, "diag_clips")

        // 1. 24-bit PCM WAV
        val wav24Bit = File(tempFolder.root, "pcm_24bit.wav")
        writeCustomWav(
            file = wav24Bit,
            audioFormat = 1,
            channels = 1,
            sampleRate = 16_000,
            bitsPerSample = 24,
            durationMs = 2_000L
        )
        val res24 = AudioFirstChapterSplitter.splitBySilence(
            projectId = "proj_diag",
            episodeId = "ep_24bit",
            sourceWavFile = wav24Bit,
            outputDir = outputDir
        )
        assertTrue(res24.segments.isEmpty())
        assertTrue(res24.shots.isEmpty())
        assertNotNull("24-bit PCM WAV 应返回明确诊断提示", res24.diagnosticMessage)
        assertTrue(res24.diagnosticMessage!!.contains("16-bit PCM WAV"))
        assertTrue(res24.diagnosticMessage!!.contains("24-bit"))

        // 2. IEEE Float WAV (audioFormat = 3)
        val wavFloat32 = File(tempFolder.root, "ieee_float32.wav")
        writeCustomWav(
            file = wavFloat32,
            audioFormat = 3,
            channels = 1,
            sampleRate = 16_000,
            bitsPerSample = 32,
            durationMs = 2_000L
        )
        val resFloat = AudioFirstChapterSplitter.splitBySilence(
            projectId = "proj_diag",
            episodeId = "ep_float32",
            sourceWavFile = wavFloat32,
            outputDir = outputDir
        )
        assertTrue(resFloat.segments.isEmpty())
        assertTrue(resFloat.shots.isEmpty())
        assertNotNull("非 PCM WAV 应返回明确诊断提示", resFloat.diagnosticMessage)
        assertTrue(resFloat.diagnosticMessage!!.contains("16-bit PCM WAV"))
    }

    @Test
    fun slicePcmWav_streamingChannelCopy_outputsExactValid16BitWav() {
        val sampleRate = 16_000
        val sourceWav = File(tempFolder.root, "slice_source.wav")
        writeMultiSegmentPcm16Wav(
            file = sourceWav,
            sampleRate = sampleRate,
            channels = 1,
            parts = listOf(
                WavePart(durationMs = 6_000L, frequencyHz = 320.0, amplitude = 0.45)
            )
        )

        val outWav = File(tempFolder.root, "slice_out/clip_2000_4500.wav")
        val ok = AudioFirstChapterSplitter.slicePcmWav(
            sourceWav = sourceWav,
            startMs = 2_000L,
            endMs = 4_500L,
            outputWav = outWav
        )
        assertTrue(ok)
        assertValid16BitPcmWav(
            wavFile = outWav,
            expectedSampleRate = sampleRate,
            expectedChannels = 1,
            expectedDurationMs = 2_500L
        )
    }

    private data class WavePart(
        val durationMs: Long,
        val frequencyHz: Double,
        val amplitude: Double
    )

    private fun writeZipArchive(file: File, entries: Map<String, String>) {
        file.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
    }

    private fun writeMultiSegmentPcm16Wav(
        file: File,
        sampleRate: Int,
        channels: Int,
        parts: List<WavePart>
    ) {
        val blockAlign = channels * 2
        val totalFrames = parts.sumOf { ((sampleRate.toLong() * it.durationMs) / 1000L).toInt() }
        val dataSizeBytes = totalFrames * blockAlign
        val header = buildWavHeader(
            audioFormat = 1,
            channels = channels,
            sampleRate = sampleRate,
            bitsPerSample = 16,
            dataSizeBytes = dataSizeBytes
        )

        val pcmBytes = ByteArray(dataSizeBytes)
        var frameCursor = 0
        for (part in parts) {
            val partFrames = ((sampleRate.toLong() * part.durationMs) / 1000L).toInt()
            for (i in 0 until partFrames) {
                val sample = if (part.amplitude <= 0.0 || part.frequencyHz <= 0.0) {
                    0
                } else {
                    val angle = 2.0 * PI * part.frequencyHz * (i.toDouble() / sampleRate.toDouble())
                    (sin(angle) * part.amplitude * 32767.0)
                        .roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                }
                val frameOffset = frameCursor * blockAlign
                for (ch in 0 until channels) {
                    val offset = frameOffset + ch * 2
                    pcmBytes[offset] = (sample and 0xFF).toByte()
                    pcmBytes[offset + 1] = ((sample ushr 8) and 0xFF).toByte()
                }
                frameCursor++
            }
        }

        file.parentFile?.mkdirs()
        file.outputStream().use { out ->
            out.write(header)
            out.write(pcmBytes)
        }
    }

    private fun writeCustomWav(
        file: File,
        audioFormat: Int,
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        durationMs: Long
    ) {
        val blockAlign = channels * (bitsPerSample / 8)
        val totalFrames = ((sampleRate.toLong() * durationMs) / 1000L).toInt()
        val dataSizeBytes = totalFrames * blockAlign
        val header = buildWavHeader(
            audioFormat = audioFormat,
            channels = channels,
            sampleRate = sampleRate,
            bitsPerSample = bitsPerSample,
            dataSizeBytes = dataSizeBytes
        )
        file.parentFile?.mkdirs()
        file.outputStream().use { out ->
            out.write(header)
            out.write(ByteArray(dataSizeBytes))
        }
    }

    private fun buildWavHeader(
        audioFormat: Int,
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        dataSizeBytes: Int
    ): ByteArray {
        val blockAlign = channels * (bitsPerSample / 8)
        val byteRate = sampleRate * blockAlign
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSizeBytes)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(audioFormat.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSizeBytes)
        }.array()
    }

    private fun assertValid16BitPcmWav(
        wavFile: File,
        expectedSampleRate: Int,
        expectedChannels: Int,
        expectedDurationMs: Long
    ) {
        assertTrue("WAV 文件应存在: ${wavFile.absolutePath}", wavFile.exists())
        assertTrue("WAV 文件长度应大于 44 字节", wavFile.length() > 44L)
        val bytes = wavFile.readBytes()
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + (bytes.size - 44), buf.getInt(4))
        assertEquals(1, buf.getShort(20).toInt() and 0xFFFF) // PCM
        assertEquals(expectedChannels, buf.getShort(22).toInt() and 0xFFFF)
        assertEquals(expectedSampleRate, buf.getInt(24))
        assertEquals(expectedChannels * 2, buf.getShort(32).toInt() and 0xFFFF)
        assertEquals(16, buf.getShort(34).toInt() and 0xFFFF)
        assertEquals(bytes.size - 44, buf.getInt(40))

        val actualDurationMs = GainAndFadeAudioProcessor.readWavDurationMs(wavFile)
        assertTrue(
            "WAV 实际时长($actualDurationMs)应与预期($expectedDurationMs)一致",
            abs(actualDurationMs - expectedDurationMs) <= 5L
        )
    }
}
