package com.huangguo.drama.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.HuangguoApp
import com.huangguo.drama.data.remote.AutoEpisodeDirector
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PortableArchiveBudgetGuardAndCrashLogTest {

    private lateinit var context: Context
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        testRootDir = File(context.cacheDir, "portable_budget_crash_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        HuangguoApp.clearLastCrashLog(context)
        testRootDir.deleteRecursively()
    }

    @Test
    fun `exportPortableArchiveZip and importPortableArchiveZip pack restore assets and rewrite paths`() {
        val srcDir = File(testRootDir, "source_assets").apply { mkdirs() }
        val charPortraitBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val charVoiceBytes = "RIFF_VOICE_SAMPLE_001".toByteArray(Charsets.UTF_8)
        val sceneArtBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 9, 8, 7)

        val charPortraitFile = File(srcDir, "hero_portrait.png").apply { writeBytes(charPortraitBytes) }
        val charVoiceFile = File(srcDir, "hero_voice.wav").apply { writeBytes(charVoiceBytes) }
        val sceneArtFile = File(srcDir, "rainy_tower.jpg").apply { writeBytes(sceneArtBytes) }

        val project = DramaProject(
            id = "proj_orig_01",
            title = "暴雨归来",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "跨设备测试短剧"
        )
        val character = CharacterAsset(
            id = "char_orig_01",
            projectId = project.id,
            name = "顾沉舟",
            roleTag = "男主",
            appearancePrompt = "剑眉星目，黑衣长袍",
            wardrobePrompt = "玄色织金大氅",
            referenceImageUrl = charPortraitFile.absolutePath,
            voiceReferencePath = charVoiceFile.absolutePath
        )
        val scene = SceneAsset(
            id = "scene_orig_01",
            projectId = project.id,
            name = "暴雨天穹楼",
            environmentPrompt = "夜雨滂沱的古风高楼",
            localImagePath = sceneArtFile.absolutePath
        )
        val episode = Episode(
            id = "ep_orig_01",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一章 夜雨惊变",
            synopsis = "主角冒雨归来"
        )
        val shot = StoryboardShot(
            id = "shot_orig_01",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(character.id),
            sceneId = scene.id,
            visualPrompt = "暴雨中的背影特写",
            dialogue = "我回来了。"
        )

        val archiveZip = File(testRootDir, "out/portable_project.zip")
        val exported = ProjectBackupManager.exportPortableArchiveZip(
            project = project,
            characters = listOf(character),
            scenes = listOf(scene),
            episodes = listOf(episode),
            shots = listOf(shot),
            outputZipFile = archiveZip
        )

        assertTrue(exported.exists())
        assertEquals(archiveZip.absolutePath, exported.absolutePath)

        ZipFile(exported).use { zf ->
            val jsonEntry = zf.getEntry("project_backup.json")
            assertNotNull(jsonEntry)
            val jsonContent = zf.getInputStream(jsonEntry).bufferedReader(Charsets.UTF_8).readText()
            assertTrue(jsonContent.contains("\"assets/"))
            val assetEntries = java.util.Collections.list(zf.entries()).filter { it.name.startsWith("assets/") }
            assertEquals(3, assetEntries.size)
        }

        // 模拟跨设备导入：删除原始本地源文件
        assertTrue(charPortraitFile.delete())
        assertTrue(charVoiceFile.delete())
        assertTrue(sceneArtFile.delete())

        val targetAssetsDir = File(testRootDir, "imported_device_assets")
        val bundle: ImportedProjectBundle = ProjectBackupManager.importPortableArchiveZip(
            zipFile = exported,
            assetsTargetDir = targetAssetsDir
        )

        assertNotEquals(project.id, bundle.project.id)
        assertEquals(project.title, bundle.project.title)
        assertEquals(1, bundle.characters.size)
        assertEquals(1, bundle.scenes.size)
        assertEquals(1, bundle.episodes.size)
        assertEquals(1, bundle.shots.size)

        val restoredChar = bundle.characters.first()
        val restoredScene = bundle.scenes.first()
        val restoredShot = bundle.shots.first()

        assertNotEquals(character.id, restoredChar.id)
        assertNotEquals(scene.id, restoredScene.id)
        assertEquals(listOf(restoredChar.id), restoredShot.characterIds)
        assertEquals(restoredScene.id, restoredShot.sceneId)

        val restoredPortrait = File(restoredChar.referenceImageUrl)
        val restoredVoice = File(restoredChar.voiceReferencePath)
        val restoredSceneArt = File(restoredScene.localImagePath)

        assertTrue(restoredPortrait.exists())
        assertTrue(restoredVoice.exists())
        assertTrue(restoredSceneArt.exists())
        assertTrue(restoredPortrait.canonicalPath.startsWith(targetAssetsDir.canonicalPath))
        assertTrue(restoredVoice.canonicalPath.startsWith(targetAssetsDir.canonicalPath))
        assertTrue(restoredSceneArt.canonicalPath.startsWith(targetAssetsDir.canonicalPath))

        assertArrayEquals(charPortraitBytes, restoredPortrait.readBytes())
        assertArrayEquals(charVoiceBytes, restoredVoice.readBytes())
        assertArrayEquals(sceneArtBytes, restoredSceneArt.readBytes())
    }

    @Test
    fun `importPortableArchiveZip rejects zip slip path traversal entries`() {
        val maliciousZip = File(testRootDir, "malicious_zip_slip.zip")
        ZipOutputStream(FileOutputStream(maliciousZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../escaped_evil.txt"))
            zos.write("malicious".toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("project_backup.json"))
            zos.write("{}".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val targetDir = File(testRootDir, "safe_extract_dir")
        val escapedFile = File(testRootDir, "escaped_evil.txt")

        try {
            ProjectBackupManager.importPortableArchiveZip(maliciousZip, targetDir)
            fail("预期应拦截 Zip Slip 路径穿越并抛出 SecurityException")
        } catch (se: SecurityException) {
            assertTrue(se.message.orEmpty().contains("Zip Slip"))
        }
        assertFalse(escapedFile.exists())
    }

    @Test
    fun `produceMultipleEpisodesEndToEnd stops when maxBudgetCny fuse is reached`() = runTest {
        val videoFile = File(testRootDir, "valid_shot.mp4").apply {
            writeBytes(ByteArray(64) { idx -> (idx + 1).toByte() })
        }
        val exportedFile = File(testRootDir, "exported_ep.mp4").apply {
            writeBytes(ByteArray(128) { idx -> (idx + 2).toByte() })
        }

        val executedEpisodes = mutableListOf<String>()
        val director = AutoEpisodeDirector()

        val report = director.produceMultipleEpisodesEndToEnd(
            episodeIds = listOf("ep_1", "ep_2", "ep_3"),
            loadShots = { epId ->
                executedEpisodes.add(epId)
                listOf(
                    StoryboardShot(
                        id = "shot_$epId",
                        episodeId = epId,
                        projectId = "proj_budget",
                        shotIndex = 1,
                        visualPrompt = "镜头画面",
                        dialogue = "",
                        localVideoPath = videoFile.absolutePath,
                        status = ShotStatus.COMPLETED,
                        firstFrameUrl = "https://example.com/frame.png"
                    )
                )
            },
            generateAudio = { Result.failure(AssertionError("无需配音")) },
            generateKeyframe = { Result.failure(AssertionError("无需生图")) },
            extractPrevTailFrame = { Result.failure(AssertionError("无需抽尾帧")) },
            generateVideo = { _, _ -> Result.failure(AssertionError("已有有效视频")) },
            assembleEpisode = { _, _, _, _ -> Result.success(exportedFile.absolutePath) },
            maxBudgetCny = 10.0,
            estimatedCostPerEpisodeCny = 6.0
        )

        // Load once when planning and once when validating the final render inputs.
        assertEquals(listOf("ep_1", "ep_1"), executedEpisodes)
        assertEquals(3, report.totalEpisodes)
        assertEquals(1, report.succeededEpisodes)
        assertEquals(0, report.failedEpisodes)
        assertEquals(1, report.episodeResults.size)
        assertTrue(
            report.notes.any {
                it.contains("已触达预算熔断上限") && it.contains("¥10.00")
            }
        )
    }

    @Test
    fun `produceEpisodeEndToEnd skips lockedShotIds without regenerating audio keyframe video or lipsync`() = runTest {
        val lockedAudio = File(testRootDir, "locked_audio.wav").apply { writeBytes(ByteArray(32) { 1 }) }
        val lockedFrame = File(testRootDir, "locked_frame.png").apply { writeBytes(ByteArray(32) { 2 }) }
        val lockedVideo = File(testRootDir, "locked_video.mp4").apply { writeBytes(ByteArray(64) { 3 }) }
        val unlockedAudio = File(testRootDir, "unlocked_audio.wav").apply { writeBytes(ByteArray(32) { 4 }) }
        val unlockedFrame = File(testRootDir, "unlocked_frame.png").apply { writeBytes(ByteArray(32) { 5 }) }
        val unlockedVideo = File(testRootDir, "unlocked_video.mp4").apply { writeBytes(ByteArray(64) { 6 }) }
        val unlockedLipSyncVideo = File(testRootDir, "unlocked_lipsync.mp4").apply { writeBytes(ByteArray(64) { 7 }) }
        val finalEpisodeVideo = File(testRootDir, "episode_final.mp4").apply { writeBytes(ByteArray(128) { 8 }) }

        val lockedShot = StoryboardShot(
            id = "shot_locked",
            episodeId = "ep_lock",
            projectId = "proj_lock",
            shotIndex = 1,
            scale = ShotScale.CU,
            visualPrompt = "定稿特写",
            dialogue = "这句台词已定稿",
            keyframeLocalPath = lockedFrame.absolutePath,
            localAudioPath = lockedAudio.absolutePath,
            localVideoPath = lockedVideo.absolutePath,
            status = ShotStatus.COMPLETED,
            audioDurationMs = 7000L
        )
        val unlockedShot = StoryboardShot(
            id = "shot_unlocked",
            episodeId = "ep_lock",
            projectId = "proj_lock",
            shotIndex = 2,
            scale = ShotScale.CU,
            visualPrompt = "待生成特写",
            dialogue = "这句需要生成"
        )

        val audioCalled = mutableListOf<String>()
        val keyframeCalled = mutableListOf<String>()
        val tailFrameCalled = mutableListOf<String>()
        val videoCalled = mutableListOf<String>()
        val lipSyncCalled = mutableListOf<String>()
        val durationUpdated = mutableListOf<String>()

        val summary = AutoEpisodeDirector().produceEpisodeEndToEnd(
            shots = listOf(lockedShot, unlockedShot),
            generateAudio = { shotId ->
                audioCalled.add(shotId)
                Result.success(
                    unlockedShot.copy(
                        localAudioPath = unlockedAudio.absolutePath,
                        audioDurationMs = 6000L
                    )
                )
            },
            generateKeyframe = { shotId ->
                keyframeCalled.add(shotId)
                Result.success(
                    unlockedShot.copy(
                        localAudioPath = unlockedAudio.absolutePath,
                        keyframeLocalPath = unlockedFrame.absolutePath
                    )
                )
            },
            extractPrevTailFrame = { shotId ->
                tailFrameCalled.add(shotId)
                Result.success(
                    unlockedShot.copy(
                        localAudioPath = unlockedAudio.absolutePath,
                        keyframeLocalPath = unlockedFrame.absolutePath
                    )
                )
            },
            generateVideo = { shotId, _ ->
                videoCalled.add(shotId)
                Result.success(
                    unlockedShot.copy(
                        localAudioPath = unlockedAudio.absolutePath,
                        keyframeLocalPath = unlockedFrame.absolutePath,
                        localVideoPath = unlockedVideo.absolutePath
                    )
                )
            },
            assembleEpisode = { Result.success(finalEpisodeVideo.absolutePath) },
            enableAutoLipSync = true,
            applyLipSync = { shotId ->
                lipSyncCalled.add(shotId)
                Result.success(
                    unlockedShot.copy(
                        localAudioPath = unlockedAudio.absolutePath,
                        keyframeLocalPath = unlockedFrame.absolutePath,
                        localVideoPath = unlockedVideo.absolutePath,
                        lipSyncedVideoPath = unlockedLipSyncVideo.absolutePath
                    )
                )
            },
            updateShotDuration = { shotId, _ ->
                durationUpdated.add(shotId)
            },
            lockedShotIds = setOf("shot_locked")
        )

        assertFalse(audioCalled.contains("shot_locked"))
        assertFalse(keyframeCalled.contains("shot_locked"))
        assertFalse(tailFrameCalled.contains("shot_locked"))
        assertFalse(videoCalled.contains("shot_locked"))
        assertFalse(lipSyncCalled.contains("shot_locked"))
        assertFalse(durationUpdated.contains("shot_locked"))

        assertEquals(listOf("shot_unlocked"), audioCalled)
        assertEquals(listOf("shot_unlocked"), videoCalled)
        assertEquals(listOf("shot_unlocked"), lipSyncCalled)
        assertEquals(2, summary.totalShots)
        assertEquals(2, summary.videosSucceeded)
        assertEquals(0, summary.videosFailed)
        assertEquals(1, summary.lipSyncedShots)
        assertEquals(finalEpisodeVideo.absolutePath, summary.exportedVideoPath)
    }

    @Test
    fun `HuangguoApp readLastCrashLog and clearLastCrashLog work cleanly`() {
        assertTrue(HuangguoApp.clearLastCrashLog(context))
        assertEquals("", HuangguoApp.readLastCrashLog(context))

        val crashFile = File(context.filesDir, "last_crash.log")
        val sampleLog = "Time: 2026-12-10 03:20:00.000\nDevice: TestOEM TestModel (SDK 35)\njava.lang.IllegalStateException: boom"
        crashFile.writeText(sampleLog, Charsets.UTF_8)

        assertEquals(sampleLog, HuangguoApp.readLastCrashLog(context))
        assertTrue(HuangguoApp.clearLastCrashLog(context))
        assertFalse(crashFile.exists())
        assertEquals("", HuangguoApp.readLastCrashLog(context))
    }
}
