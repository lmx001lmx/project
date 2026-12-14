package com.huangguo.drama.data

import android.content.Context
import android.util.Base64
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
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
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Wave13StreamingExportAndBackupTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File

    private val testJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        ProviderCircuitBreaker.shared.resetAll()
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "wave13_stream_test_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        ProviderCircuitBreaker.shared.resetAll()
        db.close()
        testRootDir.deleteRecursively()
        File(context.cacheDir, COMPOSER_GAPS_DIR_NAME).deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun buildRepository(subDir: String = "repo"): Pair<DramaRepository, File> {
        val root = File(testRootDir, subDir).apply { mkdirs() }
        val exportsDir = File(root, "exports").apply { mkdirs() }
        val shotsDir = File(root, "shots").apply { mkdirs() }
        val keyframesDir = File(root, "keyframes").apply { mkdirs() }
        val audioDir = File(root, "audio").apply { mkdirs() }
        val theaterCacheDir = File(root, "theater").apply { mkdirs() }
        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val configStore = SecureConfigStore(context)
        val synthesizer = LocalDramaVideoSynthesizer()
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
            synthesizer = synthesizer,
            episodeAssembler = EpisodeVideoAssembler(context),
            theaterCacheDir = theaterCacheDir,
            exportsDir = exportsDir,
            imageService = ImageGenerationService(httpSupport, keyframesDir),
            cloudTtsService = CloudTtsService(okHttpClient, audioDir, context),
            keyframesDir = keyframesDir,
            audioDir = audioDir,
            httpSupport = httpSupport,
            appContext = context
        )
        return repo to exportsDir
    }

    @Test
    fun `streaming html export writes multi-shot storyboard atomically with exact chunked base64 images`() = runTest {
        val (repo, exportsDir) = buildRepository("html_stream")
        val dao = db.dramaDao()

        val project = DramaProject(
            id = "proj_w13_html",
            title = "风雪长安 <导演版>",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "流式 HTML 导出验证"
        )
        val char1 = CharacterAsset(
            id = "char_w13_1",
            projectId = project.id,
            name = "沈砚",
            roleTag = "男主",
            appearancePrompt = "俊朗青年剑客",
            wardrobePrompt = "玄色暗纹锦衣"
        )
        val scene1 = SceneAsset(
            id = "scene_w13_1",
            projectId = project.id,
            name = "朱雀大街",
            environmentPrompt = "大雪纷飞的古代长安朱雀大街"
        )
        val episode = Episode(
            id = "ep_w13_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "雪夜惊雷",
            synopsis = "长安城中突降暴雪 & 密信失窃",
            hookEnding = "黑衣人跃入暗巷"
        )

        // Create a deterministic 25,001-byte PNG file (spans multiple 12KB Base64 chunks + non-multiple-of-3 tail)
        val keyframeBytes = ByteArray(25_001) { idx -> ((idx * 37 + 13) and 0xFF).toByte() }
        val keyframeFile = File(repo.keyframesDir, "kf_shot1.png").apply {
            parentFile?.mkdirs()
            writeBytes(keyframeBytes)
        }

        // Second shot with JPEG image of exact 12,288 bytes (exact multiple of 3 & chunk size)
        val jpgBytes = ByteArray(12_288) { idx -> ((idx * 19 + 5) and 0xFF).toByte() }
        val jpgFile = File(repo.keyframesDir, "kf_shot2.jpg").apply {
            writeBytes(jpgBytes)
        }

        val shot1 = StoryboardShot(
            id = "shot_w13_1",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            sceneId = scene1.id,
            characterIds = listOf(char1.id),
            visualPrompt = "雪夜长街，灯笼摇曳",
            narration = "那一夜，长安未眠。",
            dialogue = "沈砚：\"谁在那里？\"",
            sfxCue = "风雪呼啸",
            durationSeconds = 5,
            keyframeLocalPath = keyframeFile.absolutePath
        )
        val shot2 = StoryboardShot(
            id = "shot_w13_2",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 2,
            sceneId = scene1.id,
            visualPrompt = "屋檐黑影一闪而过",
            dialogue = "",
            durationSeconds = 4,
            keyframeLocalPath = jpgFile.absolutePath
        )
        val shot3 = StoryboardShot(
            id = "shot_w13_3",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 3,
            visualPrompt = "空镜雪落青石板",
            dialogue = "",
            durationSeconds = 3,
            keyframeLocalPath = ""
        )

        dao.upsertProject(project.toEntity())
        dao.upsertCharacters(listOf(char1.toEntity()))
        dao.upsertScene(scene1.toEntity())
        dao.upsertEpisodes(listOf(episode.toEntity()))
        dao.upsertShots(listOf(shot1.toEntity(), shot2.toEntity(), shot3.toEntity()))

        val outFile = repo.exportStoryboardHtmlImpl(episode.id).getOrThrow()

        assertTrue("Exported HTML file should exist", outFile.exists() && outFile.isFile)
        assertTrue("Exported HTML file should be non-empty", outFile.length() > 0L)

        // Verify no leftover .tmp files in exportsDir (atomic move cleaned up temp sibling)
        val leftoverTemps = exportsDir.listFiles().orEmpty().filter {
            it.name.startsWith(".tmp_") || it.name.endsWith(".tmp")
        }
        assertTrue("No leftover temp files should remain after atomic move: $leftoverTemps", leftoverTemps.isEmpty())

        val html = outFile.readText(Charsets.UTF_8)
        assertTrue(html.startsWith("<!DOCTYPE html>"))
        assertTrue(html.trimEnd().endsWith("</html>"))
        assertTrue("HTML should escape title", html.contains("风雪长安 &lt;导演版&gt;"))
        assertTrue("HTML should escape synopsis", html.contains("长安城中突降暴雪 &amp; 密信失窃"))
        assertTrue("HTML should contain all 3 shots", html.contains("镜 #1") && html.contains("镜 #2") && html.contains("镜 #3"))
        assertTrue("Shot 3 without keyframe should render placeholder", html.contains("镜 #3 暂无关键帧"))

        // Extract and decode Base64 data URIs for shot 1 (PNG) and shot 2 (JPEG)
        val pngRegex = Regex("""<img src="data:image/png;base64,([^"]+)" alt="镜#1" />""")
        val pngMatch = pngRegex.find(html)
        assertNotNull("Shot 1 PNG data URI should be present", pngMatch)
        val decodedPng = Base64.decode(pngMatch!!.groupValues[1], Base64.DEFAULT)
        assertArrayEquals("Chunked Base64 PNG must match original bytes exactly", keyframeBytes, decodedPng)

        val jpgRegex = Regex("""<img src="data:image/jpeg;base64,([^"]+)" alt="镜#2" />""")
        val jpgMatch = jpgRegex.find(html)
        assertNotNull("Shot 2 JPEG data URI should be present", jpgMatch)
        val decodedJpg = Base64.decode(jpgMatch!!.groupValues[1], Base64.DEFAULT)
        assertArrayEquals("Chunked Base64 JPEG must match original bytes exactly", jpgBytes, decodedJpg)
    }

    @Test
    fun `streaming json backup and portable zip round trip verify sha256 and detect tampering`() {
        val srcDir = File(testRootDir, "backup_src").apply { mkdirs() }
        val clipBytes = "MP4_STREAMING_CLIP_PAYLOAD_WAVE13".toByteArray(Charsets.UTF_8)
        val clipFile = File(srcDir, "shot1_clip.mp4").apply { writeBytes(clipBytes) }

        val project = DramaProject(
            id = "proj_w13_bak",
            title = "流式备份测试剧",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "验证 encodeToStream / decodeFromStream 与 SHA-256 校验"
        )
        val char1 = CharacterAsset(
            id = "char_w13_a",
            projectId = project.id,
            name = "陆明",
            roleTag = "男主",
            appearancePrompt = "冷峻青年",
            wardrobePrompt = "黑色风衣"
        )
        val scene1 = SceneAsset(
            id = "scene_w13_a",
            projectId = project.id,
            name = "天台夜景",
            environmentPrompt = "都市高楼天台夜景"
        )
        val episode1 = Episode(
            id = "ep_w13_a",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一集",
            synopsis = "流式备份测试剧第一集"
        )
        val shot1 = StoryboardShot(
            id = "shot_w13_a",
            episodeId = episode1.id,
            projectId = project.id,
            shotIndex = 1,
            sceneId = scene1.id,
            characterIds = listOf(char1.id),
            visualPrompt = "霓虹闪烁的天台",
            dialogue = "",
            localVideoPath = clipFile.absolutePath,
            durationSeconds = 5
        )
        val take1 = ShotTake(
            id = "take_w13_a",
            shotId = shot1.id,
            projectId = project.id,
            providerId = "kling",
            modelName = "kling-v2-master",
            localVideoPath = clipFile.absolutePath,
            isSelected = true,
            note = "主镜头"
        )

        // 1. Streaming JSON file export -> import round-trip
        val jsonOut = File(testRootDir, "project_backup_stream.json")
        val summary = ProjectBackupManager.exportProjectToFile(
            project = project,
            characters = listOf(char1),
            scenes = listOf(scene1),
            episodes = listOf(episode1),
            shots = listOf(shot1),
            takes = listOf(take1),
            outputFile = jsonOut
        )
        assertEquals(project.id, summary.projectId)
        assertTrue(jsonOut.exists() && jsonOut.length() > 0L)
        assertFalse("Temp .tmp file should be cleaned up", File(jsonOut.parentFile, "${jsonOut.name}.tmp").exists())

        val remappedJson = ProjectBackupManager.importProjectBackup(jsonOut)
        assertEquals(project.title, remappedJson.project.title)
        assertNotEquals(project.id, remappedJson.project.id)
        assertEquals(1, remappedJson.characters.size)
        assertEquals(1, remappedJson.scenes.size)
        assertEquals(1, remappedJson.episodes.size)
        assertEquals(1, remappedJson.shots.size)
        assertEquals(1, remappedJson.takes.size)

        // Whitespace-only JSON file should still throw IllegalArgumentException("备份文件内容为空")
        val blankFile = File(testRootDir, "blank_backup.json").apply { writeText("   \n\t  ", Charsets.UTF_8) }
        try {
            ProjectBackupManager.importProjectBackup(blankFile)
            fail("Expected IllegalArgumentException for whitespace-only backup")
        } catch (e: IllegalArgumentException) {
            assertTrue("Unexpected message: ${e.message}", e.message.orEmpty().contains("空"))
        }

        // 2. Streaming Portable ZIP archive export -> import round-trip with SHA-256 verification
        val zipOut = File(testRootDir, "portable_stream.zip")
        val sidecar = SidecarExportBundle(
            glossaryJson = """{"pronunciationMap":{"重":"chong"}}""",
            lockedShotIds = setOf(shot1.id)
        )
        ProjectBackupManager.exportPortableProjectArchive(
            project = project,
            characters = listOf(char1),
            scenes = listOf(scene1),
            episodes = listOf(episode1),
            shots = listOf(shot1),
            takes = listOf(take1),
            outputZipFile = zipOut,
            sidecar = sidecar
        )
        assertTrue(zipOut.exists() && zipOut.length() > 0L)

        // Verify sidecar_manifest.json contains SHA-256 for project.json
        ZipFile(zipOut).use { zf ->
            val manifestEntry = zf.getEntry(ProjectBackupManager.ARCHIVE_SIDECAR_MANIFEST_ENTRY)
            assertNotNull(manifestEntry)
            val manifestObj = testJson.parseToJsonElement(
                zf.getInputStream(manifestEntry).readBytes().toString(Charsets.UTF_8)
            ).jsonObject
            val shaMap = manifestObj["entrySha256"]?.jsonObject
            assertNotNull("entrySha256 map should be present in manifest", shaMap)
            val projectJsonSha = shaMap!![ProjectBackupManager.ARCHIVE_JSON_ENTRY]?.jsonPrimitive?.content
            assertTrue("project.json SHA-256 should be 64 hex chars", projectJsonSha != null && projectJsonSha.length == 64)
        }

        val restoreDir = File(testRootDir, "restore_ok").apply { mkdirs() }
        val importedZip = ProjectBackupManager.importPortableArchiveZip(zipOut, restoreDir)
        assertEquals(project.title, importedZip.project.title)
        assertEquals(1, importedZip.shots.size)
        val restoredClip = File(importedZip.shots.first().localVideoPath)
        assertTrue("Restored clip file should exist", restoredClip.exists())
        assertArrayEquals(clipBytes, restoredClip.readBytes())
        assertTrue("Locked shot ID should be remapped", importedZip.sidecar.lockedShotIds.contains(importedZip.shots.first().id))

        val unsigned = File(testRootDir, "unsigned.zip")
        ZipFile(zipOut).use { zip ->
            ZipOutputStream(unsigned.outputStream()).use { out ->
                for (entry in zip.entries()) {
                    out.putNextEntry(ZipEntry(entry.name))
                    zip.getInputStream(entry).use { input ->
                        if (entry.name == ProjectBackupManager.ARCHIVE_SIDECAR_MANIFEST_ENTRY) {
                            val obj = testJson.parseToJsonElement(input.readBytes().decodeToString()).jsonObject
                            out.write(kotlinx.serialization.json.JsonObject(obj - "entrySha256").toString().encodeToByteArray())
                        } else input.copyTo(out)
                    }
                    out.closeEntry()
                }
            }
        }
        assertTrue(runCatching {
            ProjectBackupManager.importPortableArchiveZip(unsigned, File(testRootDir, "unsigned"))
        }.exceptionOrNull()?.message.orEmpty().contains("清单"))

        // 3. Tamper with project.json inside ZIP -> SHA-256 verification MUST reject it
        val tamperedZip = File(testRootDir, "portable_tampered.zip")
        ZipFile(zipOut).use { zf ->
            ZipOutputStream(FileOutputStream(tamperedZip)).use { zos ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    zos.putNextEntry(ZipEntry(entry.name))
                    val rawBytes = zf.getInputStream(entry).readBytes()
                    if (entry.name == ProjectBackupManager.ARCHIVE_JSON_ENTRY) {
                        val tamperedText = rawBytes.toString(Charsets.UTF_8)
                            .replace("流式备份测试剧", "被篡改的标题")
                        zos.write(tamperedText.toByteArray(Charsets.UTF_8))
                    } else {
                        zos.write(rawBytes)
                    }
                    zos.closeEntry()
                }
            }
        }
        val tamperedRestoreDir = File(testRootDir, "restore_tampered").apply { mkdirs() }
        val assetEntryName = ZipFile(zipOut).use { zip ->
            zip.entries().asSequence().map { it.name }
                .first { it.startsWith("assets/") && !it.endsWith("/") }
        }
        val preservedAsset = File(tamperedRestoreDir, assetEntryName)
        preservedAsset.parentFile?.mkdirs()
        val previousAssetBytes = "pre-existing asset".toByteArray(Charsets.UTF_8)
        preservedAsset.writeBytes(previousAssetBytes)
        try {
            ProjectBackupManager.importPortableArchiveZip(tamperedZip, tamperedRestoreDir)
            fail("Tampered project.json should fail SHA-256 verification")
        } catch (e: Exception) {
            assertTrue(
                "Error should mention SHA-256 or integrity mismatch, got: ${e.message}",
                e.message.orEmpty().contains("SHA-256", ignoreCase = true) ||
                    e.message.orEmpty().contains("校验", ignoreCase = true) ||
                    e.message.orEmpty().contains("篡改", ignoreCase = true)
            )
        }
        assertArrayEquals(
            "A failed restore must put pre-existing asset files back",
            previousAssetBytes,
            preservedAsset.readBytes()
        )

        // 4. Bounded stream check still enforces maxBytes
        val oversized = ByteArray(128) { 'A'.code.toByte() }
        try {
            ProjectBackupManager.readStreamUtf8Bounded(
                input = ByteArrayInputStream(oversized),
                maxBytes = 64L,
                entryName = "oversized.json"
            )
            fail("Expected IOException when stream exceeds maxBytes")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("64"))
        }
    }

    @Test
    fun `cleanupOrphanedTempFiles reclaims stale composer_gaps wav leftovers while preserving fresh files`() = runTest {
        val (repo, exportsDir) = buildRepository("orphan_gaps")
        val gapDir = File(context.cacheDir, COMPOSER_GAPS_DIR_NAME).apply {
            deleteRecursively()
            mkdirs()
        }

        val now = System.currentTimeMillis()
        val staleTimestamp = now - COMPOSER_GAPS_STALE_THRESHOLD_MS - 60_000L

        val staleGapWav1 = File(gapDir, "gap_0_tail_12345.wav").apply {
            writeBytes(ByteArray(4096) { 1 })
            setLastModified(staleTimestamp)
        }
        val staleGapWav2 = File(gapDir, "sfx_mix_1_99999.wav").apply {
            writeBytes(ByteArray(2048) { 2 })
            setLastModified(staleTimestamp)
        }
        val freshActiveWav = File(gapDir, "gap_active_now.wav").apply {
            writeBytes(ByteArray(1024) { 3 })
            setLastModified(now)
        }
        val exportTmp = File(exportsDir, ".tmp_abandoned_storyboard.html").apply {
            writeBytes(ByteArray(512) { 4 })
            assertTrue(setLastModified(now - 86_500_000L))
        }
        val freshExport = File(exportsDir, ".tmp_writing.mp4").apply { writeText("working") }

        val freedBytes = repo.cleanupOrphanedTempFilesImpl().getOrThrow()

        assertFalse("Stale composer_gaps WAV #1 should be deleted", staleGapWav1.exists())
        assertFalse("Stale composer_gaps WAV #2 should be deleted", staleGapWav2.exists())
        assertFalse("Orphaned .tmp file in exportsDir should be deleted", exportTmp.exists())
        assertTrue(freshExport.exists())
        assertTrue("Fresh active composer_gaps WAV should be preserved", freshActiveWav.exists())
        assertEquals(4096L + 2048L + 512L, freedBytes)
    }
}
