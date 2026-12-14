package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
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
class PortableArchiveV2SidecarTest {

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File

    private val testJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "portable_v2_sidecar_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        db.close()
        testRootDir.deleteRecursively()
    }

    @Test
    fun `v2 export and import round-trip remaps all sidecar IDs and preserves media losslessly`() = runTest {
        val srcDir = File(testRootDir, "source_device").apply { mkdirs() }

        val portraitBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 11, 22, 33)
        val sceneBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 44, 55, 66)
        val introBytes = "MP4_INTRO_OPENING_STREAM_V2".toByteArray(Charsets.UTF_8)
        val outroBytes = "MP4_OUTRO_CREDITS_STREAM_V2".toByteArray(Charsets.UTF_8)
        val bgmEp1Bytes = "WAV_BGM_EP1_TENSE_MELODY".toByteArray(Charsets.UTF_8)
        val bgmEp2Bytes = "WAV_BGM_EP2_ROMANTIC_THEME".toByteArray(Charsets.UTF_8)
        val take1Bytes = "MP4_SHOT1_TAKE_001_BYTES".toByteArray(Charsets.UTF_8)
        val take2Bytes = "MP4_SHOT1_TAKE_002_BYTES".toByteArray(Charsets.UTF_8)
        val take3Bytes = "MP4_SHOT2_TAKE_001_BYTES".toByteArray(Charsets.UTF_8)

        val portraitFile = File(srcDir, "char_portrait.png").apply { writeBytes(portraitBytes) }
        val sceneFile = File(srcDir, "scene_palace.jpg").apply { writeBytes(sceneBytes) }
        val introFile = File(srcDir, "opening_intro.mp4").apply { writeBytes(introBytes) }
        val outroFile = File(srcDir, "ending_outro.mp4").apply { writeBytes(outroBytes) }
        val bgmEp1File = File(srcDir, "ep1_bgm.wav").apply { writeBytes(bgmEp1Bytes) }
        val bgmEp2File = File(srcDir, "ep2_bgm.wav").apply { writeBytes(bgmEp2Bytes) }
        val foreignBgmFile = File(srcDir, "foreign_ep_bgm.wav").apply { writeBytes("FOREIGN".toByteArray()) }
        val take1File = File(srcDir, "take_1700000001000_a1b2.mp4").apply { writeBytes(take1Bytes) }
        val take2File = File(srcDir, "take_1700000002000_c3d4.mp4").apply { writeBytes(take2Bytes) }
        val take3File = File(srcDir, "take_1700000003000_e5f6.mp4").apply { writeBytes(take3Bytes) }

        val project = DramaProject(
            id = "proj_src_v2",
            title = "长夜行歌",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "跨设备 v2 Sidecar 完整迁移测试"
        )
        val character = CharacterAsset(
            id = "char_src_01",
            projectId = project.id,
            name = "沈砚",
            roleTag = "男主",
            appearancePrompt = "青衫玉冠",
            wardrobePrompt = "暗纹锦袍",
            referenceImageUrl = portraitFile.absolutePath
        )
        val scene = SceneAsset(
            id = "scene_src_01",
            projectId = project.id,
            name = "朱雀长街",
            environmentPrompt = "灯火通明的盛唐夜市",
            localImagePath = sceneFile.absolutePath
        )
        val ep1 = Episode(
            id = "ep_src_01",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一集 惊雷",
            synopsis = "夜雨初至"
        )
        val ep2 = Episode(
            id = "ep_src_02",
            projectId = project.id,
            episodeNumber = 2,
            title = "第二集 破晓",
            synopsis = "真相浮现"
        )
        val shot1 = StoryboardShot(
            id = "shot_src_01",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(character.id),
            sceneId = scene.id,
            visualPrompt = "长街雨夜回眸",
            dialogue = "天快亮了。"
        )
        val shot2 = StoryboardShot(
            id = "shot_src_02",
            episodeId = ep2.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(character.id),
            sceneId = scene.id,
            visualPrompt = "晨光破雾特写",
            dialogue = "终于找到了。"
        )

        val glossaryConfig = ProjectGlossaryConfig(
            pronunciationMap = mapOf("沈砚" to "沈燕", "长乐坊" to "长月坊"),
            customNegativePrompt = "lowres, watermark, blurry hands",
            introVideoPath = introFile.absolutePath,
            outroVideoPath = outroFile.absolutePath
        )
        val glossaryJson = testJson.encodeToString(glossaryConfig)

        val ledgerEntry1 = ActualCostLedgerEntry(
            id = "ledger_001",
            timestamp = 1700000100000L,
            shotId = shot1.id,
            providerId = "kling",
            providerName = "可灵",
            modelName = "kling-v2",
            action = "VIDEO_GEN",
            durationSeconds = 5,
            amountCny = 1.85,
            outcome = "SUCCEEDED",
            httpCode = 200
        )
        val ledgerLine1 = testJson.encodeToString(ledgerEntry1)
        val ledgerLine2 = "{\"id\":\"ledger_002\",\"timestamp\":1700000200000,\"projectId\":\"${project.id}\",\"episodeId\":\"${ep2.id}\",\"shotId\":\"${shot2.id}\",\"providerId\":\"seedance\",\"providerName\":\"即梦\",\"modelName\":\"seedance-1.0\",\"action\":\"VIDEO_GEN\",\"durationSeconds\":10,\"amountCny\":3.15,\"outcome\":\"SUCCEEDED\",\"httpCode\":200}"

        val sidecarBundle = SidecarExportBundle(
            glossaryJson = glossaryJson,
            lockedShotIds = setOf(shot1.id, "shot_foreign_999"),
            episodeBgmFiles = mapOf(
                ep1.id to bgmEp1File,
                ep2.id to bgmEp2File,
                "ep_foreign_999" to foreignBgmFile
            ),
            shotTakeFiles = mapOf(
                shot1.id to listOf(take1File, take2File),
                shot2.id to listOf(take3File)
            ),
            costLedgerLines = listOf(ledgerLine1, ledgerLine2),
            lastActiveEpisodeId = ep2.id
        )

        val zipFile = File(testRootDir, "out/portable_v2.zip")
        val exported = ProjectBackupManager.exportPortableProjectArchive(
            project = project,
            characters = listOf(character),
            scenes = listOf(scene),
            episodes = listOf(ep1, ep2),
            shots = listOf(shot1, shot2),
            outputZipFile = zipFile,
            sidecar = sidecarBundle
        )

        assertTrue(exported.exists())
        ZipFile(exported).use { zf ->
            assertNotNull(zf.getEntry("project_backup.json"))
            assertNotNull(zf.getEntry("sidecar/manifest.json"))
            assertNotNull(zf.getEntry("sidecar/glossary.json"))
            assertNotNull(zf.getEntry("sidecar/cost_ledger.jsonl"))
        }

        // 删除源设备全部本地文件，模拟真实跨设备导入
        listOf(
            portraitFile, sceneFile, introFile, outroFile,
            bgmEp1File, bgmEp2File, take1File, take2File, take3File
        ).forEach { file ->
            assertTrue("应成功删除源文件 ${file.name}", file.delete())
        }

        val targetAssetsDir = File(testRootDir, "target_device_assets")
        val imported = ProjectBackupManager.importPortableProjectArchive(
            zipFile = exported,
            assetsTargetDir = targetAssetsDir
        )

        // 写入 Room 内存数据库验证实体与外键完整性
        val dao = db.dramaDao()
        dao.upsertProject(imported.project.toEntity())
        dao.upsertCharacters(imported.characters.map { it.toEntity() })
        imported.scenes.forEach { dao.upsertScene(it.toEntity()) }
        dao.upsertEpisodes(imported.episodes.map { it.toEntity() })
        dao.upsertShots(imported.shots.map { it.toEntity() })

        val persistedProject = dao.getProject(imported.project.id)?.toDomain()
        assertNotNull(persistedProject)
        assertEquals(project.title, persistedProject!!.title)
        assertNotEquals(project.id, persistedProject.id)

        val persistedEpisodes = dao.getProjectEpisodes(persistedProject.id)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        assertEquals(2, persistedEpisodes.size)
        val newEp1 = persistedEpisodes[0]
        val newEp2 = persistedEpisodes[1]
        assertNotEquals(ep1.id, newEp1.id)
        assertNotEquals(ep2.id, newEp2.id)

        val persistedShots = dao.getProjectShots(persistedProject.id).map { it.toDomain() }
        assertEquals(2, persistedShots.size)
        val newShot1 = persistedShots.first { it.episodeId == newEp1.id }
        val newShot2 = persistedShots.first { it.episodeId == newEp2.id }
        assertNotEquals(shot1.id, newShot1.id)
        assertNotEquals(shot2.id, newShot2.id)

        // 校验 archiveVersion 与 SidecarRestorePayload
        assertEquals(ProjectBackupManager.ARCHIVE_VERSION_V2, imported.archiveVersion)
        val restoredSidecar = imported.sidecar
        assertEquals(ProjectBackupManager.ARCHIVE_VERSION_V2, restoredSidecar.archiveVersion)
        assertFalse(restoredSidecar.isEmpty())

        // 1. Glossary + intro/outro 视频无损还原
        assertNotNull(restoredSidecar.glossaryJson)
        val restoredGlossary = testJson.decodeFromString<ProjectGlossaryConfig>(restoredSidecar.glossaryJson!!)
        assertEquals(glossaryConfig.pronunciationMap, restoredGlossary.pronunciationMap)
        assertEquals(glossaryConfig.customNegativePrompt, restoredGlossary.customNegativePrompt)
        val restoredIntro = File(restoredGlossary.introVideoPath)
        val restoredOutro = File(restoredGlossary.outroVideoPath)
        assertTrue(restoredIntro.exists())
        assertTrue(restoredOutro.exists())
        assertEquals(restoredIntro.absolutePath, restoredSidecar.introVideoFile?.absolutePath)
        assertEquals(restoredOutro.absolutePath, restoredSidecar.outroVideoFile?.absolutePath)
        assertArrayEquals(introBytes, restoredIntro.readBytes())
        assertArrayEquals(outroBytes, restoredOutro.readBytes())

        // 2. lockedShotIds 重映射且排除外来项目 ID
        assertEquals(setOf(newShot1.id), restoredSidecar.lockedShotIds)

        // 3. episodeBgmFiles 重映射且内容无损
        assertEquals(setOf(newEp1.id, newEp2.id), restoredSidecar.episodeBgmFiles.keys)
        assertArrayEquals(bgmEp1Bytes, restoredSidecar.episodeBgmFiles.getValue(newEp1.id).readBytes())
        assertArrayEquals(bgmEp2Bytes, restoredSidecar.episodeBgmFiles.getValue(newEp2.id).readBytes())

        // 4. shotTakeFiles 重映射且顺序与字节无损
        assertEquals(setOf(newShot1.id, newShot2.id), restoredSidecar.shotTakeFiles.keys)
        val newShot1Takes = restoredSidecar.shotTakeFiles.getValue(newShot1.id)
        val newShot2Takes = restoredSidecar.shotTakeFiles.getValue(newShot2.id)
        assertEquals(2, newShot1Takes.size)
        assertEquals(1, newShot2Takes.size)
        assertArrayEquals(take1Bytes, newShot1Takes[0].readBytes())
        assertArrayEquals(take2Bytes, newShot1Takes[1].readBytes())
        assertArrayEquals(take3Bytes, newShot2Takes[0].readBytes())

        // 5. costLedgerLines 全部 ID 重映射且可被 ActualCostLedgerAnalyzer 聚合
        assertEquals(2, restoredSidecar.costLedgerLines.size)
        val parsedLedgerEntries = ActualCostLedgerAnalyzer.parseLines(restoredSidecar.costLedgerLines)
        assertEquals(2, parsedLedgerEntries.size)
        assertEquals(newShot1.id, parsedLedgerEntries[0].shotId)
        assertEquals(newShot2.id, parsedLedgerEntries[1].shotId)

        val line2Obj = testJson.parseToJsonElement(restoredSidecar.costLedgerLines[1]) as JsonObject
        assertEquals(persistedProject.id, line2Obj["projectId"]?.jsonPrimitive?.content)
        assertEquals(newEp2.id, line2Obj["episodeId"]?.jsonPrimitive?.content)
        assertEquals(newShot2.id, line2Obj["shotId"]?.jsonPrimitive?.content)

        val summary = ActualCostLedgerAnalyzer.summarize(parsedLedgerEntries)
        assertEquals(2, summary.entryCount)
        assertEquals(5.0, summary.totalAmountCny, 0.0001)

        // 6. lastActiveEpisodeId 重映射
        assertEquals(newEp2.id, restoredSidecar.lastActiveEpisodeId)
    }

    @Test
    fun `v1 legacy archive without sidecar manifest imports cleanly without error`() = runTest {
        val assetBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)
        val legacyV1Json = """
            {
              "schemaVersion": 1,
              "exportedAt": 1700000000000,
              "project": {
                "id": "proj_legacy_v1",
                "title": "旧版 v1 工程包",
                "genre": "DOMINEERING_CEO",
                "logline": "无 sidecar 清单"
              },
              "characters": [
                {
                  "id": "char_legacy_1",
                  "projectId": "proj_legacy_v1",
                  "name": "林晚",
                  "roleTag": "女主",
                  "appearancePrompt": "短发干练",
                  "wardrobePrompt": "米白风衣",
                  "referenceImageUrl": "assets/char_img_legacy.png"
                }
              ],
              "scenes": [],
              "episodes": [
                {
                  "id": "ep_legacy_1",
                  "projectId": "proj_legacy_v1",
                  "episodeNumber": 1,
                  "title": "第一集",
                  "synopsis": "初遇"
                }
              ],
              "shots": [
                {
                  "id": "shot_legacy_1",
                  "episodeId": "ep_legacy_1",
                  "projectId": "proj_legacy_v1",
                  "shotIndex": 1,
                  "characterIds": ["char_legacy_1"],
                  "sceneId": "",
                  "visualPrompt": "咖啡馆窗边",
                  "dialogue": "好久不见。"
                }
              ],
              "takes": []
            }
        """.trimIndent()

        val legacyZip = File(testRootDir, "legacy_v1.zip")
        ZipOutputStream(FileOutputStream(legacyZip)).use { zos ->
            zos.putNextEntry(ZipEntry("project_backup.json"))
            zos.write(legacyV1Json.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("assets/char_img_legacy.png"))
            zos.write(assetBytes)
            zos.closeEntry()
        }

        val targetDir = File(testRootDir, "legacy_v1_target")
        val imported = ProjectBackupManager.importPortableArchiveZip(
            zipFile = legacyZip,
            assetsTargetDir = targetDir
        )

        assertEquals(ProjectBackupManager.ARCHIVE_VERSION_V1, imported.archiveVersion)
        assertTrue(imported.sidecar.isEmpty())
        assertNotEquals("proj_legacy_v1", imported.project.id)
        assertEquals("旧版 v1 工程包", imported.project.title)
        assertEquals(1, imported.characters.size)
        assertEquals(1, imported.episodes.size)
        assertEquals(1, imported.shots.size)

        val restoredPortrait = File(imported.characters.first().referenceImageUrl)
        assertTrue(restoredPortrait.exists())
        assertArrayEquals(assetBytes, restoredPortrait.readBytes())

        // 验证可无报错落盘至 Room 内存库
        val dao = db.dramaDao()
        dao.upsertProject(imported.project.toEntity())
        dao.upsertCharacters(imported.characters.map { it.toEntity() })
        dao.upsertEpisodes(imported.episodes.map { it.toEntity() })
        dao.upsertShots(imported.shots.map { it.toEntity() })
        assertNotNull(dao.getProject(imported.project.id))
    }

    @Test
    fun `importPortableArchiveZip blocks zip slip in both zip entries and sidecar manifest paths`() {
        val escapedFile = File(testRootDir, "escaped_sidecar_evil.txt")
        val maliciousZip = File(testRootDir, "malicious_v2_zip_slip.zip")
        ZipOutputStream(FileOutputStream(maliciousZip)).use { zos ->
            zos.putNextEntry(ZipEntry("sidecar/../../escaped_sidecar_evil.txt"))
            zos.write("evil payload".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val targetDir = File(testRootDir, "safe_extract_dir")
        try {
            ProjectBackupManager.importPortableArchiveZip(maliciousZip, targetDir)
            fail("应当拦截 Zip Slip 路径穿越条目")
        } catch (e: SecurityException) {
            assertTrue(e.message.orEmpty().contains("Zip Slip"))
        }
        assertFalse(escapedFile.exists())

        // 测试 sidecar/manifest.json 内部引用非法穿越路径
        val maliciousManifestZip = File(testRootDir, "malicious_manifest_traversal.zip")
        val validPayload = ProjectBackupPayload(
            schemaVersion = ProjectBackupManager.SCHEMA_VERSION,
            archiveVersion = ProjectBackupManager.ARCHIVE_VERSION_V2,
            project = DramaProject(
                id = "proj_sec_1",
                title = "安全校验测试",
                genre = DramaGenre.CYBER_SCI_FI,
                logline = "manifest 路径校验"
            ),
            episodes = listOf(
                Episode(
                    id = "ep_sec_1",
                    projectId = "proj_sec_1",
                    episodeNumber = 1,
                    title = "EP1",
                    synopsis = "S1"
                )
            )
        )
        val badManifest = PortableArchiveSidecarManifest(
            archiveVersion = ProjectBackupManager.ARCHIVE_VERSION_V2,
            originalProjectId = "proj_sec_1",
            entrySha256 = mapOf("project_backup.json" to testJson.encodeToString(validPayload).encodeToByteArray().archiveTestSha256()),
            episodeBgmEntries = mapOf("ep_sec_1" to "sidecar/../../etc/passwd")
        )
        ZipOutputStream(FileOutputStream(maliciousManifestZip)).use { zos ->
            zos.putNextEntry(ZipEntry("project_backup.json"))
            zos.write(testJson.encodeToString(validPayload).toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("sidecar/manifest.json"))
            zos.write(testJson.encodeToString(badManifest).toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val targetDir2 = File(testRootDir, "safe_extract_dir_2")
        try {
            ProjectBackupManager.importPortableArchiveZip(maliciousManifestZip, targetDir2)
            fail("应当拦截 manifest 中的 Zip Slip 路径穿越引用")
        } catch (e: SecurityException) {
            assertTrue(e.message.orEmpty().contains("Zip Slip"))
        }
    }

    @Test
    fun `v2 review notes and character turnaround sheets round-trip with ID remapping and byte integrity`() = runTest {
        val srcDir = File(testRootDir, "source_review_turnaround").apply { mkdirs() }

        val turnaround1Bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 10, 20, 30, 40)
        val turnaround2Bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 50, 60, 70, 80)

        val turnaround1File = File(srcDir, "shenyan_turnaround.png").apply { writeBytes(turnaround1Bytes) }
        val turnaround2File = File(srcDir, "suqing_turnaround.png").apply { writeBytes(turnaround2Bytes) }
        val emptyTurnaroundFile = File(srcDir, "empty_turnaround.png").apply { writeBytes(ByteArray(0)) }
        val foreignTurnaroundFile = File(srcDir, "foreign_turnaround.png").apply {
            writeBytes("FOREIGN_PNG".toByteArray(Charsets.UTF_8))
        }

        val project = DramaProject(
            id = "proj_review_v2",
            title = "风起洛阳",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "审片批注与角色三视图无损往返测试"
        )
        val char1 = CharacterAsset(
            id = "char_rt_01",
            projectId = project.id,
            name = "沈砚",
            roleTag = "男主",
            appearancePrompt = "青衫玉冠",
            wardrobePrompt = "暗纹锦袍"
        )
        val char2 = CharacterAsset(
            id = "char_rt_02",
            projectId = project.id,
            name = "苏清",
            roleTag = "女主",
            appearancePrompt = "素衣银簪",
            wardrobePrompt = "月白长裙"
        )
        val charEmpty = CharacterAsset(
            id = "char_rt_03",
            projectId = project.id,
            name = "路人甲",
            roleTag = "配角",
            appearancePrompt = "布衣",
            wardrobePrompt = "粗布麻衣"
        )
        val ep1 = Episode(
            id = "ep_rt_01",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一集 夜雨",
            synopsis = "初入洛阳"
        )
        val ep2 = Episode(
            id = "ep_rt_02",
            projectId = project.id,
            episodeNumber = 2,
            title = "第二集 迷局",
            synopsis = "线索交错"
        )
        val shot1 = StoryboardShot(
            id = "shot_rt_01",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(char1.id),
            sceneId = "",
            visualPrompt = "雨夜长街背影",
            dialogue = "有人跟踪。"
        )
        val shot2 = StoryboardShot(
            id = "shot_rt_02",
            episodeId = ep2.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(char2.id),
            sceneId = "",
            visualPrompt = "灯下展开密信",
            dialogue = "字迹不对。"
        )

        val reviewNotesJson = "[" +
            "{\"id\":\"note_1\",\"projectId\":\"${project.id}\",\"episodeId\":\"${ep1.id}\",\"shotId\":\"${shot1.id}\",\"comment\":\"镜头推轨再慢0.5秒\",\"status\":\"OPEN\"}," +
            "{\"id\":\"note_2\",\"projectId\":\"${project.id}\",\"episodeId\":\"${ep2.id}\",\"shotId\":\"${shot2.id}\",\"comment\":\"冷暖光对比加强\",\"status\":\"RESOLVED\"}," +
            "{\"id\":\"note_orphan\",\"projectId\":\"${project.id}\",\"episodeId\":\"${ep1.id}\",\"shotId\":\"shot_deleted_999\",\"comment\":\"已删除镜头脏数据\",\"status\":\"OPEN\"}" +
            "]"

        val sidecarBundle = SidecarExportBundle(
            reviewNotesJson = reviewNotesJson,
            characterTurnaroundFiles = linkedMapOf(
                char1.id to turnaround1File,
                char2.id to turnaround2File,
                charEmpty.id to emptyTurnaroundFile,
                "char_foreign_999" to foreignTurnaroundFile
            )
        )
        assertFalse(sidecarBundle.isEmpty())

        val zipFile = File(testRootDir, "out/portable_v2_review_turnaround.zip")
        fun export(bundle: SidecarExportBundle) = ProjectBackupManager.exportPortableProjectArchive(
            project = project,
            characters = listOf(char1, char2, charEmpty),
            scenes = emptyList(),
            episodes = listOf(ep1, ep2),
            shots = listOf(shot1, shot2),
            outputZipFile = zipFile,
            sidecar = bundle
        )
        val invalid = runCatching { export(sidecarBundle) }.exceptionOrNull()
        assertTrue(invalid is IllegalArgumentException && invalid.message.orEmpty().contains(emptyTurnaroundFile.name))
        assertFalse(zipFile.exists())
        val exported = export(sidecarBundle.copy(characterTurnaroundFiles = sidecarBundle.characterTurnaroundFiles - charEmpty.id))
        assertTrue(exported.exists())
        ZipFile(exported).use { zf ->
            assertNotNull(zf.getEntry("sidecar/review_notes.json"))
            val manifestEntry = zf.getEntry("sidecar/manifest.json")
            assertNotNull(manifestEntry)
            val manifestText = zf.getInputStream(manifestEntry).bufferedReader(Charsets.UTF_8).readText()
            val manifest = testJson.decodeFromString<PortableArchiveSidecarManifest>(manifestText)
            assertEquals("sidecar/review_notes.json", manifest.reviewNotesEntry)
            assertEquals(setOf(char1.id, char2.id), manifest.characterTurnaroundEntries.keys)
            manifest.characterTurnaroundEntries.values.forEach { entryPath ->
                assertTrue(entryPath.startsWith("sidecar/character_turnarounds/"))
                assertNotNull(zf.getEntry(entryPath))
            }
        }

        // 删除源文件模拟跨设备导入
        listOf(turnaround1File, turnaround2File, emptyTurnaroundFile, foreignTurnaroundFile).forEach { file ->
            assertTrue("应成功删除源文件 ${file.name}", file.delete())
        }

        val targetAssetsDir = File(testRootDir, "target_review_turnaround_assets")
        val imported = ProjectBackupManager.importPortableProjectArchive(
            zipFile = exported,
            assetsTargetDir = targetAssetsDir
        )

        assertEquals(ProjectBackupManager.ARCHIVE_VERSION_V2, imported.archiveVersion)
        assertFalse(imported.sidecar.isEmpty())

        val newChar1 = imported.characters.first { it.name == "沈砚" }
        val newChar2 = imported.characters.first { it.name == "苏清" }
        val newEp1 = imported.episodes.first { it.episodeNumber == 1 }
        val newEp2 = imported.episodes.first { it.episodeNumber == 2 }
        val newShot1 = imported.shots.first { it.episodeId == newEp1.id }
        val newShot2 = imported.shots.first { it.episodeId == newEp2.id }

        assertNotEquals(char1.id, newChar1.id)
        assertNotEquals(char2.id, newChar2.id)
        assertNotEquals(shot1.id, newShot1.id)
        assertNotEquals(shot2.id, newShot2.id)

        // 1. 校验导演审片批注 JSON 重映射与脏数据过滤
        assertNotNull(imported.sidecar.reviewNotesJson)
        val restoredNotes = testJson.parseToJsonElement(imported.sidecar.reviewNotesJson!!) as JsonArray
        assertEquals(2, restoredNotes.size)

        val note1 = restoredNotes[0] as JsonObject
        assertNotEquals("note_1", note1.getValue("id").jsonPrimitive.content)
        assertEquals(imported.project.id, note1["projectId"]?.jsonPrimitive?.content)
        assertEquals(newEp1.id, note1["episodeId"]?.jsonPrimitive?.content)
        assertEquals(newShot1.id, note1["shotId"]?.jsonPrimitive?.content)
        assertEquals("镜头推轨再慢0.5秒", note1["comment"]?.jsonPrimitive?.content)
        assertEquals("OPEN", note1["status"]?.jsonPrimitive?.content)

        val note2 = restoredNotes[1] as JsonObject
        assertNotEquals("note_2", note2.getValue("id").jsonPrimitive.content)
        assertNotEquals(note1["id"], note2["id"])
        assertEquals(imported.project.id, note2["projectId"]?.jsonPrimitive?.content)
        assertEquals(newEp2.id, note2["episodeId"]?.jsonPrimitive?.content)
        assertEquals(newShot2.id, note2["shotId"]?.jsonPrimitive?.content)
        assertEquals("冷暖光对比加强", note2["comment"]?.jsonPrimitive?.content)
        assertEquals("RESOLVED", note2["status"]?.jsonPrimitive?.content)

        // 2. 校验角色三视图重映射、落盘目录与字节一致性
        val restoredTurnarounds = imported.sidecar.characterTurnaroundFiles
        assertEquals(setOf(newChar1.id, newChar2.id), restoredTurnarounds.keys)

        val expectedTurnaroundDir = File(targetAssetsDir.canonicalFile, "character_turnarounds")
        val restoredChar1File = restoredTurnarounds.getValue(newChar1.id)
        val restoredChar2File = restoredTurnarounds.getValue(newChar2.id)
        assertTrue(restoredChar1File.exists())
        assertTrue(restoredChar2File.exists())
        assertEquals(expectedTurnaroundDir.canonicalPath, restoredChar1File.parentFile?.canonicalPath)
        assertEquals(expectedTurnaroundDir.canonicalPath, restoredChar2File.parentFile?.canonicalPath)
        assertArrayEquals(turnaround1Bytes, restoredChar1File.readBytes())
        assertArrayEquals(turnaround2Bytes, restoredChar2File.readBytes())

        // 3. 校验 SidecarRestorePayload.isEmpty() 对两个新字段的判定
        assertTrue(SidecarRestorePayload().isEmpty())
        assertFalse(SidecarRestorePayload(reviewNotesJson = imported.sidecar.reviewNotesJson).isEmpty())
        assertFalse(SidecarRestorePayload(characterTurnaroundFiles = mapOf(newChar1.id to restoredChar1File)).isEmpty())
    }

    @Test
    fun `importPortableArchiveZip blocks zip slip in reviewNotesEntry and characterTurnaroundEntries`() {
        val validPayload = ProjectBackupPayload(
            schemaVersion = ProjectBackupManager.SCHEMA_VERSION,
            archiveVersion = ProjectBackupManager.ARCHIVE_VERSION_V2,
            project = DramaProject(
                id = "proj_sec_rt",
                title = "审片与三视图安全测试",
                genre = DramaGenre.CYBER_SCI_FI,
                logline = "manifest 路径穿越校验"
            ),
            characters = listOf(
                CharacterAsset(
                    id = "char_sec_1",
                    projectId = "proj_sec_rt",
                    name = "测试角色",
                    roleTag = "主角",
                    appearancePrompt = "A",
                    wardrobePrompt = "B"
                )
            )
        )

        val badReviewZip = File(testRootDir, "malicious_review_entry.zip")
        val badReviewManifest = PortableArchiveSidecarManifest(
            archiveVersion = ProjectBackupManager.ARCHIVE_VERSION_V2,
            originalProjectId = "proj_sec_rt",
            entrySha256 = mapOf("project_backup.json" to testJson.encodeToString(validPayload).encodeToByteArray().archiveTestSha256()),
            reviewNotesEntry = "sidecar/../../etc/passwd"
        )
        ZipOutputStream(FileOutputStream(badReviewZip)).use { zos ->
            zos.putNextEntry(ZipEntry("project_backup.json"))
            zos.write(testJson.encodeToString(validPayload).toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("sidecar/manifest.json"))
            zos.write(testJson.encodeToString(badReviewManifest).toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        try {
            ProjectBackupManager.importPortableArchiveZip(badReviewZip, File(testRootDir, "safe_review_dir"))
            fail("应当拦截 reviewNotesEntry 中的 Zip Slip 路径穿越")
        } catch (e: SecurityException) {
            assertTrue(e.message.orEmpty().contains("Zip Slip"))
        }

        val badTurnaroundZip = File(testRootDir, "malicious_turnaround_entry.zip")
        val badTurnaroundManifest = PortableArchiveSidecarManifest(
            archiveVersion = ProjectBackupManager.ARCHIVE_VERSION_V2,
            originalProjectId = "proj_sec_rt",
            entrySha256 = mapOf("project_backup.json" to testJson.encodeToString(validPayload).encodeToByteArray().archiveTestSha256()),
            characterTurnaroundEntries = mapOf("char_sec_1" to "sidecar/character_turnarounds/../../../etc/passwd")
        )
        ZipOutputStream(FileOutputStream(badTurnaroundZip)).use { zos ->
            zos.putNextEntry(ZipEntry("project_backup.json"))
            zos.write(testJson.encodeToString(validPayload).toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("sidecar/manifest.json"))
            zos.write(testJson.encodeToString(badTurnaroundManifest).toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        try {
            ProjectBackupManager.importPortableArchiveZip(badTurnaroundZip, File(testRootDir, "safe_turnaround_dir"))
            fail("应当拦截 characterTurnaroundEntries 中的 Zip Slip 路径穿越")
        } catch (e: SecurityException) {
            assertTrue(e.message.orEmpty().contains("Zip Slip"))
        }
    }
}

internal fun ByteArray.archiveTestSha256(): String = java.security.MessageDigest.getInstance("SHA-256")
    .digest(this).joinToString("") { "%02x".format(it) }
