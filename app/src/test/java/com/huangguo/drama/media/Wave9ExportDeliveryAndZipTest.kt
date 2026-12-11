package com.huangguo.drama.media

import com.huangguo.drama.data.ArchivedEpisodeEntry
import com.huangguo.drama.data.BatchArchiveEpisodeReport
import com.huangguo.drama.data.aggregateBatchArchiveReport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class Wave9ExportDeliveryAndZipTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // region inferMimeType

    @Test
    fun inferMimeType_mapsAllSupportedExtensionsAndDefaults() {
        assertEquals("video/mp4", ExportDeliveryHelper.inferMimeType(File("ep01.mp4")))
        assertEquals("application/zip", ExportDeliveryHelper.inferMimeType(File("archive.zip")))
        assertEquals("application/pdf", ExportDeliveryHelper.inferMimeType(File("storyboard.pdf")))
        assertEquals("text/html", ExportDeliveryHelper.inferMimeType(File("preview.html")))

        assertEquals("text/plain", ExportDeliveryHelper.inferMimeType(File("subs.srt")))
        assertEquals("text/plain", ExportDeliveryHelper.inferMimeType(File("subs.vtt")))
        assertEquals("text/plain", ExportDeliveryHelper.inferMimeType(File("subs.ass")))
        assertEquals("text/plain", ExportDeliveryHelper.inferMimeType(File("notes.md")))
        assertEquals("text/plain", ExportDeliveryHelper.inferMimeType(File("sheet.csv")))
        assertEquals("text/plain", ExportDeliveryHelper.inferMimeType(File("timeline.fcpxml")))

        assertEquals("application/octet-stream", ExportDeliveryHelper.inferMimeType(File("backup.hgcfg")))
        assertEquals("audio/*", ExportDeliveryHelper.inferMimeType(File("voice.wav")))
        assertEquals("audio/*", ExportDeliveryHelper.inferMimeType(File("bgm.mp3")))

        assertEquals("application/octet-stream", ExportDeliveryHelper.inferMimeType(File("unknown.bin")))
        assertEquals("application/octet-stream", ExportDeliveryHelper.inferMimeType(File("no_extension")))
    }

    @Test
    fun inferMimeType_isCaseInsensitive() {
        assertEquals("video/mp4", ExportDeliveryHelper.inferMimeType(File("EP01.MP4")))
        assertEquals("application/zip", ExportDeliveryHelper.inferMimeType(File("Pack.Zip")))
        assertEquals("application/pdf", ExportDeliveryHelper.inferMimeType(File("Report.PDF")))
        assertEquals("text/html", ExportDeliveryHelper.inferMimeType(File("Index.HTML")))
        assertEquals("text/plain", ExportDeliveryHelper.inferMimeType(File("Timeline.FCPXML")))
        assertEquals("audio/*", ExportDeliveryHelper.inferMimeType(File("Track.WAV")))
        assertEquals("audio/*", ExportDeliveryHelper.inferMimeType(File("Bgm.MP3")))
    }

    // endregion

    // region streamPackFilesToStoredZip

    @Test
    fun streamPackFilesToStoredZip_packsWithStoredMethodValidCrcAndExactBytes() {
        val ep1Bytes = ByteArray(128 * 1024) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val ep2Bytes = ByteArray(96 * 1024 + 13) { idx -> ((idx * 17 + 3) and 0xFF).toByte() }
        val srtBytes = "1\n00:00:00,000 --> 00:00:02,500\n你好，黄果短剧！\n".toByteArray(Charsets.UTF_8)

        val ep1File = File(tempFolder.root, "Drama_EP01.mp4").apply { writeBytes(ep1Bytes) }
        val ep2File = File(tempFolder.root, "Drama_EP02.mp4").apply { writeBytes(ep2Bytes) }
        val srtFile = File(tempFolder.root, "Drama_EP01.srt").apply { writeBytes(srtBytes) }
        val outZip = File(tempFolder.root, "out/bundle.zip")

        val result = ExportDeliveryHelper.streamPackFilesToStoredZip(
            files = listOf(ep1File, ep2File, srtFile),
            outputZip = outZip
        )

        assertTrue("打包应成功: ${result.exceptionOrNull()}", result.isSuccess)
        val packedZip = result.getOrThrow()
        assertEquals(outZip.absolutePath, packedZip.absolutePath)
        assertTrue(packedZip.exists() && packedZip.length() > 0L)

        val expectedByName = mapOf(
            "Drama_EP01.mp4" to ep1Bytes,
            "Drama_EP02.mp4" to ep2Bytes,
            "Drama_EP01.srt" to srtBytes
        )

        ZipFile(packedZip).use { zipFile ->
            val entries = zipFile.entries().toList()
            assertEquals(expectedByName.size, entries.size)
            for ((name, expectedBytes) in expectedByName) {
                val entry = zipFile.getEntry(name)
                assertNotNull("缺少 ZIP 条目: $name", entry)
                assertEquals("条目必须使用 ZipEntry.STORED: $name", ZipEntry.STORED, entry.method)
                assertEquals(expectedBytes.size.toLong(), entry.size)
                assertEquals(expectedBytes.size.toLong(), entry.compressedSize)

                val crc = CRC32().apply { update(expectedBytes) }.value
                assertEquals("CRC32 应匹配: $name", crc, entry.crc)

                val actualBytes = zipFile.getInputStream(entry).use { it.readBytes() }
                assertArrayEquals("条目字节内容应完全一致: $name", expectedBytes, actualBytes)
            }
        }
    }

    @Test
    fun streamPackFilesToStoredZip_deduplicatesConflictingEntryNames() {
        val dirA = tempFolder.newFolder("dirA")
        val dirB = tempFolder.newFolder("dirB")
        val fileA = File(dirA, "clip.mp4").apply { writeBytes("payload-A".toByteArray()) }
        val fileB = File(dirB, "clip.mp4").apply { writeBytes("payload-B".toByteArray()) }
        val outZip = File(tempFolder.root, "dedup.zip")

        val result = ExportDeliveryHelper.streamPackFilesToStoredZip(listOf(fileA, fileB), outZip)
        assertTrue(result.isSuccess)

        ZipFile(outZip).use { zipFile ->
            val names = zipFile.entries().toList().map { it.name }
            assertEquals(2, names.size)
            assertTrue("应包含 clip.mp4: $names", "clip.mp4" in names)
            assertTrue("应包含去重条目 clip_2.mp4: $names", "clip_2.mp4" in names)
            assertEquals(ZipEntry.STORED, zipFile.getEntry("clip.mp4").method)
            assertEquals(ZipEntry.STORED, zipFile.getEntry("clip_2.mp4").method)
            assertEquals("payload-A", zipFile.getInputStream(zipFile.getEntry("clip.mp4")).use { it.readBytes().decodeToString() })
            assertEquals("payload-B", zipFile.getInputStream(zipFile.getEntry("clip_2.mp4")).use { it.readBytes().decodeToString() })
        }
    }

    @Test
    fun streamPackFilesToStoredZip_failsWhenNoValidNonEmptyFilesExist() {
        val missing = File(tempFolder.root, "missing.mp4")
        val empty = File(tempFolder.root, "empty.mp4").apply { createNewFile() }
        val outZip = File(tempFolder.root, "should_not_exist.zip")

        val emptyListResult = ExportDeliveryHelper.streamPackFilesToStoredZip(emptyList(), outZip)
        assertTrue(emptyListResult.isFailure)
        assertFalse(outZip.exists())

        val invalidFilesResult = ExportDeliveryHelper.streamPackFilesToStoredZip(listOf(missing, empty), outZip)
        assertTrue(invalidFilesResult.isFailure)
        assertFalse(outZip.exists())
    }

    // endregion

    // region BatchArchiveEpisodeReport.archiveZipPath

    @Test
    fun batchArchiveEpisodeReport_defaultsArchiveZipPathToEmptyAndPreservesExplicitPath() {
        val defaultReport = BatchArchiveEpisodeReport(
            projectId = "proj_1",
            projectTitle = "测试短剧",
            outputDirPath = tempFolder.root.absolutePath,
            requestedCount = 1,
            succeededEpisodes = emptyList(),
            missingEpisodeIds = listOf("ep_1"),
            failedEpisodes = emptyMap(),
            totalBytesCopied = 0L
        )
        assertEquals("", defaultReport.archiveZipPath)

        val ep1 = File(tempFolder.root, "测试短剧_EP01.mp4").apply { writeBytes(ByteArray(2048) { 0x2A }) }
        val ep2 = File(tempFolder.root, "测试短剧_EP02.mp4").apply { writeBytes(ByteArray(4096) { 0x55 }) }
        val zipOut = File(tempFolder.root, "测试短剧_archive_2ep.zip")
        val packedZip = ExportDeliveryHelper.streamPackFilesToStoredZip(listOf(ep1, ep2), zipOut).getOrThrow()

        val entries = listOf(
            ArchivedEpisodeEntry(
                episodeId = "ep_1",
                episodeNumber = 1,
                episodeTitle = "第一集",
                sourceFilePath = ep1.absolutePath,
                archivedFilePath = ep1.absolutePath,
                bytesCopied = ep1.length()
            ),
            ArchivedEpisodeEntry(
                episodeId = "ep_2",
                episodeNumber = 2,
                episodeTitle = "第二集",
                sourceFilePath = ep2.absolutePath,
                archivedFilePath = ep2.absolutePath,
                bytesCopied = ep2.length()
            )
        )

        val report = aggregateBatchArchiveReport(
            projectId = "proj_1",
            projectTitle = "测试短剧",
            outputDir = tempFolder.root,
            requestedCount = 2,
            succeeded = entries,
            missing = emptyList(),
            failed = emptyMap(),
            archiveZipPath = packedZip.absolutePath
        )

        assertEquals(packedZip.absolutePath, report.archiveZipPath)
        assertEquals(2, report.succeededCount)
        assertEquals(6144L, report.totalBytesCopied)

        ZipFile(File(report.archiveZipPath)).use { zipFile ->
            assertEquals(2, zipFile.size())
            assertEquals(ZipEntry.STORED, zipFile.getEntry(ep1.name).method)
            assertEquals(ZipEntry.STORED, zipFile.getEntry(ep2.name).method)
        }
    }

    // endregion
}
