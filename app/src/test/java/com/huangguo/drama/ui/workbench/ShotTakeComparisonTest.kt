package com.huangguo.drama.ui.workbench

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.huangguo.drama.data.ShotTakeRecord
import com.huangguo.drama.data.TakeCandidateInfo
import com.huangguo.drama.data.TakeStorageCleaner
import com.huangguo.drama.data.local.ShotTakeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class ShotTakeComparisonTest {

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleShotEntity(
        id: String = "shot_1",
        localVideoPath: String = "",
        lipSyncedVideoPath: String = ""
    ): StoryboardShotEntity = StoryboardShotEntity(
        id = id,
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = 1,
        scaleName = "MS",
        cameraMovementName = "PUSH_IN",
        characterIdsJson = "[]",
        visualPrompt = "雨夜霓虹街头",
        dialogue = "你终于来了。",
        emotionMood = "紧张悬念",
        durationSeconds = 5,
        firstFrameUrl = "",
        lastFrameUrl = "",
        providerId = "seedance",
        modelName = "Seedance 2.0",
        statusName = "COMPLETED",
        progressPercent = 100,
        remoteTaskId = "",
        remoteVideoUrl = "",
        localVideoPath = localVideoPath,
        errorMessage = "",
        updatedAt = 1_700_000_100_000L,
        lipSyncedVideoPath = lipSyncedVideoPath
    )

    private fun createDummyVideo(name: String, sizeBytes: Int): File {
        val file = tempFolder.newFile(name)
        file.writeBytes(ByteArray(sizeBytes) { (it % 127).toByte() })
        return file
    }

    @Test
    fun parseCandidatesReadsRoomTakesDiskRecordsAndMetadata() {
        val take1File = createDummyVideo("take_1.mp4", 4096)
        val take2File = createDummyVideo("take_2.mp4", 8192)
        val diskRecordFile = createDummyVideo("take_disk_3.mp4", 2048)

        val shot = sampleShotEntity(localVideoPath = take1File.absolutePath)
        val roomTakes = listOf(
            ShotTakeEntity(
                id = "take_1",
                shotId = "shot_1",
                projectId = "proj_1",
                providerId = "seedance",
                modelName = "Seedance 2.0",
                remoteVideoUrl = "",
                localVideoPath = take1File.absolutePath,
                isSelected = true,
                createdAt = 1_700_000_000_000L,
                note = """{"seed":42001,"durationSec":5,"costCny":1.25,"qaScore":92}"""
            ),
            ShotTakeEntity(
                id = "take_2",
                shotId = "shot_1",
                projectId = "proj_1",
                providerId = "kling",
                modelName = "Kling v2",
                remoteVideoUrl = "",
                localVideoPath = take2File.absolutePath,
                isSelected = false,
                createdAt = 1_700_000_050_000L,
                note = "seed=99881;duration=6;cost=1.80;qa=78"
            )
        )
        val diskRecords = listOf(
            ShotTakeRecord(
                filePath = diskRecordFile.absolutePath,
                createdAtEpochMs = 1_700_000_010_000L,
                label = "Take #3"
            )
        )

        val candidates = TakeStorageCleaner.parseCandidates(shot, roomTakes, diskRecords)

        assertEquals(3, candidates.size)
        val first = candidates.first()
        assertEquals("take_1", first.takeId)
        assertTrue(first.isCurrentFinal)
        assertEquals(42001L, first.seed)
        assertEquals(5, first.durationSec)
        assertEquals(1.25, first.costCny, 0.0001)
        assertEquals(92, first.qaScore)
        assertEquals(4096L, first.fileSizeBytes)

        val second = candidates.first { it.takeId == "take_2" }
        assertFalse(second.isCurrentFinal)
        assertEquals(99881L, second.seed)
        assertEquals(6, second.durationSec)
        assertEquals(1.80, second.costCny, 0.0001)
        assertEquals(78, second.qaScore)
        assertEquals(8192L, second.fileSizeBytes)

        val third = candidates.first { it.videoPath == diskRecordFile.absolutePath }
        assertEquals(2048L, third.fileSizeBytes)
        assertFalse(third.isCurrentFinal)
    }

    @Test
    fun cleanupObsoleteTakesProtectsFinalAndReferencedFilesAndCountsBytes() {
        val keptFile = createDummyVideo("kept_final.mp4", 5120)
        val obsoleteFile1 = createDummyVideo("obsolete_1.mp4", 3072)
        val obsoleteFile2 = createDummyVideo("obsolete_2.mp4", 6144)
        val sharedReferencedFile = createDummyVideo("shared_lipsync.mp4", 4096)

        val shot = sampleShotEntity(
            localVideoPath = keptFile.absolutePath,
            lipSyncedVideoPath = sharedReferencedFile.absolutePath
        )

        val candidates = listOf(
            TakeCandidateInfo(
                takeId = "take_keep",
                videoPath = keptFile.absolutePath,
                providerName = "Seedance 2.0",
                seed = 101L,
                durationSec = 5,
                costCny = 1.2,
                qaScore = 91,
                fileSizeBytes = 5120L,
                isCurrentFinal = true,
                createdAtMs = 1_700_000_100_000L
            ),
            TakeCandidateInfo(
                takeId = "take_obs_1",
                videoPath = obsoleteFile1.absolutePath,
                providerName = "Kling v2",
                seed = 202L,
                durationSec = 5,
                costCny = 1.5,
                qaScore = 72,
                fileSizeBytes = 3072L,
                isCurrentFinal = false,
                createdAtMs = 1_700_000_080_000L
            ),
            TakeCandidateInfo(
                takeId = "take_obs_2",
                videoPath = obsoleteFile2.absolutePath,
                providerName = "Wan 2.1",
                seed = 303L,
                durationSec = 5,
                costCny = 0.9,
                qaScore = 65,
                fileSizeBytes = 6144L,
                isCurrentFinal = false,
                createdAtMs = 1_700_000_060_000L
            ),
            TakeCandidateInfo(
                takeId = "take_shared",
                videoPath = sharedReferencedFile.absolutePath,
                providerName = "LatentSync",
                seed = null,
                durationSec = 5,
                costCny = 0.5,
                qaScore = 85,
                fileSizeBytes = 4096L,
                isCurrentFinal = false,
                createdAtMs = 1_700_000_040_000L
            )
        )

        val (updatedShot, report) = TakeStorageCleaner.cleanupObsoleteTakes(
            shot = shot,
            candidates = candidates,
            keepTakeId = "take_keep"
        )

        assertEquals(2, report.deletedCount)
        assertEquals(3072L + 6144L, report.reclaimedBytes)
        assertEquals(keptFile.absolutePath, report.keptVideoPath)
        assertEquals(keptFile.absolutePath, updatedShot.localVideoPath)

        assertTrue("Final take file must be preserved", keptFile.exists())
        assertTrue("Referenced lipSynced file must be preserved", sharedReferencedFile.exists())
        assertFalse("Obsolete file 1 should be deleted", obsoleteFile1.exists())
        assertFalse("Obsolete file 2 should be deleted", obsoleteFile2.exists())
    }

    @Test
    fun cleanupObsoleteTakesNoOpsWhenKeepTakeIdIsUnknown() {
        val fileA = createDummyVideo("keep_guard_a.mp4", 1024)
        val shot = sampleShotEntity(localVideoPath = fileA.absolutePath)
        val candidates = listOf(
            TakeCandidateInfo(
                takeId = "take_a",
                videoPath = fileA.absolutePath,
                providerName = "Seedance 2.0",
                seed = 1L,
                durationSec = 5,
                costCny = 1.0,
                qaScore = 88,
                fileSizeBytes = 1024L,
                isCurrentFinal = true,
                createdAtMs = 1_700_000_000_000L
            )
        )

        val (_, report) = TakeStorageCleaner.cleanupObsoleteTakes(
            shot = shot,
            candidates = candidates,
            keepTakeId = "non_existent_id"
        )

        assertEquals(0, report.deletedCount)
        assertEquals(0L, report.reclaimedBytes)
        assertTrue(fileA.exists())
    }

    @Test
    fun comparisonDialogRendersSideBySideAndTriggersSelectAndCleanupCallbacks() {
        val candidates = listOf(
            TakeCandidateInfo(
                takeId = "take_final",
                videoPath = "/tmp/take_final.mp4",
                providerName = "Seedance 2.0",
                seed = 12345L,
                durationSec = 5,
                costCny = 1.20,
                qaScore = 94,
                fileSizeBytes = 2L * 1024L * 1024L,
                isCurrentFinal = true,
                createdAtMs = 1_700_000_200_000L
            ),
            TakeCandidateInfo(
                takeId = "take_alt",
                videoPath = "/tmp/take_alt.mp4",
                providerName = "Kling v2",
                seed = 67890L,
                durationSec = 6,
                costCny = 1.85,
                qaScore = 81,
                fileSizeBytes = (1.5 * 1024 * 1024).toLong(),
                isCurrentFinal = false,
                createdAtMs = 1_700_000_100_000L
            )
        )

        var selectedFinalId: String? = null
        var cleanedKeepId: String? = null

        composeRule.setContent {
            HuangguoTheme {
                ShotTakeComparisonDialog(
                    shotTitle = "分镜 #1 · 雨夜对峙",
                    candidates = candidates,
                    onDismiss = {},
                    onSelectFinalTake = { selectedFinalId = it },
                    onCleanupObsoleteTakes = { cleanedKeepId = it }
                )
            }
        }

        // Verify dialog header, side-by-side layout, and candidate metadata
        composeRule.onNodeWithText("候选画面 A/B 对比").assertIsDisplayed()
        composeRule.onNodeWithTag("comparison_side_by_side").assertIsDisplayed()
        composeRule.onNodeWithText("Seedance 2.0").assertIsDisplayed()
        composeRule.onNodeWithText("Kling v2").assertIsDisplayed()
        composeRule.onNodeWithText("94 分").assertIsDisplayed()
        composeRule.onNodeWithText("81 分").assertIsDisplayed()
        composeRule.onNodeWithText("12345").assertIsDisplayed()
        composeRule.onNodeWithText("67890").assertIsDisplayed()

        // Final take button is disabled; alternative take button triggers callback
        composeRule.onNodeWithTag("set_final_take_final").assertIsNotEnabled()
        composeRule.onNodeWithTag("set_final_take_alt").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals("take_alt", selectedFinalId)

        // Toggle layout from side-by-side to stacked
        composeRule.onNodeWithTag("take_layout_toggle").performClick()
        composeRule.onNodeWithTag("comparison_stacked").assertIsDisplayed()

        // Cleanup button in fixed footer shows reclaimable MB and triggers callback with current final takeId
        composeRule.onNodeWithText("清理其余废弃 Take（释放 1.5 MB）").assertIsDisplayed()
        composeRule.onNodeWithTag("cleanup_obsolete_takes_button").performClick()
        assertEquals("take_final", cleanedKeepId)
    }
}
