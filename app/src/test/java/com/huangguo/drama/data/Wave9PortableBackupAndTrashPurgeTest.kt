package com.huangguo.drama.data

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

class Wave9PortableBackupAndTrashPurgeTest {

    private lateinit var tempRoot: File

    private val testJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("wave9_backup_trash_test_").toFile()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun `portable archive v2 round trip preserves modelRoutingJson lifecycleRecordJson and shot local media`() {
        val srcDir = File(tempRoot, "src_device").apply { mkdirs() }
        val audioBytes = "WAV_DIALOGUE_SHOT_1_BYTES".toByteArray(Charsets.UTF_8)
        val videoBytes = "MP4_VIDEO_SHOT_1_BYTES".toByteArray(Charsets.UTF_8)
        val keyframeBytes = "PNG_KEYFRAME_SHOT_1_BYTES".toByteArray(Charsets.UTF_8)
        val lipSyncBytes = "MP4_LIPSYNC_SHOT_1_BYTES".toByteArray(Charsets.UTF_8)
        val sfxBytes = "MP3_SFX_THUNDER_SHOT_1_BYTES".toByteArray(Charsets.UTF_8)

        val audioFile = File(srcDir, "shot1_voice.wav").apply { writeBytes(audioBytes) }
        val videoFile = File(srcDir, "shot1_video.mp4").apply { writeBytes(videoBytes) }
        val keyframeFile = File(srcDir, "shot1_kf.png").apply { writeBytes(keyframeBytes) }
        val lipSyncFile = File(srcDir, "shot1_lipsync.mp4").apply { writeBytes(lipSyncBytes) }
        val sfxFile = File(srcDir, "shot1_thunder.mp3").apply { writeBytes(sfxBytes) }

        val project = DramaProject(
            id = "proj_wave9_src",
            title = "云海剑歌",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "Wave 9 便携工程包全量媒体与侧车保真测试"
        )
        val char1 = CharacterAsset(
            id = "char_wave9_01",
            projectId = project.id,
            name = "沈青",
            roleTag = "主角",
            appearancePrompt = "青衫长剑",
            wardrobePrompt = "青色长衫"
        )
        val scene1 = SceneAsset(
            id = "scene_wave9_01",
            projectId = project.id,
            name = "断崖古亭",
            environmentPrompt = "暮色云海中的残破木亭"
        )
        val ep1 = Episode(
            id = "ep_wave9_01",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一集 云海初逢",
            synopsis = "主角在断崖古亭遭遇伏击"
        )
        val shotWithLocalMedia = StoryboardShot(
            id = "shot_wave9_01",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(char1.id),
            sceneId = scene1.id,
            visualPrompt = "青衫剑客立于云海古亭",
            dialogue = "风起之前，先决胜负。",
            localAudioPath = audioFile.absolutePath,
            localVideoPath = videoFile.absolutePath,
            keyframeLocalPath = keyframeFile.absolutePath,
            lipSyncedVideoPath = lipSyncFile.absolutePath,
            sfxCue = sfxFile.absolutePath
        )
        val shotWithTextSfx = StoryboardShot(
            id = "shot_wave9_02",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 2,
            characterIds = listOf(char1.id),
            sceneId = scene1.id,
            visualPrompt = "远景云海翻涌",
            dialogue = "走吧。",
            sfxCue = "狂风呼啸、古钟低鸣"
        )

        val routingConfig = ProjectModelRoutingConfig(
            projectId = project.id,
            videoProviderId = "kling",
            videoModelName = "kling-v2-master",
            videoResolution = "1080p",
            imageModelName = "flux-pro",
            llmModelName = "gemini-2.5-pro",
            ttsProviderType = "edge_tts",
            lipSyncProviderType = "wav2lip",
            updatedAtMs = 1730000001000L
        )
        val lifecycleRecord = ProjectLifecycleRecord(
            projectId = project.id,
            deletedAtMs = null,
            isArchived = false,
            isPinned = true,
            pinnedAtMs = 1730000002000L,
            tags = listOf("仙侠", "重点项目"),
            updatedAtMs = 1730000002000L
        )

        val sidecarBundle = SidecarExportBundle(
            modelRoutingJson = testJson.encodeToString(routingConfig),
            lifecycleRecordJson = testJson.encodeToString(lifecycleRecord)
        )
        assertFalse(sidecarBundle.isEmpty())

        val zipFile = File(tempRoot, "out/wave9_portable_v2.zip")
        val exported = ProjectBackupManager.exportPortableArchiveZip(
            project = project,
            characters = listOf(char1),
            scenes = listOf(scene1),
            episodes = listOf(ep1),
            shots = listOf(shotWithLocalMedia, shotWithTextSfx),
            outputZipFile = zipFile,
            sidecar = sidecarBundle
        )

        assertTrue(exported.exists())
        ZipFile(exported).use { zf ->
            assertNotNull(zf.getEntry("project_backup.json"))
            assertNotNull(zf.getEntry("sidecar/manifest.json"))
            assertNotNull(zf.getEntry("sidecar/model_routing.json"))
            assertNotNull(zf.getEntry("sidecar/project_lifecycle.json"))

            val assetEntries = zf.entries().asSequence()
                .map { it.name }
                .filter { it.startsWith("assets/") }
                .toList()
            assertEquals(5, assetEntries.size)

            val manifestRaw = zf.getInputStream(zf.getEntry("sidecar/manifest.json")).use {
                it.readBytes().toString(Charsets.UTF_8)
            }
            val manifest = testJson.decodeFromString<PortableArchiveSidecarManifest>(manifestRaw)
            assertEquals("sidecar/model_routing.json", manifest.modelRoutingJson)
            assertEquals("sidecar/project_lifecycle.json", manifest.lifecycleRecordJson)
            assertTrue(manifest.entrySha256.containsKey("sidecar/model_routing.json"))
            assertTrue(manifest.entrySha256.containsKey("sidecar/project_lifecycle.json"))
        }

        // Delete all source local files to simulate cross-device restore
        assertTrue(audioFile.delete())
        assertTrue(videoFile.delete())
        assertTrue(keyframeFile.delete())
        assertTrue(lipSyncFile.delete())
        assertTrue(sfxFile.delete())

        val targetAssetsDir = File(tempRoot, "target_device_assets")
        val imported = ProjectBackupManager.importPortableArchiveZip(
            zipFile = exported,
            assetsTargetDir = targetAssetsDir
        )

        assertEquals(ProjectBackupManager.ARCHIVE_VERSION_V2, imported.archiveVersion)
        assertNotEquals(project.id, imported.project.id)
        assertFalse(imported.sidecar.isEmpty())

        // Verify modelRoutingJson restored and projectId remapped
        val restoredRoutingRaw = imported.sidecar.modelRoutingJson
        assertNotNull(restoredRoutingRaw)
        val restoredRouting = testJson.decodeFromString<ProjectModelRoutingConfig>(restoredRoutingRaw!!)
        assertEquals(imported.project.id, restoredRouting.projectId)
        assertEquals("kling", restoredRouting.videoProviderId)
        assertEquals("kling-v2-master", restoredRouting.videoModelName)
        assertEquals("1080p", restoredRouting.videoResolution)
        assertEquals("flux-pro", restoredRouting.imageModelName)
        assertEquals("gemini-2.5-pro", restoredRouting.llmModelName)
        assertEquals("edge_tts", restoredRouting.ttsProviderType)
        assertEquals("wav2lip", restoredRouting.lipSyncProviderType)

        // Verify lifecycleRecordJson restored and projectId remapped
        val restoredLifecycleRaw = imported.sidecar.lifecycleRecordJson
        assertNotNull(restoredLifecycleRaw)
        val restoredLifecycle = testJson.decodeFromString<ProjectLifecycleRecord>(restoredLifecycleRaw!!)
        assertEquals(imported.project.id, restoredLifecycle.projectId)
        assertTrue(restoredLifecycle.isPinned)
        assertFalse(restoredLifecycle.isArchived)
        assertEquals(listOf("仙侠", "重点项目"), restoredLifecycle.tags)

        // Verify shot local media files restored & remapped to targetAssetsDir
        val restoredShot1 = imported.shots.first { it.shotIndex == 1 }
        val targetCanonical = targetAssetsDir.canonicalPath

        fun assertRestoredFile(path: String, expectedBytes: ByteArray) {
            val file = File(path)
            assertTrue("Expected restored file to exist: $path", file.exists() && file.isFile)
            assertTrue(
                "Expected restored file inside targetAssetsDir: ${file.canonicalPath}",
                file.canonicalPath.startsWith(targetCanonical)
            )
            assertArrayEquals(expectedBytes, file.readBytes())
        }

        assertRestoredFile(restoredShot1.localAudioPath, audioBytes)
        assertRestoredFile(restoredShot1.localVideoPath, videoBytes)
        assertRestoredFile(restoredShot1.keyframeLocalPath, keyframeBytes)
        assertRestoredFile(restoredShot1.lipSyncedVideoPath, lipSyncBytes)
        assertRestoredFile(restoredShot1.sfxCue, sfxBytes)

        // Non-file sfxCue text remains untouched
        val restoredShot2 = imported.shots.first { it.shotIndex == 2 }
        assertEquals("狂风呼啸、古钟低鸣", restoredShot2.sfxCue)
    }

    @Test
    fun `portable archive v2 remains backward compatible when new sidecars are omitted`() {
        val project = DramaProject(
            id = "proj_wave9_compat",
            title = "兼容测试工程",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "不携带新增侧车字段的旧式 V2 包"
        )
        val ep = Episode(
            id = "ep_compat_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一集",
            synopsis = "街角重逢"
        )
        val shot = StoryboardShot(
            id = "shot_compat_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "街角咖啡馆",
            dialogue = "好久不见。"
        )

        assertTrue(SidecarExportBundle().isEmpty())
        assertTrue(SidecarRestorePayload().isEmpty())

        val zipFile = File(tempRoot, "out/compat_v2.zip")
        ProjectBackupManager.exportPortableArchiveZip(
            project = project,
            characters = emptyList(),
            scenes = emptyList(),
            episodes = listOf(ep),
            shots = listOf(shot),
            outputZipFile = zipFile,
            sidecar = null
        )

        val imported = ProjectBackupManager.importPortableArchiveZip(
            zipFile = zipFile,
            assetsTargetDir = File(tempRoot, "compat_target")
        )
        assertNull(imported.sidecar.modelRoutingJson)
        assertNull(imported.sidecar.lifecycleRecordJson)
        assertTrue(imported.sidecar.isEmpty())
    }

    @Test
    fun `project lifecycle store selects only expired trashed projects ordered oldest first`() {
        val store = ProjectLifecycleStore.inDirectory(File(tempRoot, "lifecycle_store"))
        val dayMs = 24L * 60L * 60L * 1000L
        val nowMs = 1_760_000_000_000L

        // Expired 30 days ago
        store.softDeleteProject("proj_expired_30d", nowMs = nowMs - 30L * dayMs)
        // Expired exactly 14 days ago (cutoff inclusive)
        store.softDeleteProject("proj_expired_14d", nowMs = nowMs - 14L * dayMs)
        // Trashed only 5 days ago (not expired)
        store.softDeleteProject("proj_recent_5d", nowMs = nowMs - 5L * dayMs)
        // Trashed 20 days ago then restored (must not be selected)
        store.softDeleteProject("proj_restored", nowMs = nowMs - 20L * dayMs)
        store.restoreProject("proj_restored", nowMs = nowMs - 1L * dayMs)
        // Archived only, never trashed (must not be selected)
        store.setArchived("proj_archived_only", archived = true, nowMs = nowMs - 40L * dayMs)

        val expiredDefault = store.listExpiredTrashProjectIds(
            retentionDays = ProjectLifecycleStore.DEFAULT_RETENTION_DAYS,
            nowMs = nowMs
        )
        assertEquals(listOf("proj_expired_30d", "proj_expired_14d"), expiredDefault)

        // Shorter retention window (3 days) should also include proj_recent_5d
        val expired3Days = store.listExpiredTrashProjectIds(retentionDays = 3, nowMs = nowMs)
        assertEquals(
            listOf("proj_expired_30d", "proj_expired_14d", "proj_recent_5d"),
            expired3Days
        )

        // Purging expired records removes them while preserving non-expired entries
        assertTrue(store.purgeRecord("proj_expired_30d"))
        assertTrue(store.purgeRecord("proj_expired_14d"))
        assertNull(store.getRecord("proj_expired_30d"))
        assertNull(store.getRecord("proj_expired_14d"))
        assertTrue(store.isTrashed("proj_recent_5d"))
        assertTrue(store.isArchived("proj_archived_only"))
        assertEquals(
            emptyList<String>(),
            store.listExpiredTrashProjectIds(
                retentionDays = ProjectLifecycleStore.DEFAULT_RETENTION_DAYS,
                nowMs = nowMs
            )
        )
    }
}
