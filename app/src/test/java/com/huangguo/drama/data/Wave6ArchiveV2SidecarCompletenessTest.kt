package com.huangguo.drama.data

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
import kotlinx.serialization.json.long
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
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class Wave6ArchiveV2SidecarCompletenessTest {

    private lateinit var tempRoot: File

    private val testJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("wave6_archive_v2_test_").toFile()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun `v2 export and import preserves all new sidecars and take metadata with id and path remapping`() {
        val srcDir = File(tempRoot, "src_device").apply { mkdirs() }
        val take1Bytes = "MP4_TAKE_1_PRIMARY_SELECTED_BYTES".toByteArray(Charsets.UTF_8)
        val take2Bytes = "MP4_TAKE_2_ALT_CANDIDATE_BYTES".toByteArray(Charsets.UTF_8)
        val takeForeignBytes = "MP4_FOREIGN_TAKE_BYTES".toByteArray(Charsets.UTF_8)
        val take1File = File(srcDir, "shot1_take1.mp4").apply { writeBytes(take1Bytes) }
        val take2File = File(srcDir, "shot2_take1.mp4").apply { writeBytes(take2Bytes) }
        val takeForeignFile = File(srcDir, "foreign_take.mp4").apply { writeBytes(takeForeignBytes) }

        val project = DramaProject(
            id = "proj_wave6_src",
            title = "风起长安",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "Wave 6 U1 全量侧车与 Take 保真测试"
        )
        val char1 = CharacterAsset(
            id = "char_wave6_01",
            projectId = project.id,
            name = "陆沉",
            roleTag = "男主",
            appearancePrompt = "玄衣长剑",
            wardrobePrompt = "玄色织金暗纹劲装"
        )
        val char2 = CharacterAsset(
            id = "char_wave6_02",
            projectId = project.id,
            name = "苏婉",
            roleTag = "女主",
            appearancePrompt = "素衣玉簪",
            wardrobePrompt = "月白轻纱长裙"
        )
        val scene = SceneAsset(
            id = "scene_wave6_01",
            projectId = project.id,
            name = "西市暗巷",
            environmentPrompt = "夜雨灯笼摇曳的石板巷"
        )
        val ep1 = Episode(
            id = "ep_wave6_01",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一集 雨夜迷踪",
            synopsis = "开篇悬案"
        )
        val ep2 = Episode(
            id = "ep_wave6_02",
            projectId = project.id,
            episodeNumber = 2,
            title = "第二集 玉佩线索",
            synopsis = "深入调查"
        )
        val shot1 = StoryboardShot(
            id = "shot_wave6_01",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(char1.id, char2.id),
            sceneId = scene.id,
            visualPrompt = "玄衣剑客雨中拔剑",
            dialogue = "有人跟踪。"
        )
        val shot2 = StoryboardShot(
            id = "shot_wave6_02",
            episodeId = ep2.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(char2.id),
            sceneId = scene.id,
            visualPrompt = "女主举灯查看玉佩",
            dialogue = "这是宫中之物。"
        )

        val take1 = ShotTake(
            id = "take_wave6_01",
            shotId = shot1.id,
            projectId = project.id,
            providerId = "kling",
            modelName = "kling-v2-pro",
            remoteVideoUrl = "https://cdn.example.com/takes/take1.mp4",
            localVideoPath = take1File.absolutePath,
            isSelected = true,
            createdAt = 1710000001000L,
            note = "导演定稿镜头"
        )
        val take2 = ShotTake(
            id = "take_wave6_02",
            shotId = shot2.id,
            projectId = project.id,
            providerId = "seedance",
            modelName = "seedance-1.0",
            remoteVideoUrl = "https://cdn.example.com/takes/take2.mp4",
            localVideoPath = take2File.absolutePath,
            isSelected = false,
            createdAt = 1710000002000L,
            note = "备选光影版本"
        )
        val foreignTake = ShotTake(
            id = "take_foreign_99",
            shotId = "shot_other_project",
            projectId = "proj_other",
            providerId = "kling",
            localVideoPath = takeForeignFile.absolutePath,
            isSelected = true
        )

        val continuityLedgerJson = """
            {
              "projectId": "${project.id}",
              "entries": [
                {
                  "id": "cl_01",
                  "projectId": "${project.id}",
                  "category": "INJURY_MAKEUP",
                  "subjectName": "陆沉",
                  "description": "左眉骨细长刀疤",
                  "startEpisodeIndex": 1,
                  "endEpisodeIndex": 3,
                  "isActive": true
                }
              ]
            }
        """.trimIndent()

        val moodboard = File(srcDir, "tang_noir.png").apply { writeText("mood") }
        val styleControlsJson = """
            {
              "moodboardLocalPath": "${moodboard.absolutePath}",
              "moodboardUrl": "https://cdn.example.com/mood/tang_noir.png",
              "globalSeed": 20260401
            }
        """.trimIndent()

        val characterVoiceSpeedsJson = """
            {
              "${char1.id}": 1.15,
              "${char2.id}": 0.88
            }
        """.trimIndent()

        val episodeSnapshotsJson = """
            [
              {
                "id": "snap_01",
                "projectId": "${project.id}",
                "episodeId": "${ep1.id}",
                "label": "初剪定稿",
                "shotCount": 1,
                "totalDurationSeconds": 5,
                "shots": [
                  {
                    "id": "${shot1.id}",
                    "projectId": "${project.id}",
                    "episodeId": "${ep1.id}",
                    "characterIds": ["${char1.id}", "${char2.id}"],
                    "shotIndex": 1,
                    "visualPrompt": "玄衣剑客雨中拔剑"
                  }
                ]
              }
            ]
        """.trimIndent()

        val sidecarBundle = SidecarExportBundle(
            continuityLedgerJson = continuityLedgerJson,
            styleControlsJson = styleControlsJson,
            characterVoiceSpeedsJson = characterVoiceSpeedsJson,
            episodeSnapshotsJson = episodeSnapshotsJson
        )
        assertFalse(sidecarBundle.isEmpty())

        val zipFile = File(tempRoot, "out/wave6_complete_v2.zip")
        val exported = ProjectBackupManager.exportPortableProjectArchive(
            project = project,
            characters = listOf(char1, char2),
            scenes = listOf(scene),
            episodes = listOf(ep1, ep2),
            shots = listOf(shot1, shot2),
            outputZipFile = zipFile,
            sidecar = sidecarBundle,
            takes = listOf(take1, take2, foreignTake)
        )

        assertTrue(exported.exists())
        ZipFile(exported).use { zf ->
            assertNotNull(zf.getEntry("project_backup.json"))
            assertNotNull(zf.getEntry("sidecar/manifest.json"))
            assertNotNull(zf.getEntry("sidecar/continuity_ledger.json"))
            assertNotNull(zf.getEntry("sidecar/style_controls.json"))
            assertNotNull(zf.getEntry("sidecar/character_voice_speeds.json"))
            assertNotNull(zf.getEntry("sidecar/episode_snapshots.json"))

            val manifestRaw = zf.getInputStream(zf.getEntry("sidecar/manifest.json")).use {
                it.readBytes().toString(Charsets.UTF_8)
            }
            val manifest = testJson.decodeFromString<PortableArchiveSidecarManifest>(manifestRaw)
            assertEquals("sidecar/continuity_ledger.json", manifest.continuityLedgerEntryPath)
            assertEquals("sidecar/style_controls.json", manifest.styleControlsEntryPath)
            assertEquals("sidecar/character_voice_speeds.json", manifest.characterVoiceSpeedsEntryPath)
            assertEquals("sidecar/episode_snapshots.json", manifest.episodeSnapshotsEntryPath)
        }

        // 模拟跨设备导入：删除源设备所有本地视频文件
        assertTrue(take1File.delete())
        assertTrue(take2File.delete())
        assertTrue(takeForeignFile.delete())

        val targetAssetsDir = File(tempRoot, "target_device_assets")
        val imported = ProjectBackupManager.importPortableProjectArchive(
            zipFile = exported,
            assetsTargetDir = targetAssetsDir
        )

        assertEquals(ProjectBackupManager.ARCHIVE_VERSION_V2, imported.archiveVersion)
        assertNotEquals(project.id, imported.project.id)

        val newCharByName = imported.characters.associateBy { it.name }
        val newChar1 = newCharByName.getValue("陆沉")
        val newChar2 = newCharByName.getValue("苏婉")
        assertNotEquals(char1.id, newChar1.id)
        assertNotEquals(char2.id, newChar2.id)

        val newEpByNum = imported.episodes.associateBy { it.episodeNumber }
        val newEp1 = newEpByNum.getValue(1)
        val newEp2 = newEpByNum.getValue(2)
        assertNotEquals(ep1.id, newEp1.id)
        assertNotEquals(ep2.id, newEp2.id)

        val newShotByDialogue = imported.shots.associateBy { it.dialogue }
        val newShot1 = newShotByDialogue.getValue("有人跟踪。")
        val newShot2 = newShotByDialogue.getValue("这是宫中之物。")
        assertEquals(newEp1.id, newShot1.episodeId)
        assertEquals(newEp2.id, newShot2.episodeId)

        // 1. 验证 Take 元数据保真与 ID/路径重映射（且过滤掉外部工程的 foreignTake）
        assertEquals(2, imported.takes.size)
        val restoredTake1 = imported.takes.first { it.note == "导演定稿镜头" }
        val restoredTake2 = imported.takes.first { it.note == "备选光影版本" }

        assertNotEquals(take1.id, restoredTake1.id)
        assertEquals(imported.project.id, restoredTake1.projectId)
        assertEquals(newShot1.id, restoredTake1.shotId)
        assertEquals("kling", restoredTake1.providerId)
        assertEquals("kling-v2-pro", restoredTake1.modelName)
        assertEquals("https://cdn.example.com/takes/take1.mp4", restoredTake1.remoteVideoUrl)
        assertTrue(restoredTake1.isSelected)
        assertEquals(1710000001000L, restoredTake1.createdAt)
        val restoredTake1File = File(restoredTake1.localVideoPath)
        assertTrue("Take 1 视频应被还原到目标资产目录", restoredTake1File.exists())
        assertTrue(restoredTake1File.canonicalPath.startsWith(targetAssetsDir.canonicalPath))
        assertArrayEquals(take1Bytes, restoredTake1File.readBytes())

        assertNotEquals(take2.id, restoredTake2.id)
        assertEquals(imported.project.id, restoredTake2.projectId)
        assertEquals(newShot2.id, restoredTake2.shotId)
        assertEquals("seedance", restoredTake2.providerId)
        assertFalse(restoredTake2.isSelected)
        val restoredTake2File = File(restoredTake2.localVideoPath)
        assertTrue("Take 2 视频应被还原到目标资产目录", restoredTake2File.exists())
        assertArrayEquals(take2Bytes, restoredTake2File.readBytes())

        // 2. 验证 continuityLedgerJson 的 projectId 重映射
        val restoredLedgerRaw = imported.sidecar.continuityLedgerJson
        assertNotNull(restoredLedgerRaw)
        assertFalse("重映射后不应残留旧 projectId", restoredLedgerRaw!!.contains(project.id))
        val ledgerObj = testJson.parseToJsonElement(restoredLedgerRaw).jsonObject
        assertEquals(imported.project.id, ledgerObj["projectId"]?.jsonPrimitive?.content)
        val ledgerEntries = ledgerObj["entries"]?.jsonArray
        assertNotNull(ledgerEntries)
        assertEquals(1, ledgerEntries!!.size)
        val entry0 = ledgerEntries[0].jsonObject
        assertEquals(imported.project.id, entry0["projectId"]?.jsonPrimitive?.content)
        assertEquals("左眉骨细长刀疤", entry0["description"]?.jsonPrimitive?.content)

        // 3. 验证 styleControlsJson 无损往返
        val restoredStyleRaw = imported.sidecar.styleControlsJson
        assertNotNull(restoredStyleRaw)
        val styleObj = testJson.parseToJsonElement(restoredStyleRaw!!).jsonObject
        assertEquals("https://cdn.example.com/mood/tang_noir.png", styleObj["moodboardUrl"]?.jsonPrimitive?.content)
        assertEquals(20260401L, styleObj["globalSeed"]?.jsonPrimitive?.long)

        // 4. 验证 characterVoiceSpeedsJson 的 characterId 键重映射
        val restoredSpeedsRaw = imported.sidecar.characterVoiceSpeedsJson
        assertNotNull(restoredSpeedsRaw)
        assertFalse("重映射后不应残留旧 char1 ID", restoredSpeedsRaw!!.contains(char1.id))
        assertFalse("重映射后不应残留旧 char2 ID", restoredSpeedsRaw.contains(char2.id))
        val speedsObj = testJson.parseToJsonElement(restoredSpeedsRaw).jsonObject
        assertEquals(1.15f, speedsObj[newChar1.id]?.jsonPrimitive?.float ?: 0f, 0.0001f)
        assertEquals(0.88f, speedsObj[newChar2.id]?.jsonPrimitive?.float ?: 0f, 0.0001f)

        // 5. 验证 episodeSnapshotsJson 往返与 ID 重映射
        val restoredSnapshotsRaw = imported.sidecar.episodeSnapshotsJson
        assertNotNull(restoredSnapshotsRaw)
        val snapshotsArr = testJson.parseToJsonElement(restoredSnapshotsRaw!!).jsonArray
        assertEquals(1, snapshotsArr.size)
        val snap0 = snapshotsArr[0].jsonObject
        assertEquals("初剪定稿", snap0["label"]?.jsonPrimitive?.content)
        assertEquals(imported.project.id, snap0["projectId"]?.jsonPrimitive?.content)
        assertEquals(newEp1.id, snap0["episodeId"]?.jsonPrimitive?.content)
        val snapShot0 = snap0["shots"]!!.jsonArray[0].jsonObject
        assertEquals(newEp1.id, snapShot0["episodeId"]?.jsonPrimitive?.content)
        val snapCharIds = snapShot0["characterIds"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf(newChar1.id, newChar2.id), snapCharIds)
    }

    @Test
    fun `import remains 100 percent backward compatible with legacy v2 archive lacking new sidecar fields`() {
        val legacyProject = DramaProject(
            id = "proj_legacy_v2",
            title = "旧版归档工程",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "不含 Wave6 新侧车字段的旧版 V2 ZIP"
        )
        val legacyEp = Episode(
            id = "ep_legacy_01",
            projectId = legacyProject.id,
            episodeNumber = 1,
            title = "第一集",
            synopsis = "旧版剧情"
        )
        val legacyShot = StoryboardShot(
            id = "shot_legacy_01",
            episodeId = legacyEp.id,
            projectId = legacyProject.id,
            shotIndex = 1,
            visualPrompt = "海边落日",
            dialogue = "好久不见。"
        )
        val legacyPayload = ProjectBackupPayload(
            schemaVersion = ProjectBackupManager.SCHEMA_VERSION,
            archiveVersion = ProjectBackupManager.ARCHIVE_VERSION_V2,
            project = legacyProject,
            episodes = listOf(legacyEp),
            shots = listOf(legacyShot),
            takes = emptyList()
        )
        // 手工构造不含 continuityLedgerEntryPath / styleControlsEntryPath /
        // characterVoiceSpeedsEntryPath / episodeSnapshotsEntryPath 的旧版 manifest JSON
        val legacyBytes = testJson.encodeToString(legacyPayload).encodeToByteArray()
        val legacyManifestJson = """
            {
              "archiveVersion": 2,
              "exportedAt": 1700000000000,
              "originalProjectId": "${legacyProject.id}",
              "entrySha256": {"project_backup.json":"${legacyBytes.archiveTestSha256()}"},
              "lockedShotIds": ["${legacyShot.id}"]
            }
        """.trimIndent()

        val legacyZip = File(tempRoot, "legacy_v2.zip")
        ZipOutputStream(FileOutputStream(legacyZip)).use { zos ->
            zos.putNextEntry(ZipEntry("project_backup.json"))
            zos.write(legacyBytes)
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("sidecar/manifest.json"))
            zos.write(legacyManifestJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val imported = ProjectBackupManager.importPortableProjectArchive(
            zipFile = legacyZip,
            assetsTargetDir = File(tempRoot, "legacy_v2_target")
        )

        assertEquals(ProjectBackupManager.ARCHIVE_VERSION_V2, imported.archiveVersion)
        assertEquals(legacyProject.title, imported.project.title)
        assertTrue(imported.takes.isEmpty())
        assertEquals(1, imported.sidecar.lockedShotIds.size)
        assertEquals(imported.shots.single().id, imported.sidecar.lockedShotIds.single())
        assertNull(imported.sidecar.continuityLedgerJson)
        assertNull(imported.sidecar.styleControlsJson)
        assertNull(imported.sidecar.characterVoiceSpeedsJson)
        assertNull(imported.sidecar.episodeSnapshotsJson)
    }

    @Test
    fun `bounded zip text reader rejects entries exceeding safety limit to prevent oom`() {
        assertEquals(64L * 1024L * 1024L, ProjectBackupManager.MAX_ZIP_TEXT_ENTRY_BYTES)

        val withinLimit = ByteArray(1024) { 'a'.code.toByte() }
        val okText = ProjectBackupManager.readStreamUtf8Bounded(
            input = ByteArrayInputStream(withinLimit),
            maxBytes = 1024L,
            entryName = "sidecar/style_controls.json"
        )
        assertEquals(1024, okText.length)

        val overLimit = ByteArray(1025) { 'b'.code.toByte() }
        try {
            ProjectBackupManager.readStreamUtf8Bounded(
                input = ByteArrayInputStream(overLimit),
                maxBytes = 1024L,
                entryName = "sidecar/continuity_ledger.json"
            )
            fail("超过大小上限的条目必须抛出 IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("1024"))
        }
    }

    @Test
    fun `sidecar export and restore isEmpty reflects each new optional field`() {
        assertTrue(SidecarExportBundle().isEmpty())
        assertFalse(SidecarExportBundle(continuityLedgerJson = "{}").isEmpty())
        assertFalse(SidecarExportBundle(styleControlsJson = "{}").isEmpty())
        assertFalse(SidecarExportBundle(characterVoiceSpeedsJson = "{}").isEmpty())
        assertFalse(SidecarExportBundle(episodeSnapshotsJson = "[]").isEmpty())

        assertTrue(SidecarRestorePayload().isEmpty())
        assertFalse(SidecarRestorePayload(continuityLedgerJson = "{}").isEmpty())
        assertFalse(SidecarRestorePayload(styleControlsJson = "{}").isEmpty())
        assertFalse(SidecarRestorePayload(characterVoiceSpeedsJson = "{}").isEmpty())
        assertFalse(SidecarRestorePayload(episodeSnapshotsJson = "[]").isEmpty())
    }
}
