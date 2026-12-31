package com.huangguo.drama.data

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicCharacterBibleEntry
import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.data.local.GlobalActorAsset
import com.huangguo.drama.data.local.GlobalAssetLibraryStore
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.data.local.SecretCipher
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class Batch1StorageAndComicHardeningTest {

    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("batch1_storage_comic_hardening").toFile()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    private fun writeValidPng(file: File): File {
        file.parentFile?.mkdirs()
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            FileOutputStream(file).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            bmp.recycle()
        }
        return file
    }

    @Test
    fun `exportImagesToOfflineHtml fails fast instead of silently dropping corrupted pages`() {
        val validImg = writeValidPng(File(tempRoot, "page_1.png"))
        val corruptImg = File(tempRoot, "page_2.png").apply { writeText("not-a-valid-image") }
        val outputHtml = File(tempRoot, "reader.html")

        val result = runCatching {
            ComicExporter.exportImagesToOfflineHtml(
                imageFiles = listOf(validImg, corruptImg),
                outputHtml = outputHtml,
                title = "严格导出校验"
            )
        }

        assertTrue("存在损坏页时应抛 IOException", result.exceptionOrNull() is IOException)
        assertFalse("失败时不应落盘残缺 HTML", outputHtml.exists())
    }

    @Test
    fun `publishOmnibus rejects empty file list without crashing with NoSuchElementException`() {
        val store = ComicBookStore(File(tempRoot, "comics"))
        val result = runCatching {
            store.publishOmnibus(
                projectId = "proj_empty",
                chapters = emptyList(),
                files = emptyList(),
                job = null
            )
        }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `SecureConfigStore resetCorruptedEncryptedConfigs does not reset Keystore alias on JSON-only corruption`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var resetCalls = 0
        var corruptLlmJson = false
        val cipher = object : SecretCipher {
            override fun encrypt(plainText: String): String = plainText
            override fun decrypt(cipherText: String): String {
                if (corruptLlmJson && cipherText.contains("llm-to-corrupt")) {
                    return "{malformed-json"
                }
                return cipherText
            }
            override fun resetKeyAlias(): Boolean {
                resetCalls++
                return true
            }
        }
        val store = SecureConfigStore(context, cipher)
        store.clearAllForTest()
        try {
            store.saveLlmConfig(LlmModelConfig(modelName = "llm-to-corrupt"))
            store.saveImageConfig(ImageModelConfig(modelName = "healthy-image-model"))
            corruptLlmJson = true

            val cleared = store.resetCorruptedEncryptedConfigs()
            assertEquals(1, cleared)
            assertEquals("非 Keystore 故障绝不可重置共享密钥别名", 0, resetCalls)
            assertEquals("healthy-image-model", store.getImageConfig().modelName)
        } finally {
            store.clearAllForTest()
        }
    }

    @Test
    fun `PromptPresetStore quarantines corrupt JSON and refuses overwrite on mutation`() {
        val dir = File(tempRoot, "presets").apply { mkdirs() }
        val store = PromptPresetStore(dir)
        val presetsFile = File(dir, PromptPresetStore.PRESETS_FILE_NAME)
        presetsFile.writeText("{corrupted-json-payload")

        val saveResult = runCatching {
            store.saveCustomPreset(
                PromptPreset(
                    id = "custom_1",
                    name = "测试预设",
                    category = PresetCategory.CINEMA_LIGHTING,
                    lensSpec = "",
                    lightingSpec = "",
                    colorGradeSpec = "",
                    promptSuffix = "冷月逆光",
                    isBuiltIn = false
                )
            )
        }

        assertTrue("损坏文件状态下保存应中止而非覆写清空", saveResult.isFailure)
        val backups = dir.listFiles().orEmpty().filter { it.name.contains(".corrupt.") }
        assertTrue("应备份损坏的原预设文件", backups.isNotEmpty())
        assertEquals("{corrupted-json-payload", presetsFile.readText())
    }

    @Test
    fun `GlobalAssetLibraryStore refuses to overwrite live index when library_index is corrupt`() {
        val dir = File(tempRoot, "global_lib").apply { mkdirs() }
        val store = GlobalAssetLibraryStore(dir)
        val indexFile = store.getIndexFile().apply {
            parentFile?.mkdirs()
            writeText("{broken-global-library-index")
        }

        val saveResult = runCatching {
            store.saveActor(GlobalActorAsset(id = "actor_1", displayName = "林默"))
        }

        assertTrue("损坏索引下写入应拒绝覆写", saveResult.isFailure)
        val backups = store.getLibraryDir().listFiles().orEmpty().filter { it.name.contains(".corrupt.") }
        assertTrue("应保留损坏索引备份", backups.isNotEmpty())
        assertEquals("{broken-global-library-index", indexFile.readText())
    }

    @Test
    fun `ProjectSidecarRegistry auditOrphanedSidecars detects orphaned webtoon pose template project directories`() {
        val baseDir = File(tempRoot, "sidecars").apply { mkdirs() }
        val activeManifest = poseTemplateManifestFile(baseDir, "proj_active")
        val orphanManifest = poseTemplateManifestFile(baseDir, "proj_orphan")
        writePoseTemplateList(activeManifest, emptyList())
        writePoseTemplateList(orphanManifest, emptyList())

        val report = ProjectSidecarRegistry.auditOrphanedSidecars(
            baseDir = baseDir,
            activeProjectIds = setOf("proj_active")
        )

        val poseOrphans = report.orphanedEntries.filter {
            it.storeId == ProjectSidecarRegistry.ID_WEBTOON_POSE_TEMPLATES
        }
        assertEquals(1, poseOrphans.size)
        assertEquals("proj_orphan", poseOrphans.first().inferredProjectId)
    }

    @Test
    fun `ProjectBackupManager round-trip preserves filmPlansJson and comic bible headshot and loungewear portraits`() {
        val srcDir = File(tempRoot, "src_media").apply { mkdirs() }
        val headshot = writeValidPng(File(srcDir, "headshot.png"))
        val loungewear = writeValidPng(File(srcDir, "loungewear.png"))
        val archiveFile = File(tempRoot, "backup.zip")
        val restoreDir = File(tempRoot, "restored").apply { mkdirs() }

        val project = DramaProject(
            id = "proj_src",
            title = "归档完整性测试",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "测试"
        )
        val episode = Episode(
            id = "ep_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一集",
            synopsis = "简介"
        )
        val shot = StoryboardShot(
            id = "shot_1",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "雨夜特写",
            dialogue = "你好"
        )
        val expectedFilmPlans = """[{"id":"plan_1","title":"成片时间线"}]"""
        val bible = ComicBibleState(
            projectId = project.id,
            characters = listOf(
                ComicCharacterBibleEntry(
                    characterName = "苏晚",
                    headshotImagePath = headshot.absolutePath,
                    loungewearPortraitPath = loungewear.absolutePath
                )
            )
        )

        ProjectBackupManager.exportPortableProjectArchive(
            project = project,
            characters = emptyList(),
            scenes = emptyList(),
            episodes = listOf(episode),
            shots = listOf(shot),
            outputZipFile = archiveFile,
            sidecar = SidecarExportBundle(
                comicBible = bible,
                filmPlansJson = expectedFilmPlans
            )
        )

        val imported = ProjectBackupManager.importPortableProjectArchive(
            zipFile = archiveFile,
            assetsTargetDir = restoreDir
        )

        assertEquals(expectedFilmPlans, imported.sidecar.filmPlansJson)
        val restoredChar = imported.sidecar.comicBible?.characters?.singleOrNull()
        assertNotNull(restoredChar)
        assertTrue(restoredChar!!.headshotImagePath.isNotBlank())
        assertTrue(restoredChar.loungewearPortraitPath.isNotBlank())
        assertNotEquals(headshot.absolutePath, restoredChar.headshotImagePath)
        assertNotEquals(loungewear.absolutePath, restoredChar.loungewearPortraitPath)
        assertTrue(File(restoredChar.headshotImagePath).isFile)
        assertTrue(File(restoredChar.loungewearPortraitPath).isFile)
    }
}
