package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.CharacterVariantType
import com.huangguo.drama.data.local.CharacterVisualVariant
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.huangguo.drama.data.local.ProjectArcConfig
import com.huangguo.drama.data.local.ShotSfxMixSpec
import com.huangguo.drama.data.local.StoryArcGroup
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class Wave12PortableBackupIntegrityTest {

    private lateinit var tempRoot: File

    private val testJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("wave12_portable_backup_test_").toFile()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun missingLocalReferencesRejectPortableArchiveBeforeReplacingExistingFile() {
        val project = DramaProject("missing", "迁移", DramaGenre.ANCIENT_MYSTERY, "故事")
        val episode = Episode("ep", project.id, 3, "章节", "故事", exportedVideoPath = File(tempRoot, "film.mp4").path)
        val shot = StoryboardShot("shot", episode.id, project.id, 2, visualPrompt = "画面", dialogue = "台词",
            firstFrameUrl = "https://example.com/remote.png", localAudioPath = File(tempRoot, "voice.wav").path,
            keyframeLocalPath = File(tempRoot, "key.png").path, sfxCue = "heartbeat")
        val output = File(tempRoot, "existing.zip").apply { writeText("original") }
        val failure = runCatching {
            ProjectBackupManager.exportPortableProjectArchive(project, emptyList(), emptyList(), listOf(episode),
                listOf(shot), output, SidecarExportBundle(episodeBgmFiles = mapOf(episode.id to File(tempRoot, "music.wav"))))
        }.exceptionOrNull()
        val message = failure?.message.orEmpty()
        for (label in listOf("第3章第2镜", "voice.wav", "key.png", "film.mp4", "music.wav")) assertTrue(message, label in message)
        assertFalse("remote.png" in message || "heartbeat" in message)
        assertEquals("original", output.readText())
    }

    @Test
    fun `portable zip round trip preserves ShotTake rows and all 8 sidecar payloads with consistent id remapping`() {
        val srcDir = File(tempRoot, "src_device").apply { mkdirs() }
        val take1Bytes = "MP4_WAVE12_TAKE_1_BYTES".toByteArray(Charsets.UTF_8)
        val take2Bytes = "MP4_WAVE12_TAKE_2_BYTES".toByteArray(Charsets.UTF_8)
        val take1File = File(srcDir, "shot1_take1.mp4").apply { writeBytes(take1Bytes) }
        val take2File = File(srcDir, "shot2_take1.mp4").apply { writeBytes(take2Bytes) }
        val chapterVideoBytes = "CHAPTER_MP4_BYTES".toByteArray(Charsets.UTF_8)
        val chapterVideoFile = File(srcDir, "chapter.mp4").apply { writeBytes(chapterVideoBytes) }
        val snapshotOnlyBytes = "SNAPSHOT_ONLY_MP4_BYTES".toByteArray(Charsets.UTF_8)
        val snapshotOnlyFile = File(srcDir, "snapshot_only.mp4").apply { writeBytes(snapshotOnlyBytes) }
        val variantImgBytes = "PNG_WAVE12_VARIANT_REF_BYTES".toByteArray(Charsets.UTF_8)
        val variantImgFile = File(srcDir, "char1_injury_variant.png").apply { writeBytes(variantImgBytes) }
        val firstFrame = File(srcDir, "first.jpg").apply { writeText("first-frame") }
        val lastFrame = File(srcDir, "last.jpg").apply { writeText("last-frame") }
        val effect = File(srcDir, "audio.wav").apply { writeText("custom-effect") }

        val project = DramaProject(
            id = "proj_wave12_src",
            title = "剑雨长安",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "Wave 12 便携工程包全量 Take 与 8 类侧车往返完整性校验"
        )
        val char1 = CharacterAsset(
            id = "char_w12_01",
            projectId = project.id,
            name = "顾言",
            roleTag = "男主",
            appearancePrompt = "墨色长袍",
            wardrobePrompt = "暗纹锦衣"
        )
        val char2 = CharacterAsset(
            id = "char_w12_02",
            projectId = project.id,
            name = "林汐",
            roleTag = "女主",
            appearancePrompt = "青丝玉簪",
            wardrobePrompt = "素白长裙"
        )
        val scene1 = SceneAsset(
            id = "scene_w12_01",
            projectId = project.id,
            name = "永宁坊雨巷",
            environmentPrompt = "深夜雨幕中的石板街"
        )
        val ep1 = Episode(
            id = "ep_w12_01",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一集 夜雨惊变",
            synopsis = "长街伏击",
            exportedVideoPath = chapterVideoFile.absolutePath,
            exportedAt = 1735000000000L
        )
        val ep2 = Episode(
            id = "ep_w12_02",
            projectId = project.id,
            episodeNumber = 2,
            title = "第二集 暗潮汹涌",
            synopsis = "宫变前夜"
        )
        val shot1 = StoryboardShot(
            id = "shot_w12_01",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(char1.id, char2.id),
            sceneId = scene1.id,
            visualPrompt = "男主拔剑护在女主身前",
            dialogue = "小心背后！",
            firstFrameUrl = firstFrame.absolutePath,
            lastFrameUrl = lastFrame.toURI().toASCIIString().replace("file:/", "file:///"),
            sfxCue = "${effect.absolutePath} + heartbeat",
            updatedAt = 1734000000000L
        )
        val shot2 = StoryboardShot(
            id = "shot_w12_02",
            episodeId = ep2.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(char2.id),
            sceneId = scene1.id,
            visualPrompt = "女主举灯照亮暗门",
            dialogue = "密道就在这里。"
        )

        val take1 = ShotTake(
            id = "take_w12_01",
            shotId = shot1.id,
            projectId = project.id,
            providerId = "kling",
            modelName = "kling-v2-master",
            remoteVideoUrl = "https://cdn.example.com/w12/take1.mp4",
            localVideoPath = take1File.absolutePath,
            isSelected = true,
            createdAt = 1735000001000L,
            note = "定稿成片"
        )
        val take2 = ShotTake(
            id = "take_w12_02",
            shotId = shot2.id,
            projectId = project.id,
            providerId = "seedance",
            modelName = "seedance-pro",
            remoteVideoUrl = "https://cdn.example.com/w12/take2.mp4",
            localVideoPath = take2File.absolutePath,
            isSelected = false,
            createdAt = 1735000002000L,
            note = "备选候选"
        )

        // 1. episodeSnapshots (includes both active shot1 and a historical deleted shot)
        val deletedSnapshotShot = StoryboardShot(
            id = "shot_w12_deleted_hist",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 2,
            characterIds = listOf(char1.id),
            sceneId = scene1.id,
            visualPrompt = "历史快照中被删除的备选镜头",
            dialogue = "历史镜头台词"
        )
        val snapshot1 = EpisodeSnapshot(
            id = "snap_w12_01",
            projectId = project.id,
            episodeId = ep1.id,
            label = "初剪快照",
            shotCount = 2,
            totalDurationSeconds = 10,
            createdAt = 1735000010000L,
            shots = listOf(
                SnapshotShotRecord.fromShot(shot1),
                SnapshotShotRecord.fromShot(deletedSnapshotShot.copy(localVideoPath = snapshotOnlyFile.absolutePath))
            )
        )
        val episodeSnapshotsJson = EpisodeSnapshotStore.encodeSnapshotsJson(listOf(snapshot1))

        // 2. modelRouting
        val modelRouting = ProjectModelRoutingConfig(
            projectId = project.id,
            videoProviderId = "kling",
            videoModelName = "kling-v2-master",
            videoResolution = "1080p",
            imageModelName = "flux-pro",
            llmModelName = "gemini-2.5-pro",
            ttsProviderType = "edge_tts",
            lipSyncProviderType = "wav2lip",
            updatedAtMs = 1735000020000L
        )
        val modelRoutingJson = testJson.encodeToString(modelRouting)

        // 3. lifecycleRecord
        val lifecycleRecord = ProjectLifecycleRecord(
            projectId = project.id,
            deletedAtMs = null,
            isArchived = false,
            isPinned = true,
            pinnedAtMs = 1735000030000L,
            tags = listOf("古风", "悬疑", "Wave12"),
            updatedAtMs = 1735000030000L
        )
        val lifecycleRecordJson = testJson.encodeToString(lifecycleRecord)

        // 4. characterVariants
        val characterVariants = listOf(
            CharacterVisualVariant(
                id = "var_w12_01",
                projectId = project.id,
                characterId = char1.id,
                variantType = CharacterVariantType.INJURY_MAKEUP,
                label = "左肩战损",
                appearanceDelta = "左肩剑伤渗血",
                wardrobeOverride = "破损玄色长袍",
                startEpisodeIndex = 1,
                endEpisodeIndex = 2,
                boundShotIds = setOf(shot1.id, deletedSnapshotShot.id),
                localImagePath = variantImgFile.absolutePath,
                isActive = true,
                updatedAtMs = 1735000040000L
            )
        )
        val characterVariantsJson = testJson.encodeToString(characterVariants)

        // 5. projectArc
        val projectArcConfig = ProjectArcConfig(
            projectId = project.id,
            arcs = listOf(
                StoryArcGroup(
                    id = "arc_w12_01",
                    title = "第一卷 雨夜长安",
                    summary = "开篇悬案与密道揭秘",
                    episodeIds = listOf(ep1.id, ep2.id),
                    collapsed = false
                )
            ),
            updatedAtMs = 1735000050000L
        )
        val projectArcJson = testJson.encodeToString(projectArcConfig)

        // 6. shotSfxMix
        val shotSfxMix = mapOf(
            shot1.id to ShotSfxMixSpec(sfxOffsetMs = 350L, sfxGain = 1.25f),
            shot2.id to ShotSfxMixSpec(sfxOffsetMs = 120L, sfxGain = 0.65f)
        )
        val shotSfxMixJson = testJson.encodeToString(shotSfxMix)

        // 7. continuityLedger
        val continuityLedgerJson = """
            {
              "projectId": "${project.id}",
              "entries": [
                {
                  "id": "cl_w12_01",
                  "projectId": "${project.id}",
                  "category": "PROP",
                  "subjectName": "青铜虎符",
                  "description": "半枚缺角虎符藏于袖中",
                  "startEpisodeIndex": 1,
                  "endEpisodeIndex": 2,
                  "isActive": true
                }
              ]
            }
        """.trimIndent()

        // 8. characterVoiceSpeeds
        val characterVoiceSpeedsJson = testJson.encodeToString(
            mapOf(char1.id to 1.12f, char2.id to 0.92f)
        )

        val sidecarBundle = SidecarExportBundle(
            episodeSnapshotsJson = episodeSnapshotsJson,
            modelRoutingJson = modelRoutingJson,
            lifecycleRecordJson = lifecycleRecordJson,
            characterVariantsJson = characterVariantsJson,
            projectArcJson = projectArcJson,
            shotSfxMixJson = shotSfxMixJson,
            continuityLedgerJson = continuityLedgerJson,
            characterVoiceSpeedsJson = characterVoiceSpeedsJson
        )
        assertFalse(sidecarBundle.isEmpty())

        val zipFile = File(tempRoot, "out/wave12_full_v2.zip")
        val exported = ProjectBackupManager.exportPortableProjectArchive(
            project = project,
            characters = listOf(char1, char2),
            scenes = listOf(scene1),
            episodes = listOf(ep1, ep2),
            shots = listOf(shot1, shot2),
            outputZipFile = zipFile,
            sidecar = sidecarBundle,
            takes = listOf(take1, take2)
        )

        assertTrue(exported.exists())
        ZipFile(exported).use { zf ->
            assertNotNull(zf.getEntry("project_backup.json"))
            assertNotNull(zf.getEntry("sidecar/manifest.json"))
            assertNotNull(zf.getEntry("sidecar/episode_snapshots.json"))
            assertNotNull(zf.getEntry("sidecar/model_routing.json"))
            assertNotNull(zf.getEntry("sidecar/project_lifecycle.json"))
            assertNotNull(zf.getEntry("sidecar/character_variants.json"))
            assertNotNull(zf.getEntry("sidecar/project_arcs.json"))
            assertNotNull(zf.getEntry("sidecar/shot_sfx_mix.json"))
            assertNotNull(zf.getEntry("sidecar/continuity_ledger.json"))
            assertNotNull(zf.getEntry("sidecar/character_voice_speeds.json"))

            val manifestRaw = zf.getInputStream(zf.getEntry("sidecar/manifest.json")).use {
                it.readBytes().toString(Charsets.UTF_8)
            }
            val manifest = testJson.decodeFromString<PortableArchiveSidecarManifest>(manifestRaw)
            assertEquals("sidecar/character_variants.json", manifest.characterVariantsEntryPath)
            assertEquals("sidecar/project_arcs.json", manifest.projectArcEntryPath)
            assertEquals("sidecar/shot_sfx_mix.json", manifest.shotSfxMixEntryPath)
            assertTrue(manifest.entrySha256.containsKey("sidecar/character_variants.json"))
            assertTrue(manifest.entrySha256.containsKey("sidecar/project_arcs.json"))
            assertTrue(manifest.entrySha256.containsKey("sidecar/shot_sfx_mix.json"))
        }

        // Delete original local media files to simulate cross-device restore
        assertTrue(take1File.delete())
        assertTrue(take2File.delete())
        assertTrue(chapterVideoFile.delete())
        assertTrue(snapshotOnlyFile.delete())
        assertTrue(variantImgFile.delete())
        assertTrue(firstFrame.delete())
        assertTrue(lastFrame.delete())
        assertTrue(effect.delete())

        val targetAssetsDir = File(tempRoot, "target_device_assets")
        val imported = ProjectBackupManager.importPortableProjectArchive(
            zipFile = exported,
            assetsTargetDir = targetAssetsDir
        )

        assertEquals(ProjectBackupManager.ARCHIVE_VERSION_V2, imported.archiveVersion)
        assertNotEquals(project.id, imported.project.id)

        val newChar1 = imported.characters.first { it.name == "顾言" }
        val newChar2 = imported.characters.first { it.name == "林汐" }
        val newScene1 = imported.scenes.first { it.name == "永宁坊雨巷" }
        val newEp1 = imported.episodes.first { it.episodeNumber == 1 }
        val newEp2 = imported.episodes.first { it.episodeNumber == 2 }
        val newShot1 = imported.shots.first { it.dialogue == "小心背后！" }
        val newShot2 = imported.shots.first { it.dialogue == "密道就在这里。" }

        // Verify ShotTake rows remapped and media restored
        assertEquals(2, imported.takes.size)
        val restoredTake1 = imported.takes.first { it.note == "定稿成片" }
        val restoredTake2 = imported.takes.first { it.note == "备选候选" }
        assertNotEquals(take1.id, restoredTake1.id)
        assertEquals(imported.project.id, restoredTake1.projectId)
        assertEquals(newShot1.id, restoredTake1.shotId)
        assertTrue(restoredTake1.isSelected)
        assertArrayEquals(take1Bytes, File(restoredTake1.localVideoPath).readBytes())
        val restoredEpisodeVideo = imported.episodes.first { it.episodeNumber == 1 }
        assertTrue(File(restoredEpisodeVideo.exportedVideoPath).isFile)
        assertArrayEquals(chapterVideoBytes, File(restoredEpisodeVideo.exportedVideoPath).readBytes())
        assertEquals(1734000000000L, newShot1.updatedAt)
        assertEquals("first-frame", File(newShot1.firstFrameUrl).readText())
        assertEquals("last-frame", File(newShot1.lastFrameUrl).readText())
        assertEquals("custom-effect", File(newShot1.sfxCue.substringBefore(" + ")).readText())
        assertEquals("heartbeat", newShot1.sfxCue.substringAfter(" + "))

        assertNotEquals(take2.id, restoredTake2.id)
        assertEquals(imported.project.id, restoredTake2.projectId)
        assertEquals(newShot2.id, restoredTake2.shotId)
        assertFalse(restoredTake2.isSelected)
        assertArrayEquals(take2Bytes, File(restoredTake2.localVideoPath).readBytes())

        // 1. episodeSnapshots
        val restoredSnapshots = EpisodeSnapshotStore.parseSnapshotsJson(imported.sidecar.episodeSnapshotsJson!!)
        assertEquals(1, restoredSnapshots.size)
        val restoredSnap = restoredSnapshots[0]
        assertNotEquals(snapshot1.id, restoredSnap.id)
        assertEquals(imported.project.id, restoredSnap.projectId)
        assertEquals(newEp1.id, restoredSnap.episodeId)
        assertEquals("初剪快照", restoredSnap.label)
        assertEquals(2, restoredSnap.shots.size)
        val restoredSnapShot1 = restoredSnap.shots.first { it.dialogue == "小心背后！" }
        assertEquals(newShot1.id, restoredSnapShot1.id)
        assertNotEquals(shot1.id, restoredSnapShot1.id)
        assertEquals(newScene1.id, restoredSnapShot1.sceneId)
        assertNotEquals(scene1.id, restoredSnapShot1.sceneId)
        assertEquals(listOf(newChar1.id, newChar2.id), restoredSnapShot1.characterIds)
        val restoredDeletedSnapShot = restoredSnap.shots.first { it.dialogue == "历史镜头台词" }
        assertNotEquals(deletedSnapshotShot.id, restoredDeletedSnapShot.id)
        assertTrue(restoredDeletedSnapShot.id.startsWith("shot_"))
        assertEquals(newScene1.id, restoredDeletedSnapShot.sceneId)
        assertEquals(listOf(newChar1.id), restoredDeletedSnapShot.characterIds)
        assertTrue(File(restoredDeletedSnapShot.localVideoPath).isFile)
        assertArrayEquals(snapshotOnlyBytes, File(restoredDeletedSnapShot.localVideoPath).readBytes())

        // 2. modelRouting
        val restoredRouting = testJson.decodeFromString<ProjectModelRoutingConfig>(imported.sidecar.modelRoutingJson!!)
        assertEquals(imported.project.id, restoredRouting.projectId)
        assertEquals("kling-v2-master", restoredRouting.videoModelName)
        assertEquals("1080p", restoredRouting.videoResolution)

        // 3. lifecycleRecord
        val restoredLifecycle = testJson.decodeFromString<ProjectLifecycleRecord>(imported.sidecar.lifecycleRecordJson!!)
        assertEquals(imported.project.id, restoredLifecycle.projectId)
        assertTrue(restoredLifecycle.isPinned)
        assertEquals(listOf("古风", "悬疑", "Wave12"), restoredLifecycle.tags)

        // 4. characterVariants
        val restoredVariants = testJson.decodeFromString<List<CharacterVisualVariant>>(
            imported.sidecar.characterVariantsJson!!
        )
        assertEquals(1, restoredVariants.size)
        val rv = restoredVariants[0]
        assertEquals(imported.project.id, rv.projectId)
        assertEquals(newChar1.id, rv.characterId)
        assertEquals(setOf(newShot1.id, restoredDeletedSnapShot.id), rv.boundShotIds)
        assertEquals("左肩战损", rv.label)
        assertEquals(CharacterVariantType.INJURY_MAKEUP, rv.variantType)
        assertTrue("Restored variant localImagePath should exist", File(rv.localImagePath).isFile)
        assertArrayEquals(variantImgBytes, File(rv.localImagePath).readBytes())

        // 5. projectArc
        val restoredArc = testJson.decodeFromString<ProjectArcConfig>(imported.sidecar.projectArcJson!!)
        assertEquals(imported.project.id, restoredArc.projectId)
        assertEquals(1, restoredArc.arcs.size)
        assertEquals("第一卷 雨夜长安", restoredArc.arcs[0].title)
        assertEquals(listOf(newEp1.id, newEp2.id), restoredArc.arcs[0].episodeIds)

        // 6. shotSfxMix
        val restoredSfxMix = testJson.decodeFromString<Map<String, ShotSfxMixSpec>>(
            imported.sidecar.shotSfxMixJson!!
        )
        assertEquals(2, restoredSfxMix.size)
        assertFalse(restoredSfxMix.containsKey(shot1.id))
        assertEquals(350L, restoredSfxMix[newShot1.id]?.sfxOffsetMs)
        assertEquals(1.25f, restoredSfxMix[newShot1.id]?.sfxGain ?: 0f, 0.0001f)
        assertEquals(120L, restoredSfxMix[newShot2.id]?.sfxOffsetMs)
        assertEquals(0.65f, restoredSfxMix[newShot2.id]?.sfxGain ?: 0f, 0.0001f)

        // 7. continuityLedger
        val ledgerObj = testJson.parseToJsonElement(imported.sidecar.continuityLedgerJson!!).jsonObject
        assertEquals(imported.project.id, ledgerObj["projectId"]?.jsonPrimitive?.content)
        assertEquals(1, ledgerObj["entries"]?.jsonArray?.size)

        // 8. characterVoiceSpeeds
        val speedsObj = testJson.parseToJsonElement(imported.sidecar.characterVoiceSpeedsJson!!).jsonObject
        assertEquals(1.12f, speedsObj[newChar1.id]?.jsonPrimitive?.float ?: 0f, 0.0001f)
        assertEquals(0.92f, speedsObj[newChar2.id]?.jsonPrimitive?.float ?: 0f, 0.0001f)
    }

    @Test
    fun explicitV2WithoutMatchingManifestFailsWhileV1StillRestores() {
        val project = DramaProject("legacy", "旧稿", DramaGenre.NOVEL_GENERAL, "简介")
        fun restore(version: Int, manifest: String? = null): RemappedProjectBackup {
            val zip = File(tempRoot, "input.zip")
            ZipOutputStream(FileOutputStream(zip)).use { out ->
                fun entry(name: String, raw: String) {
                    out.putNextEntry(ZipEntry(name))
                    out.write(raw.toByteArray())
                    out.closeEntry()
                }
                entry("project_backup.json", testJson.encodeToString(ProjectBackupPayload(archiveVersion = version, project = project)))
                if (manifest != null) entry("sidecar/manifest.json", manifest)
            }
            return ProjectBackupManager.importPortableProjectArchive(zip, File(tempRoot, "assets"))
        }
        assertTrue(runCatching { restore(2) }.isFailure)
        assertTrue(runCatching { restore(2, """{"originalProjectId":"other","archiveVersion":2}""") }.isFailure)
        assertEquals(project.title, restore(1).project.title)
    }

    @Test
    fun `legacy portable zip without new sidecar entries or takes restores cleanly`() {
        val legacyProject = DramaProject(
            id = "proj_legacy_w12",
            title = "旧版归档工程",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "缺少新增侧车与 takes 字段的旧版 V2 ZIP"
        )
        val legacyEp = Episode(
            id = "ep_legacy_w12_1",
            projectId = legacyProject.id,
            episodeNumber = 1,
            title = "第一集",
            synopsis = "旧版剧情"
        )
        val legacyShot = StoryboardShot(
            id = "shot_legacy_w12_1",
            episodeId = legacyEp.id,
            projectId = legacyProject.id,
            shotIndex = 1,
            visualPrompt = "室内对话",
            dialogue = "欢迎回来。"
        )

        val legacyPayload = ProjectBackupPayload(
            schemaVersion = ProjectBackupManager.SCHEMA_VERSION,
            archiveVersion = ProjectBackupManager.ARCHIVE_VERSION_V2,
            project = legacyProject,
            episodes = listOf(legacyEp),
            shots = listOf(legacyShot)
        )
        val legacyBytes = testJson.encodeToString(legacyPayload).encodeToByteArray()
        val legacyManifestJson = """
            {
              "archiveVersion": 2,
              "minSupportedArchiveVersion": 2,
              "exportedAt": 1700000000000,
              "originalProjectId": "${legacyProject.id}",
              "entrySha256": {"project_backup.json":"${legacyBytes.archiveTestSha256()}"},
              "lockedShotIds": ["${legacyShot.id}"]
            }
        """.trimIndent()

        val legacyZip = File(tempRoot, "legacy_v2_without_new_entries.zip")
        ZipOutputStream(FileOutputStream(legacyZip)).use { zos ->
            zos.putNextEntry(ZipEntry("project_backup.json"))
            zos.write(legacyBytes)
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("sidecar/manifest.json"))
            zos.write(legacyManifestJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val targetDir = File(tempRoot, "legacy_restore_assets")
        val imported = ProjectBackupManager.importPortableProjectArchive(
            zipFile = legacyZip,
            assetsTargetDir = targetDir
        )

        assertEquals("旧版归档工程", imported.project.title)
        assertEquals(1, imported.episodes.size)
        assertEquals(1, imported.shots.size)
        assertTrue(imported.takes.isEmpty())
        assertEquals(setOf(imported.shots.first().id), imported.sidecar.lockedShotIds)
        assertNull(imported.sidecar.episodeSnapshotsJson)
        assertNull(imported.sidecar.modelRoutingJson)
        assertNull(imported.sidecar.lifecycleRecordJson)
        assertNull(imported.sidecar.characterVariantsJson)
        assertNull(imported.sidecar.projectArcJson)
        assertNull(imported.sidecar.shotSfxMixJson)
    }

    @Test
    fun `export cleans up partial temp zip and leaves no corrupted target zip when IOException occurs mid-write`() {
        val outDir = File(tempRoot, "failing_export_dir").apply { mkdirs() }
        val outputZip = File(outDir, "should_not_exist.zip")

        val project = DramaProject(
            id = "proj_fail_io",
            title = "磁盘满中断测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "模拟写入中途抛出 IOException 时的临时文件回滚"
        )
        val ep = Episode(
            id = "ep_fail_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一集",
            synopsis = "测试"
        )
        val shot = StoryboardShot(
            id = "shot_fail_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "长文本填充以确保写出足够字节触发磁盘满异常".repeat(12),
            dialogue = "模拟磁盘空间不足"
        )

        try {
            ProjectBackupManager.exportPortableArchiveZipInternal(
                project = project,
                characters = emptyList(),
                scenes = emptyList(),
                episodes = listOf(ep),
                shots = listOf(shot),
                outputZipFile = outputZip,
                sidecar = SidecarExportBundle(
                    projectArcJson = testJson.encodeToString(
                        ProjectArcConfig(
                            projectId = project.id,
                            arcs = listOf(StoryArcGroup(id = "a1", title = "卷一", episodeIds = listOf(ep.id)))
                        )
                    )
                ),
                outputStreamFactory = { tempFile ->
                    FailingAfterNBytesOutputStream(FileOutputStream(tempFile), maxBytes = 64)
                }
            )
            fail("Expected IOException to be thrown on simulated disk-full mid-write")
        } catch (expected: IOException) {
            assertTrue(
                "Expected simulated disk-full IOException message",
                expected.message?.contains("No space left on device") == true
            )
        }

        assertFalse("Target ZIP should not exist after failed export", outputZip.exists())
        val leftoverFiles = outDir.listFiles()?.toList().orEmpty()
        assertTrue(
            "No partial .tmp or corrupted files should remain in output dir, found: $leftoverFiles",
            leftoverFiles.isEmpty()
        )
    }


    @Test
    fun `restoreImportedSidecar writes ContinuityStateStore into continuity_ledger subdir rather than root filesDir`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val deviceRoot = File(tempRoot, "repo_continuity_restore").apply { mkdirs() }
        val shotsDir = File(deviceRoot, "shots").apply { mkdirs() }
        val theaterDir = File(deviceRoot, "theater").apply { mkdirs() }
        val exportsDir = File(deviceRoot, "exports").apply { mkdirs() }
        val keyframesDir = File(deviceRoot, "keyframes").apply { mkdirs() }
        val audioDir = File(deviceRoot, "audio").apply { mkdirs() }

        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val configStore = SecureConfigStore(context)
        val registry = VideoModelAdapterRegistry(emptyList())
        val coordinator = VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            httpClient = okHttpClient,
            shotsDir = shotsDir
        )
        val repo = DramaRepository(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            coordinator = coordinator,
            scriptGenerator = LlmScriptGenerator(httpSupport),
            synthesizer = LocalDramaVideoSynthesizer(),
            episodeAssembler = EpisodeVideoAssembler(context),
            theaterCacheDir = theaterDir,
            exportsDir = exportsDir,
            imageService = ImageGenerationService(httpSupport, keyframesDir),
            cloudTtsService = CloudTtsService(okHttpClient, audioDir, context),
            keyframesDir = keyframesDir,
            audioDir = audioDir,
            httpSupport = httpSupport,
            appContext = context
        )

        val newProjectId = "proj_cont_subdir_${System.nanoTime()}"
        val safeProjId = ContinuityStateStore.toSafeProjectId(newProjectId)
        val rootWrongFile = File(context.filesDir, "continuity_${safeProjId}.json")
        val expectedSubdirFile = File(
            File(context.filesDir, ContinuityStateStore.DEFAULT_SUBDIR),
            "continuity_${safeProjId}.json"
        )
        if (rootWrongFile.exists()) rootWrongFile.delete()
        if (expectedSubdirFile.exists()) expectedSubdirFile.delete()

        val rawContinuityJson = """
            {
              "projectId": "$newProjectId",
              "entries": [
                {
                  "id": "cl_subdir_01",
                  "projectId": "$newProjectId",
                  "category": "PROP",
                  "subjectName": "玉佩",
                  "description": "半块龙纹玉佩贴身收藏",
                  "startEpisodeIndex": 1,
                  "endEpisodeIndex": 3,
                  "isActive": true
                }
              ]
            }
        """.trimIndent()

        try {
            repo.restoreImportedSidecar(
                newProjectId = newProjectId,
                sidecar = SidecarRestorePayload(
                    archiveVersion = ProjectBackupManager.ARCHIVE_VERSION_V2,
                    continuityLedgerJson = rawContinuityJson
                )
            )

            assertFalse(
                "Continuity file must not be written to root filesDir/",
                rootWrongFile.exists()
            )
            assertTrue(
                "Continuity file must be written into filesDir/${ContinuityStateStore.DEFAULT_SUBDIR}/",
                expectedSubdirFile.exists() && expectedSubdirFile.isFile
            )
            val entries = repo.continuityStateStore.listEntries(newProjectId)
            assertEquals(1, entries.size)
            assertEquals("玉佩", entries[0].subjectName)
            assertEquals("半块龙纹玉佩贴身收藏", entries[0].description)
            val legacy = """[{"id":"legacy","category":"WARDROBE","description":"旧衣","active":false}]"""
            repo.restoreImportedSidecar(newProjectId, SidecarRestorePayload(
                continuityLedgerJson = rawContinuityJson, continuityStateJson = legacy))
            val combined = repo.continuityStateStore.listEntries(newProjectId)
            assertEquals(2, combined.size)
            assertFalse(combined.single { it.id == "legacy" }.isActive)
            for (bad in listOf("[null]", "[{\"description\":\"\"}]", """{"projectId":"foreign","entries":[]}""")) {
                assertTrue(runCatching {
                    repo.restoreImportedSidecar(newProjectId, SidecarRestorePayload(
                        continuityLedgerJson = rawContinuityJson, continuityStateJson = bad))
                }.isFailure)
                assertEquals(combined, repo.continuityStateStore.listEntries(newProjectId))
            }
        } finally {
            if (rootWrongFile.exists()) rootWrongFile.delete()
            if (expectedSubdirFile.exists()) expectedSubdirFile.delete()
            db.close()
        }
    }

    private class FailingAfterNBytesOutputStream(
        out: OutputStream,
        private val maxBytes: Int
    ) : FilterOutputStream(out) {
        private var written = 0

        override fun write(b: Int) {
            if (written >= maxBytes) {
                throw IOException("No space left on device (simulated)")
            }
            super.write(b)
            written++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (written + len > maxBytes) {
                val allowed = (maxBytes - written).coerceAtLeast(0)
                if (allowed > 0) {
                    out.write(b, off, allowed)
                    written += allowed
                }
                throw IOException("No space left on device (simulated)")
            }
            out.write(b, off, len)
            written += len
        }
    }
}
