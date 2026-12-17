package com.huangguo.drama.data

import com.huangguo.drama.agent.currentAgentExports
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DramaRepositoryWave8ExtensionsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun makeShot(
        id: String,
        shotIndex: Int,
        updatedAt: Long = 1000L
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = shotIndex,
        visualPrompt = "Prompt for $id",
        dialogue = "Dialogue for $id",
        updatedAt = updatedAt
    )

    // ==================== 1. Reordering index math ====================

    @Test
    fun computeReorderedShots_moveForward_updatesOrderAndSequentialShotIndex() {
        val shots = listOf(
            makeShot("s1", 1),
            makeShot("s2", 2),
            makeShot("s3", 3),
            makeShot("s4", 4)
        )

        val reordered = computeReorderedShots(shots, fromIndex = 0, toIndex = 2, updatedAt = 5000L)

        assertEquals(listOf("s2", "s3", "s1", "s4"), reordered.map { it.id })
        assertEquals(listOf(1, 2, 3, 4), reordered.map { it.shotIndex })
        assertEquals(5000L, reordered[0].updatedAt)
        assertEquals(5000L, reordered[1].updatedAt)
        assertEquals(5000L, reordered[2].updatedAt)
        // s4 stayed at index 3 (shotIndex 4), untouched
        assertEquals(1000L, reordered[3].updatedAt)
    }

    @Test
    fun computeReorderedShots_moveBackward_updatesOrderAndSequentialShotIndex() {
        val shots = listOf(
            makeShot("s1", 1),
            makeShot("s2", 2),
            makeShot("s3", 3),
            makeShot("s4", 4)
        )

        val reordered = computeReorderedShots(shots, fromIndex = 3, toIndex = 1, updatedAt = 6000L)

        assertEquals(listOf("s1", "s4", "s2", "s3"), reordered.map { it.id })
        assertEquals(listOf(1, 2, 3, 4), reordered.map { it.shotIndex })
        assertEquals(1000L, reordered[0].updatedAt)
        assertEquals(6000L, reordered[1].updatedAt)
        assertEquals(6000L, reordered[2].updatedAt)
        assertEquals(6000L, reordered[3].updatedAt)
    }

    @Test
    fun computeReorderedShots_sameIndex_preservesOrderAndNormalizesNonSequentialIndices() {
        val shots = listOf(
            makeShot("s1", 10),
            makeShot("s2", 20),
            makeShot("s3", 30)
        )

        val reordered = computeReorderedShots(shots, fromIndex = 1, toIndex = 1, updatedAt = 7000L)

        assertEquals(listOf("s1", "s2", "s3"), reordered.map { it.id })
        assertEquals(listOf(1, 2, 3), reordered.map { it.shotIndex })
        assertTrue(reordered.all { it.updatedAt == 7000L })
    }

    @Test
    fun computeReorderedShots_sameIndexAlreadySequential_returnsUnchangedShots() {
        val shots = listOf(
            makeShot("s1", 1, updatedAt = 1000L),
            makeShot("s2", 2, updatedAt = 1000L)
        )

        val reordered = computeReorderedShots(shots, fromIndex = 0, toIndex = 0, updatedAt = 9000L)

        assertEquals(shots, reordered)
    }

    @Test(expected = IllegalArgumentException::class)
    fun computeReorderedShots_emptyList_throws() {
        computeReorderedShots(emptyList(), fromIndex = 0, toIndex = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun computeReorderedShots_negativeFromIndex_throws() {
        computeReorderedShots(listOf(makeShot("s1", 1)), fromIndex = -1, toIndex = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun computeReorderedShots_outOfBoundsToIndex_throws() {
        computeReorderedShots(listOf(makeShot("s1", 1), makeShot("s2", 2)), fromIndex = 0, toIndex = 2)
    }

    // ==================== 2. Filename sanitization & archive naming ====================

    @Test
    fun sanitizeArchiveFilenameSegment_preservesChineseAndStripsIllegalChars() {
        assertEquals(
            "霸总归来_第1季",
            sanitizeArchiveFilenameSegment("  霸总归来 / 第1季:*?\"<>|  ")
        )
        assertEquals(
            "Cyber_Drama-2026",
            sanitizeArchiveFilenameSegment("Cyber  Drama-2026\n\t")
        )
        assertEquals(
            "project",
            sanitizeArchiveFilenameSegment("   ///:::**   ", fallback = "project")
        )
    }

    @Test
    fun sanitizeArchiveFilenameSegment_respectsMaxLengthAndTrimsTrailingDots() {
        val longName = "A".repeat(80)
        val sanitized = sanitizeArchiveFilenameSegment(longName, maxLength = 24)
        assertEquals(24, sanitized.length)
        assertEquals("demo", sanitizeArchiveFilenameSegment("...demo..."))
    }

    @Test
    fun formatEpisodeCode_padsTwoDigitsAndClampsNonPositive() {
        assertEquals("EP01", formatEpisodeCode(0))
        assertEquals("EP01", formatEpisodeCode(-5))
        assertEquals("EP01", formatEpisodeCode(1))
        assertEquals("EP09", formatEpisodeCode(9))
        assertEquals("EP12", formatEpisodeCode(12))
        assertEquals("EP105", formatEpisodeCode(105))
    }

    @Test
    fun buildArchiveEpisodeFileName_formatsSanitizedProjectAndEpisode() {
        assertEquals(
            "战神归来_终章_EP01.cbz",
            buildArchiveEpisodeFileName("战神归来: 终章?", episodeNumber = 1, extension = ".CBZ")
        )
        assertEquals(
            "战神归来_EP01.cbz",
            buildArchiveEpisodeFileName("战神归来", episodeNumber = 1, extension = "cbz")
        )
        assertEquals(
            "project_EP03.pdf",
            buildArchiveEpisodeFileName("   ", episodeNumber = 3, extension = "")
        )
    }

    @Test
    fun allocateUniqueArchiveFileName_avoidsCollisionsCaseInsensitively() {
        val used = HashSet<String>()
        val first = allocateUniqueArchiveFileName("逆袭人生", 1, "cbz", used)
        val second = allocateUniqueArchiveFileName("逆袭人生", 1, "CBZ", used)
        val third = allocateUniqueArchiveFileName("逆袭人生", 1, "cbz", used)

        assertEquals("逆袭人生_EP01.cbz", first)
        assertEquals("逆袭人生_EP01_2.cbz", second)
        assertEquals("逆袭人生_EP01_3.cbz", third)
    }

    @Test
    fun currentExports_requireMatchingProjectAndFreshExportDistinctFromKeyframe() {
        val pdf = tempFolder.newFile("chapter.PDF").apply { writeText("%PDF-1.4\n1 0 obj\nendobj\n%%EOF\n") }
        val episode = Episode("ep_1", "proj_1", 1, "第一章", "", exportedComicPath = pdf.absolutePath, exportedAt = 1000L)
        val shot = makeShot("s1", 1)
        fun exports(ep: Episode = episode, item: StoryboardShot = shot) =
            currentAgentExports("proj_1", listOf(ep), listOf(item))

        assertEquals(listOf(episode), exports())
        assertTrue(exports(episode.copy(projectId = "other")).isEmpty())
        assertTrue(exports(episode.copy(exportedAt = 0L)).isEmpty())
        assertTrue(exports(item = shot.copy(updatedAt = 1001L)).isEmpty())
        assertTrue(exports(item = shot.copy(keyframeLocalPath = pdf.absolutePath)).isEmpty())
    }

    @Test
    fun currentExports_rejectMissingEmptyCorruptAndLegacyFiles() {
        val episode = Episode("ep_1", "proj_1", 1, "第一章", "", exportedAt = 1000L)
        val files = listOf(
            File(tempFolder.root, "missing.pdf"), tempFolder.newFile("empty.pdf"),
            tempFolder.newFile("broken.pdf").apply { writeText("%PDF-1.4 incomplete document") },
            tempFolder.newFile("broken.cbz").apply { writeText("invalid archive") },
            tempFolder.newFile("legacy.mp4").apply { writeText("%PDF-1.4\n1 0 obj\nendobj\n%%EOF\n") }
        )
        files.forEach { file ->
            val candidate = episode.copy(exportedComicPath = file.absolutePath)
            assertTrue(file.name, currentAgentExports("proj_1", listOf(candidate), emptyList()).isEmpty())
        }
    }

    @Test
    fun comicAspectRatios_useComicCanvasDimensions() {
        val sizes = mapOf(
            "3:4" to "960x1280", "9:16" to "720x1280", "16:9" to "1280x720",
            "4:3" to "1024x768", "1:1" to "1024x1024", "21:9" to "1344x576"
        )
        sizes.forEach { (ratio, size) -> assertEquals(size, ComicAspectRatio.fromRatio(ratio).imageSize) }
    }

    @Test
    fun aggregateBatchArchiveReport_aggregatesCountsBytesAndDefensivelyCopies() {
        val outDir = tempFolder.newFolder("archive_out")
        val succeededInput = mutableListOf(
            ArchivedEpisodeEntry(
                episodeId = "ep_1",
                episodeNumber = 1,
                episodeTitle = "第一章",
                sourceFilePath = "/tmp/ep1.cbz",
                archivedFilePath = File(outDir, "漫画_EP01.cbz").absolutePath,
                bytesCopied = 1024L
            ),
            ArchivedEpisodeEntry(
                episodeId = "ep_2",
                episodeNumber = 2,
                episodeTitle = "第二章",
                sourceFilePath = "/tmp/ep2.cbz",
                archivedFilePath = File(outDir, "漫画_EP02.cbz").absolutePath,
                bytesCopied = 2048L
            )
        )
        val missingInput = mutableListOf("ep_3")
        val failedInput = linkedMapOf("ep_4" to "磁盘空间不足")

        val report = aggregateBatchArchiveReport(
            projectId = "proj_1",
            projectTitle = "漫画",
            outputDir = outDir,
            requestedCount = 4,
            succeeded = succeededInput,
            missing = missingInput,
            failed = failedInput
        )

        // Mutating original collections must not affect report
        succeededInput.clear()
        missingInput.clear()
        failedInput.clear()

        assertEquals("proj_1", report.projectId)
        assertEquals("漫画", report.projectTitle)
        assertEquals(outDir.absolutePath, report.outputDirPath)
        assertEquals(4, report.requestedCount)
        assertEquals(2, report.succeededCount)
        assertEquals(1, report.missingCount)
        assertEquals(1, report.failedCount)
        assertEquals(3072L, report.totalBytesCopied)
        assertEquals(listOf("ep_3"), report.missingEpisodeIds)
        assertEquals("磁盘空间不足", report.failedEpisodes["ep_4"])
    }

    @Test
    fun aggregateBatchArchiveReport_handlesEmptyAndClampsNegativeBytes() {
        val outDir = tempFolder.newFolder("archive_empty")
        val report = aggregateBatchArchiveReport(
            projectId = "proj_2",
            projectTitle = "空项目",
            outputDir = outDir,
            requestedCount = -1,
            succeeded = listOf(
                ArchivedEpisodeEntry(
                    episodeId = "ep_x",
                    episodeNumber = 1,
                    episodeTitle = "测试",
                    sourceFilePath = "/tmp/x.cbz",
                    archivedFilePath = File(outDir, "空项目_EP01.cbz").absolutePath,
                    bytesCopied = -50L
                )
            ),
            missing = emptyList(),
            failed = emptyMap()
        )

        assertEquals(0, report.requestedCount)
        assertEquals(1, report.succeededCount)
        assertEquals(0, report.missingCount)
        assertEquals(0, report.failedCount)
        assertEquals(0L, report.totalBytesCopied)
    }
}
