package com.huangguo.drama.media

import com.huangguo.drama.ui.workbench.MAX_BATCH_ARCHIVE_EPISODES
import com.huangguo.drama.ui.workbench.buildBatchArchiveFileName
import com.huangguo.drama.ui.workbench.resolveOppositeReframeAspect
import com.huangguo.drama.ui.workbench.validateBatchEpisodeSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Calendar
import java.util.TimeZone

class Wave8AssembleExportLogicTest {

    // region resolveOppositeReframeAspect

    @Test
    fun resolveOppositeReframeAspect_togglesStandardLandscapeAndPortrait() {
        assertEquals("9:16", resolveOppositeReframeAspect("16:9"))
        assertEquals("16:9", resolveOppositeReframeAspect("9:16"))
        assertEquals("9:16", resolveOppositeReframeAspect("21:9"))
    }

    @Test
    fun resolveOppositeReframeAspect_isInvolutionForPrimaryRatios() {
        assertEquals("16:9", resolveOppositeReframeAspect(resolveOppositeReframeAspect("16:9")))
        assertEquals("9:16", resolveOppositeReframeAspect(resolveOppositeReframeAspect("9:16")))
    }

    @Test
    fun resolveOppositeReframeAspect_handlesEnumNamesKeywordsAndWhitespace() {
        assertEquals("16:9", resolveOppositeReframeAspect("PORTRAIT_9_16"))
        assertEquals("16:9", resolveOppositeReframeAspect(" 9 : 16 "))
        assertEquals("16:9", resolveOppositeReframeAspect("9x16 竖屏"))
        assertEquals("16:9", resolveOppositeReframeAspect("vertical"))
        assertEquals("9:16", resolveOppositeReframeAspect("LANDSCAPE_16_9"))
        assertEquals("9:16", resolveOppositeReframeAspect("CINEMA_21_9"))
        assertEquals("9:16", resolveOppositeReframeAspect(" 16 : 9 "))
        assertEquals("9:16", resolveOppositeReframeAspect("horizontal 横屏"))
    }

    @Test
    fun resolveOppositeReframeAspect_handlesGenericNumericRatios() {
        assertEquals("16:9", resolveOppositeReframeAspect("3:4"))
        assertEquals("16:9", resolveOppositeReframeAspect("4:5"))
        assertEquals("16:9", resolveOppositeReframeAspect("1080:1920"))
        assertEquals("9:16", resolveOppositeReframeAspect("4:3"))
        assertEquals("9:16", resolveOppositeReframeAspect("1920:1080"))
        assertEquals("9:16", resolveOppositeReframeAspect("1:1"))
    }

    @Test
    fun resolveOppositeReframeAspect_fallsBackSafelyForNullBlankOrInvalidInputs() {
        assertEquals("9:16", resolveOppositeReframeAspect(null))
        assertEquals("9:16", resolveOppositeReframeAspect(""))
        assertEquals("9:16", resolveOppositeReframeAspect("   "))
        assertEquals("9:16", resolveOppositeReframeAspect("0:0"))
        assertEquals("9:16", resolveOppositeReframeAspect("-9:16"))
        assertEquals("9:16", resolveOppositeReframeAspect("unknown_ratio"))
    }

    // endregion

    // region buildBatchArchiveFileName

    @Test
    fun buildBatchArchiveFileName_formatsDeterministicUtcZipNameForChineseAndEnglishTitles() {
        val fixedUtcMillis = utcMillis(2026, Calendar.DECEMBER, 11, 8, 30, 45)
        assertEquals(
            "重生之短剧帝国_batch_6ep_20261211_083045.zip",
            buildBatchArchiveFileName("重生之短剧帝国", 6, fixedUtcMillis)
        )
        assertEquals(
            "Cyber_Drama_S1_batch_12ep_20261211_083045.zip",
            buildBatchArchiveFileName("Cyber Drama S1", 12, fixedUtcMillis)
        )
    }

    @Test
    fun buildBatchArchiveFileName_sanitizesPathSeparatorsIllegalCharsAndTraversal() {
        val fixedUtcMillis = utcMillis(2026, Calendar.JANUARY, 5, 1, 2, 3)
        val result = buildBatchArchiveFileName("../剧集:第一季/\\*?\"<>|\t\n", 3, fixedUtcMillis)

        assertTrue("应以 .zip 结尾: $result", result.endsWith(".zip"))
        assertFalse("不应包含斜杠: $result", result.contains('/'))
        assertFalse("不应包含反斜杠: $result", result.contains('\\'))
        assertFalse("不应包含路径穿越 ..: $result", result.contains(".."))
        assertFalse("不应包含非法字符: $result", Regex("""[:*?"<>|\r\n\t]""").containsMatchIn(result))
        assertEquals("剧集_第一季_batch_3ep_20260105_010203.zip", result)
    }

    @Test
    fun buildBatchArchiveFileName_handlesBlankTitleLongTitleAndEdgeCounts() {
        val fixedUtcMillis = utcMillis(2026, Calendar.MAY, 20, 14, 5, 9)

        assertEquals(
            "huangguo_drama_batch_2ep_20260520_140509.zip",
            buildBatchArchiveFileName(null, 2, fixedUtcMillis)
        )
        assertEquals(
            "huangguo_drama_batch_0ep_20260520_140509.zip",
            buildBatchArchiveFileName("   ///...***   ", -4, fixedUtcMillis)
        )

        val longTitle = "超长剧名测试_".repeat(15)
        val truncatedName = buildBatchArchiveFileName(longTitle, 5, fixedUtcMillis)
        val titlePrefix = truncatedName.substringBefore("_batch_")
        assertTrue("截断后的标题前缀应不超过 40 字符，实际=${titlePrefix.length}", titlePrefix.length <= 40)
        assertFalse("截断后不应以下划线结尾: $titlePrefix", titlePrefix.endsWith('_'))
        assertTrue(truncatedName.endsWith("_batch_5ep_20260520_140509.zip"))

        val clampedEpoch = buildBatchArchiveFileName("Demo", 1, -1000L)
        assertEquals("Demo_batch_1ep_19700101_000000.zip", clampedEpoch)
    }

    // endregion

    // region validateBatchEpisodeSelection

    @Test
    fun validateBatchEpisodeSelection_acceptsValidSelectionAndPreservesOrder() {
        val available = listOf("ep_1", "ep_2", "ep_3", "ep_4")
        val result = validateBatchEpisodeSelection(
            selectedEpisodeIds = listOf("ep_3", "ep_1", "ep_4"),
            availableEpisodeIds = available
        )
        assertTrue(result.isValid)
        assertEquals(listOf("ep_3", "ep_1", "ep_4"), result.validEpisodeIds)
        assertTrue(result.missingEpisodeIds.isEmpty())
        assertNull(result.errorMessage)
    }

    @Test
    fun validateBatchEpisodeSelection_deduplicatesTrimsAndReportsMissingIds() {
        val available = listOf("ep_1", "ep_2", "ep_3")
        val result = validateBatchEpisodeSelection(
            selectedEpisodeIds = listOf(" ep_2 ", "", "  ", "ep_2", "ep_ghost", "ep_1", "ep_ghost"),
            availableEpisodeIds = available
        )
        assertTrue(result.isValid)
        assertEquals(listOf("ep_2", "ep_1"), result.validEpisodeIds)
        assertEquals(listOf("ep_ghost"), result.missingEpisodeIds)
        assertNull(result.errorMessage)
    }

    @Test
    fun validateBatchEpisodeSelection_rejectsEmptyAvailableOrEmptySelectedOrAllMissing() {
        val noAvailable = validateBatchEpisodeSelection(
            selectedEpisodeIds = listOf("ep_1"),
            availableEpisodeIds = emptyList()
        )
        assertFalse(noAvailable.isValid)
        assertTrue(noAvailable.validEpisodeIds.isEmpty())
        assertEquals(listOf("ep_1"), noAvailable.missingEpisodeIds)
        assertNotNull(noAvailable.errorMessage)

        val emptySelection = validateBatchEpisodeSelection(
            selectedEpisodeIds = listOf(" ", ""),
            availableEpisodeIds = listOf("ep_1", "ep_2")
        )
        assertFalse(emptySelection.isValid)
        assertTrue(emptySelection.validEpisodeIds.isEmpty())
        assertNotNull(emptySelection.errorMessage)

        val allMissing = validateBatchEpisodeSelection(
            selectedEpisodeIds = listOf("ep_99", "ep_100"),
            availableEpisodeIds = listOf("ep_1", "ep_2")
        )
        assertFalse(allMissing.isValid)
        assertTrue(allMissing.validEpisodeIds.isEmpty())
        assertEquals(listOf("ep_99", "ep_100"), allMissing.missingEpisodeIds)
        assertNotNull(allMissing.errorMessage)
    }

    @Test
    fun validateBatchEpisodeSelection_enforcesMaxBatchSizeBoundary() {
        val available = (1..(MAX_BATCH_ARCHIVE_EPISODES + 5)).map { "ep_$it" }

        val atLimit = validateBatchEpisodeSelection(
            selectedEpisodeIds = available.take(MAX_BATCH_ARCHIVE_EPISODES),
            availableEpisodeIds = available
        )
        assertTrue(atLimit.isValid)
        assertEquals(MAX_BATCH_ARCHIVE_EPISODES, atLimit.validEpisodeIds.size)
        assertNull(atLimit.errorMessage)

        val overLimit = validateBatchEpisodeSelection(
            selectedEpisodeIds = available.take(MAX_BATCH_ARCHIVE_EPISODES + 1),
            availableEpisodeIds = available
        )
        assertFalse(overLimit.isValid)
        assertEquals(MAX_BATCH_ARCHIVE_EPISODES + 1, overLimit.validEpisodeIds.size)
        assertNotNull(overLimit.errorMessage)
        assertTrue(overLimit.errorMessage.orEmpty().contains(MAX_BATCH_ARCHIVE_EPISODES.toString()))

        val customLimitExceeded = validateBatchEpisodeSelection(
            selectedEpisodeIds = listOf("ep_1", "ep_2", "ep_3"),
            availableEpisodeIds = listOf("ep_1", "ep_2", "ep_3"),
            maxBatchSize = 2
        )
        assertFalse(customLimitExceeded.isValid)
        assertTrue(customLimitExceeded.errorMessage.orEmpty().contains("2"))
    }

    // endregion

    private fun utcMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int
    ): Long {
        return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, second)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    @Test
    fun computeMergeTimeoutScalesToAtLeast30MinutesForLongFilms() {
        assertEquals(180_000L, EpisodeVideoAssembler.computeMergeTimeoutMs(2))
        assertEquals(600_000L, EpisodeVideoAssembler.computeMergeTimeoutMs(10))
        assertTrue(EpisodeVideoAssembler.computeMergeTimeoutMs(15) >= 1_800_000L)
        assertTrue(EpisodeVideoAssembler.computeMergeTimeoutMs(40) >= 3_600_000L)
    }

    @Test
    fun mergeFilesInChunksGroupsBy10AndCleansUpIntermediateFiles() = runTest {
        val dir = Files.createTempDirectory("chunk_merge_test").toFile()
        try {
            val inputs = (1..25).map { idx ->
                File(dir, "chap_$idx.mp4").apply { writeText("clip_$idx") }
            }
            val output = File(dir, "longfilm_out.mp4")
            val recordedBatchSizes = mutableListOf<Int>()
            val createdIntermediates = mutableListOf<File>()

            val result = EpisodeVideoAssembler.mergeFilesInChunks(
                inputFiles = inputs,
                outputFile = output,
                chunkSize = 10,
                tempDir = dir,
                singlePassMerge = { batch, out, report ->
                    recordedBatchSizes += batch.size
                    out.writeText(batch.joinToString("|") { it.name })
                    if (out != output) {
                        createdIntermediates += out
                    }
                    report(100)
                    out
                }
            )

            assertEquals(output.absolutePath, result.absolutePath)
            assertTrue(output.exists())
            // 25 clips -> chunks of 10, 10, 5 -> final merge of 3 chunk files
            assertEquals(listOf(10, 10, 5, 3), recordedBatchSizes)
            assertEquals(3, createdIntermediates.size)
            assertTrue(createdIntermediates.none { it.exists() })
        } finally {
            dir.deleteRecursively()
        }
    }
}
