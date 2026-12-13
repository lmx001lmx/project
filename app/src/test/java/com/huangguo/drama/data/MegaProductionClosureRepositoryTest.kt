package com.huangguo.drama.data

import android.content.Context
import android.media.MediaMetadataRetriever
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.agent.AgentApprovalPolicy
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.agent.RepositoryNovelToolExecutor
import com.huangguo.drama.agent.ToolExecutionContext
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.CharacterVisualVariant
import com.huangguo.drama.data.local.ProductionProfilePreset
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import com.huangguo.drama.media.SrtSubtitleExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MegaProductionClosureRepositoryTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "mega_closure_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        db.close()
        testRootDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun buildRepository(
        okHttpClient: OkHttpClient = OkHttpClient()
    ): DramaRepository {
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val audioDir = File(testRootDir, "audio").apply { mkdirs() }
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val configStore = SecureConfigStore(context)
        val synthesizer = LocalDramaVideoSynthesizer()

        val fakeAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.LOCAL_DEMO

            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                val outFile = File(shotsDir, "fake_${request.shotId}_${System.nanoTime()}.mp4").apply {
                    writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture(128))
                }
                return VideoTaskSubmission(
                    taskId = "fake_task_${request.shotId}",
                    immediateVideoUrl = outFile.absolutePath
                )
            }

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.SUCCEEDED,
                progressPercent = 100,
                videoUrl = submission.immediateVideoUrl
            )

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK 120ms", 120L)
        }

        val registry = VideoModelAdapterRegistry(listOf(fakeAdapter))
        val coordinator = VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            httpClient = okHttpClient,
            shotsDir = shotsDir
        )

        return DramaRepository(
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
            appContext = context,
            roomDatabase = db
        )
    }

    private fun buildMinimalDocxBytes(paragraphs: List<String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("word/document.xml"))
            val body = paragraphs.joinToString("") { p ->
                val escaped = p.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                "<w:p><w:r><w:t>$escaped</w:t></w:r></w:p>"
            }
            val xml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>$body</w:body></w:document>""".trimIndent()
            zos.write(xml.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    private fun writeValidWavFile(target: File, durationMs: Long = 2000L): File {
        target.parentFile?.mkdirs()
        val sampleRate = 16_000
        val channels = 1
        val bitsPerSample = 16
        val bytesPerSample = bitsPerSample / 8
        val numSamples = ((sampleRate * durationMs) / 1000L).toInt().coerceAtLeast(160)
        val dataSize = numSamples * channels * bytesPerSample
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * channels * bytesPerSample)
            putShort((channels * bytesPerSample).toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        FileOutputStream(target).use { fos ->
            fos.write(header)
            fos.write(ByteArray(dataSize))
        }
        return target
    }

    @Test
    fun importNovelMarkdownAndDocxAsProject_createsProjectsAndEpisodes() = runTest {
        val repo = buildRepository()

        val mdNovel = """
            # 苍穹剑尊
            
            ## 第一章 暴雨夜觉醒
            林渊站在破庙屋檐下，冷笑道：「你们欠我的，今晚一并讨回。」
            
            ## 第二章 宗门大比
            次日清晨，林渊踏上演武场，一剑震慑全场。
        """.trimIndent()
        val mdProject = repo.importNovelMarkdownAsProject(
            rawText = mdNovel,
            defaultTitle = "苍穹剑尊",
            genre = DramaGenre.GOD_OF_WAR,
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            narratorVoiceId = "zh_male_narrator_warm"
        ).getOrThrow()
        assertEquals("苍穹剑尊", mdProject.title)
        assertEquals("16:9", mdProject.aspectRatio)
        assertEquals("zh_male_narrator_warm", mdProject.narratorVoiceId)
        val mdEpisodes = db.dramaDao().getProjectEpisodes(mdProject.id)
        assertTrue(mdEpisodes.size >= 2)

        val docxBytes = buildMinimalDocxBytes(
            listOf(
                "第一章 契约重逢",
                "沈清欢推开宴会厅大门，说道：「这纸婚约，我来撕。」",
                "第二章 逆风翻盘",
                "陆景深沉默片刻，低声道：「你终于回来了。」"
            )
        )
        val docxProject = repo.importNovelDocxAsProject(
            inputStream = ByteArrayInputStream(docxBytes),
            defaultTitle = "契约重逢录",
            genre = DramaGenre.DOMINEERING_CEO,
            aspectRatio = VideoAspectRatio.PORTRAIT_9_16.ratio
        ).getOrThrow()
        assertEquals("契约重逢录", docxProject.title)
        assertEquals("9:16", docxProject.aspectRatio)
        assertTrue(db.dramaDao().getProjectEpisodes(docxProject.id).size >= 2)
    }

    @Test
    fun novelImportToolOnlyAppendsToAnExplicitExistingProject() = runTest {
        val client = OkHttpClient.Builder().addInterceptor { error("Novel import must stay local") }.build()
        val repo = buildRepository(client)
        val existing = repo.createProject("原著 A", DramaGenre.CYBER_SCI_FI, "原章", "写实", VideoProviderType.LOCAL_DEMO.id)
        val original = Episode("novel_a_original", existing.id, 1, "原章", "已有正文")
        db.dramaDao().upsertEpisode(original.toEntity())
        val executor = RepositoryNovelToolExecutor(repo, AgentModelSlotStore(testRootDir), NovelAgentClient(client))
        val toolContext = ToolExecutionContext("novel_import_session", existing.id, AgentApprovalPolicy(), 0.0)
        suspend fun importNovel(projectId: String?): com.huangguo.drama.agent.AgentToolExecutionResult {
            val args = buildJsonObject {
                put("title", "新小说")
                put("novel_text", "第一章 雨夜\n林岚推开门，沿着青石长街跑向码头。")
                if (projectId != null) put("project_id", projectId)
            }
            return executor.execute("import_novel_text", args.toString(), toolContext)
        }

        val newProjectIds = listOf(null, "  ").map { projectArg ->
            val result = importNovel(projectArg)
            assertTrue(result.summary, result.ok)
            Json.parseToJsonElement(result.payloadJson).jsonObject.getValue("project_id").jsonPrimitive.content
        }
        assertEquals(2, newProjectIds.distinct().size)
        newProjectIds.forEach { id ->
            assertNotEquals(existing.id, id)
            assertNotNull(repo.observeProject(id).first())
            assertTrue(db.dramaDao().getProjectEpisodes(id).isNotEmpty())
        }
        assertFalse(importNovel("missing_project").ok)
        assertEquals(listOf(original.toEntity()), db.dramaDao().getProjectEpisodes(existing.id))

        val appended = importNovel(existing.id)
        assertTrue(appended.summary, appended.ok)
        assertTrue(db.dramaDao().getProjectEpisodes(existing.id).size > 1)
    }

    @Test
    fun splitAndMerge_keepReviewNotesWithTheirShotsAndPreserveTiming() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("拆章", DramaGenre.ANCIENT_MYSTERY, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val episode = Episode("ep_split", project.id, 1, "雨夜", "上半章的开场对白。\n\n下半章的结尾对白。")
        val dao = db.dramaDao()
        dao.upsertEpisode(episode.toEntity())
        val shots = (1..3).map { StoryboardShot("split_$it", episode.id, project.id, it, visualPrompt = "镜头 $it", dialogue = "") }
        dao.upsertShots(shots.map { it.toEntity() })
        val store = repo.shotReviewNoteStore
        val first = store.addNote(project.id, episode.id, shots.first().id, ReviewIssueTag.OTHER, "上", 450L)
        val last = store.addNote(project.id, episode.id, shots.last().id, ReviewIssueTag.PACING, "下", 800L)
        val resolved = checkNotNull(store.toggleResolved(last.id, true))
        val request = repo.splitEpisodeInHalf(episode.id).exceptionOrNull() as ChapterCutRequired
        val (upper, lower) = request.confirm(2).getOrThrow()
        assertEquals(first, store.getNotesForEpisode(upper.id).single())
        assertEquals(resolved.copy(episodeId = lower.id), store.getNotesForEpisode(lower.id).single())
        repo.mergeEpisodeWithNext(upper.id).getOrThrow()
        assertEquals(setOf(first, resolved), store.getNotesForEpisode(upper.id).toSet())
        assertTrue(store.getNotesForEpisode(lower.id).isEmpty())
    }

    @Test
    fun projectDeletionPreservesSharedMusicTurnaroundFilmAndBackupOnlyMedia() = runTest {
        val repo = buildRepository()
        val removed = repo.createProject("待删", DramaGenre.GOD_OF_WAR, "旧", "写实", VideoProviderType.LOCAL_DEMO.id)
        val kept = repo.createProject("保留", DramaGenre.GOD_OF_WAR, "新", "写实", VideoProviderType.LOCAL_DEMO.id)
        val source = Episode("old_music", removed.id, 1, "旧", "旧")
        val film = File(repo.exportsDir, "longfilm_${removed.id}_123.mp4").apply { writeText("film") }
        val other = Episode("new_music", kept.id, 1, "新", "新", exportedVideoPath = film.path)
        repo.dao.upsertEpisodes(listOf(source.toEntity(), other.toEntity()))
        val music = File(repo.episodeBgmDir.apply { mkdirs() }, "bgm_${source.id}_123.wav").apply { writeText("music") }
        repo.updateEpisodeBgmPath(source.id, music.path)
        repo.updateEpisodeBgmPath(other.id, music.path)
        repo.dao.upsertEpisode(other.toEntity())
        val character = CharacterAsset("sheet_source", removed.id, "角色", "主角", "短发", "黑衣")
        val sheet = repo.turnaroundFileFor(character.id).apply { parentFile!!.mkdirs(); writeText("sheet") }
        repo.dao.upsertCharacters(listOf(character.toEntity(), character.copy(id = "sheet_reader", projectId = kept.id,
            referenceImageUrl = sheet.path).toEntity()))
        val archived = File(repo.keyframesDir, "backup_only.png").apply { writeText("archive") }
        repo.dao.upsertShot(StoryboardShot("archive_only", source.id, removed.id, 1, visualPrompt = "静帧",
            dialogue = "", keyframeLocalPath = archived.path).toEntity())
        repo.exportProjectBackupJson(removed.id).getOrThrow()
        repo.deleteProject(removed.id)
        assertEquals("music", File(repo.getEpisodeBgmPath(other.id)).readText())
        assertEquals("sheet", sheet.readText())
        assertEquals("film", film.readText())
        assertEquals("archive", archived.readText())
    }

    @Test
    fun longFilmRefusesChangesAfterRenderingAndRemovesPartialDeliverables() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("长片校验", DramaGenre.GOD_OF_WAR, "旧", "写实", VideoProviderType.LOCAL_DEMO.id)
        val file = File(testRootDir, "chapter.mp4").apply { writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture(256)) }
        val episode = Episode("chapter", project.id, 1, "原章", "旧", exportedVideoPath = file.path, exportedAt = 100L)
        val shot = StoryboardShot("versioned", episode.id, project.id, 1, visualPrompt = "窗边", dialogue = "原文",
            localVideoPath = file.path, status = ShotStatus.COMPLETED, updatedAt = 50L)
        repo.dao.upsertEpisode(episode.toEntity())
        repo.dao.upsertShot(shot.toEntity())
        val exportTime = repo.persistFilmTimeline(episode.id, file, listOf(shot), ProjectGlossaryConfig(), emptyMap())
        repo.dao.upsertEpisode(episode.copy(exportedAt = exportTime).toEntity())
        val result = repo.mergeChaptersToLongFilm(project.id, listOf(episode.id)) { percent ->
            if (percent == 100) kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                repo.dao.upsertShot(shot.copy(dialogue = "新文案").toEntity())
            }
        }
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("分镜或角色名已变化"))
        assertEquals("新文案", repo.dao.getShot(shot.id)?.dialogue)
        assertTrue(repo.exportsDir.listFiles().orEmpty().none { it.name.startsWith("longfilm_${project.id}_") })
        assertTrue(file.isFile)
    }

    @Test
    fun batchDelete_keepsOtherTakeDirectoriesAndSnapshotReferences() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("共享版本", DramaGenre.ANCIENT_MYSTERY, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val removed = Episode("ep_remove", project.id, 1, "旧", "旧")
        val kept = Episode("ep_keep", project.id, 2, "新", "新")
        val dao = db.dramaDao()
        dao.upsertEpisodes(listOf(removed.toEntity(), kept.toEntity()))
        val source = StoryboardShot("source", removed.id, project.id, 1, visualPrompt = "旧镜头", dialogue = "")
        val target = StoryboardShot("target", kept.id, project.id, 1, visualPrompt = "新镜头", dialogue = "")
        val shared = File(repo.shotTakesDir(source.id).apply { mkdirs() }, "take_1.mp4").apply { writeText("shared") }
        val own = File(repo.shotTakesDir(target.id).apply { mkdirs() }, "take_2.mp4").apply { writeText("own") }
        dao.upsertShots(listOf(source.copy(localVideoPath = shared.path).toEntity(), target.toEntity()))
        repo.episodeSnapshotStore.saveSnapshot(project.id, kept.id, "共享", listOf(target.copy(localVideoPath = shared.path)))
        assertEquals(1, repo.batchDeleteEpisodes(project.id, listOf(removed.id)).getOrThrow())
        assertEquals("shared", shared.readText())
        assertEquals("own", own.readText())
        assertEquals(1, dao.getEpisode(kept.id)?.episodeNumber)
    }

    @Test
    fun duplicateShot_updateProjectMetadata_batchDeleteEpisodes_andStoryMemory() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("旧片名", DramaGenre.ANCIENT_MYSTERY, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)

        val updatedMeta = repo.updateProjectMetadata(
            projectId = project.id,
            title = "新片名·精装版",
            genre = DramaGenre.CYBER_SCI_FI,
            aspectRatio = VideoAspectRatio.CINEMA_21_9.ratio
        ).getOrThrow()
        assertEquals("新片名·精装版", updatedMeta.title)
        assertEquals(DramaGenre.CYBER_SCI_FI, updatedMeta.genre)
        assertEquals("21:9", updatedMeta.aspectRatio)

        val ep1 = Episode("ep_1", project.id, 1, "第一章", "梗概1")
        val ep2 = Episode("ep_2", project.id, 2, "第二章", "梗概2")
        val ep3 = Episode("ep_3", project.id, 3, "第三章", "梗概3")
        db.dramaDao().upsertEpisodes(listOf(ep1, ep2, ep3).map { it.toEntity() })

        val s1 = StoryboardShot("shot_1", ep1.id, project.id, 1, visualPrompt = "雨夜特写", dialogue = "走吧", status = ShotStatus.COMPLETED, localVideoPath = "/tmp/fake.mp4")
        val s2 = StoryboardShot("shot_2", ep1.id, project.id, 2, visualPrompt = "全景推进", dialogue = "快跑")
        db.dramaDao().upsertShots(listOf(s1, s2).map { it.toEntity() })

        val cloned = repo.duplicateStoryboardShot(s1.id).getOrThrow()
        assertNotEquals(s1.id, cloned.id)
        assertEquals(2, cloned.shotIndex)
        assertEquals(ShotStatus.DRAFT, cloned.status)
        assertEquals("", cloned.localVideoPath)
        assertEquals("雨夜特写", cloned.visualPrompt)
        val reordered = db.dramaDao().getEpisodeShots(ep1.id).sortedBy { it.shotIndex }
        assertEquals(listOf(1, 2, 3), reordered.map { it.shotIndex })

        val memEp = repo.updateEpisodeStoryMemory(ep3.id, "主角掌握了星舰核心密钥").getOrThrow()
        assertEquals("主角掌握了星舰核心密钥", memEp.storyMemorySummary)

        val deletedCount = repo.batchDeleteEpisodes(project.id, listOf(ep1.id, ep2.id)).getOrThrow()
        assertEquals(2, deletedCount)
        val remaining = db.dramaDao().getProjectEpisodes(project.id).sortedBy { it.episodeNumber }
        assertEquals(1, remaining.size)
        assertEquals(ep3.id, remaining.first().id)
        assertEquals(1, remaining.first().episodeNumber)
    }

    @Test
    fun interruptedCharacterRewriteUsesCommittedOwnerAndPreservesUnrelatedVariants() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("换装", DramaGenre.GOD_OF_WAR, "简介", "写实", VideoProviderType.LOCAL_DEMO.id)
        val source = CharacterAsset("alias", project.id, "别名", "主角", "短发", "黑衣")
        val target = source.copy(id = "lead")
        repo.dao.upsertCharacters(listOf(source.toEntity(), target.toEntity()))
        val store = CharacterVariantStore(repo.sidecarRootDir)
        val variant = CharacterVisualVariant("costume", project.id, source.id, label = "冬衣")
        store.upsertVariant(variant)
        store.stageCharacterRewrite(project.id, source.id, target.id)
        val unrelated = variant.copy(id = "other", characterId = target.id, label = "夏衣")
        assertTrue(runCatching { store.deleteVariant(project.id, variant.id) }.isFailure)
        assertTrue(runCatching { store.upsertVariant(variant.copy(id = "new")) }.isFailure)
        store.upsertVariant(unrelated)
        val corruptJournal = File(store.getStoreDir(), "variants_unrelated.json.pending").apply { writeText("{") }
        repo.recoverCharacterRewrites()
        assertEquals("{", corruptJournal.readText())
        corruptJournal.delete()
        assertEquals(setOf(variant, unrelated), store.listVariants(project.id).toSet())

        val otherFile = CharacterVariantStore(repo.primarySidecarStoreDir()).storeFileFor(project.id)
        otherFile.parentFile!!.mkdirs()
        otherFile.writeText("{")
        try {
            val otherStore = CharacterVariantStore(repo.primarySidecarStoreDir())
            assertTrue(runCatching { otherStore.upsertVariant(variant) }.isFailure)
            assertTrue(runCatching { otherStore.deleteVariant(project.id, variant.id) }.isFailure)
            assertTrue(repo.mergeCharacters(project.id, source.id, target.id).isFailure)
            assertEquals(source, repo.dao.getCharacter(source.id)?.toDomain())
            assertEquals(setOf(variant, unrelated), store.listVariants(project.id).toSet())
            assertEquals("{", otherFile.readText())
        } finally {
            otherFile.delete()
        }

        store.stageCharacterRewrite(project.id, source.id, target.id)
        repo.dao.deleteCharacter(source.id)
        repeat(2) { repo.recoverCharacterRewrites() }
        assertEquals(setOf(variant.copy(characterId = target.id), unrelated), store.listVariants(project.id).toSet())
        repo.deleteCharacter(target.id)
        assertTrue(store.listVariants(project.id).isEmpty())
    }

    @Test
    fun removingAssetsProtectsSharedFilesAndRestoringSnapshotDropsDeletedBindings() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("共享角色", DramaGenre.GOD_OF_WAR, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode("ep_bindings", project.id, 1, "第一章", "梗概")
        repo.dao.upsertEpisode(ep.toEntity())
        val shared = File(repo.keyframesDir.apply { mkdirs() }, "shared.png").apply { writeText("portrait") }
        val source = CharacterAsset("alias", project.id, "别名", "主角", "短发", "黑衣", referenceImageUrl = shared.path)
        val target = source.copy(id = "lead", referenceImageUrl = "")
        val other = source.copy(id = "other")
        repo.dao.upsertCharacters(listOf(source, target, other).map { it.toEntity() })
        val scene = SceneAsset("scene", project.id, "客厅", "白天", localImagePath = shared.path)
        repo.saveScene(scene)
        val shot = StoryboardShot("shot_binding", ep.id, project.id, 1, visualPrompt = "同框", dialogue = "",
            characterIds = listOf(source.id, other.id), sceneId = scene.id)
        repo.dao.upsertShot(shot.copy(characterIds = listOf(source.id), sceneId = "").toEntity())
        val snapshot = repo.episodeSnapshotStore.saveSnapshot(project.id, ep.id, "原稿", listOf(shot))
        val merged = repo.mergeCharacters(project.id, source.id, target.id).getOrThrow()
        assertEquals(shared.path, merged.referenceImageUrl)
        assertEquals(0, repo.cleanupUnusedProjectAssets(project.id).getOrThrow())
        repo.deleteCharacter(target.id)
        repo.deleteScene(scene.id)
        assertTrue(repo.dao.getShot(shot.id)!!.toDomain().characterIds.isEmpty())
        val restored = repo.restoreEpisodeSnapshot(ep.id, snapshot.id).getOrThrow().single()
        assertEquals(listOf(other.id), restored.characterIds)
        assertEquals("", restored.sceneId)
        assertEquals("portrait", shared.readText())
    }

    @Test
    fun deriveSceneVariant_characterIndex_andUnusedAssetsCleanup() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("资产测试", DramaGenre.GOD_OF_WAR, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val cUsed = CharacterAsset("char_used", project.id, "林渊", "男主", "黑发剑眉", "黑衣")
        val cUnused = CharacterAsset("char_unused", project.id, "路人甲", "龙套", "普通", "灰衣")
        db.dramaDao().upsertCharacters(listOf(cUsed, cUnused).map { it.toEntity() })

        val scBase = SceneAsset("scene_base", project.id, "天穹大厦天台", "高楼天台停机坪与玻璃幕墙", "晴日自然光")
        val scUnused = SceneAsset("scene_unused", project.id, "废弃仓库", "空旷铁皮屋", "暗调")
        db.dramaDao().upsertScene(scBase.toEntity())
        db.dramaDao().upsertScene(scUnused.toEntity())

        val variant = repo.deriveSceneVariant(project.id, scBase.id, "雨夜").getOrThrow()
        assertTrue(variant.name.contains("雨夜"))
        assertTrue(variant.environmentPrompt.contains("高楼天台停机坪"))
        assertTrue(variant.lightingStyle.contains("雨夜"))

        val ep1 = Episode("ep_idx_1", project.id, 1, "第一章", "梗概")
        val ep2 = Episode("ep_idx_2", project.id, 2, "第二章", "梗概")
        db.dramaDao().upsertEpisodes(listOf(ep1, ep2).map { it.toEntity() })
        db.dramaDao().upsertShots(
            listOf(
                StoryboardShot("sh_a", ep1.id, project.id, 1, characterIds = listOf(cUsed.id), sceneId = scBase.id, visualPrompt = "A", dialogue = "a"),
                StoryboardShot("sh_b", ep2.id, project.id, 1, characterIds = listOf(cUsed.id), sceneId = variant.id, visualPrompt = "B", dialogue = "b")
            ).map { it.toEntity() }
        )

        val index = repo.buildCharacterAppearanceIndex(project.id)
        assertEquals(listOf(1, 2) to 2, index[cUsed.id])
        assertNull(index[cUnused.id])

        val unused = repo.findUnusedProjectAssets(project.id)
        assertEquals(listOf(cUnused.id), unused.unusedCharacterIds)
        assertEquals(listOf(scUnused.id), unused.unusedSceneIds)

        val cleanedCount = repo.cleanupUnusedProjectAssets(project.id).getOrThrow()
        assertEquals(2, cleanedCount)
        assertEquals(1, db.dramaDao().getCharacters(project.id).size)
        assertEquals(2, db.dramaDao().getScenes(project.id).size)
    }

    @Test
    fun shotTakeHistory_bindLocalVideo_andRestoreTake() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("Take测试", DramaGenre.GOD_OF_WAR, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode("ep_take", project.id, 1, "第一章", "梗概")
        db.dramaDao().upsertEpisode(ep.toEntity())
        val shot = StoryboardShot("shot_take_1", ep.id, project.id, 1, visualPrompt = "镜头1", dialogue = "台词1")
        db.dramaDao().upsertShot(shot.toEntity())

        val v1 = File(testRootDir, "v1.mp4").apply { writeBytes("VIDEO_V1_DATA".toByteArray()) }
        val v2 = File(testRootDir, "v2.mp4").apply { writeBytes("VIDEO_V2_DATA".toByteArray()) }

        val bound1 = repo.bindLocalShotVideo(shot.id, v1).getOrThrow()
        assertEquals(ShotStatus.COMPLETED, bound1.status)
        assertTrue(File(bound1.localVideoPath).exists())

        val bound2 = repo.bindLocalShotVideo(shot.id, v2).getOrThrow()
        assertEquals("VIDEO_V2_DATA", File(bound2.localVideoPath).readText())

        val takes = repo.listShotTakes(shot.id)
        assertEquals(1, takes.size)
        assertEquals("VIDEO_V1_DATA", File(takes.first().filePath).readText())

        val restored = repo.restoreShotTake(shot.id, takes.first().filePath).getOrThrow()
        assertEquals(ShotStatus.COMPLETED, restored.status)
        assertEquals("VIDEO_V1_DATA", File(restored.localVideoPath).readText())
        assertEquals(2, repo.listShotTakes(shot.id).size)
    }

    @Test
    fun glossaryNegativePrompt_promptPreview_novelFidelity_andAudioVideoSyncCalibration() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("忠实度测试", DramaGenre.ANCIENT_MYSTERY, "古装探案", "写实古装", VideoProviderType.LOCAL_DEMO.id)
        val c1 = CharacterAsset("c_lin", project.id, "林渊", "男主", "玄衣佩剑", "青衫")
        val c2 = CharacterAsset("c_su", project.id, "苏晚", "女主", "白衣温婉", "素裙")
        db.dramaDao().upsertCharacters(listOf(c1, c2).map { it.toEntity() })

        val ep = Episode(
            id = "ep_fid",
            projectId = project.id,
            episodeNumber = 1,
            title = "长夜破局",
            synopsis = "林渊与苏晚在古宅对峙",
            sourceNovelText = "林渊冷冷看着苏晚说道：「真相只有一个，你逃不掉的。」苏晚反驳道：「你太天真了。」"
        )
        db.dramaDao().upsertEpisode(ep.toEntity())

        val wav1 = writeValidWavFile(File(testRootDir, "sync_1.wav"), durationMs = 7200L)
        val shot = StoryboardShot(
            id = "shot_fid_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(c1.id),
            visualPrompt = "古宅大堂对峙",
            dialogue = "真相只有一个，你逃不掉的。",
            durationSeconds = 4,
            localAudioPath = wav1.absolutePath,
            audioDurationMs = 7200L
        )
        db.dramaDao().upsertShot(shot.toEntity())

        repo.saveProjectGlossary(
            project.id,
            ProjectGlossaryConfig(
                pronunciationMap = mapOf("单于" to "chan2 yu2", "重明" to "chong2 ming2"),
                customNegativePrompt = "现代汽车, 穿帮麦克风"
            )
        )
        val loadedGlossary = repo.getProjectGlossary(project.id)
        assertEquals("chan2 yu2", loadedGlossary.pronunciationMap["单于"])
        assertEquals("现代汽车, 穿帮麦克风", loadedGlossary.customNegativePrompt)

        val preview = repo.previewCompiledShotPrompt(project.id, shot.id).getOrThrow()
        assertTrue(preview.positivePrompt.contains("古宅大堂对峙"))
        assertTrue(preview.negativePrompt.contains("现代汽车"))
        assertTrue(preview.estimatedTokens > 10)

        val fidelity = repo.analyzeEpisodeNovelFidelity(ep.id).getOrThrow()
        assertEquals(1, fidelity.shotCount)
        assertTrue(fidelity.dialogueCoveragePercent >= 40)
        assertTrue(fidelity.missingCharacterNames.contains("苏晚"))

        val syncIssues = repo.inspectAudioVideoDurationSync(ep.id)
        assertEquals(1, syncIssues.size)
        assertEquals(4, syncIssues.first().videoDurationSec)
        assertTrue(syncIssues.first().deltaSec > 2.5)

        val calibratedCount = repo.calibrateShotDurationsToAudio(ep.id).getOrThrow()
        assertEquals(1, calibratedCount)
        assertEquals(8, db.dramaDao().getShot(shot.id)!!.durationSeconds)
        assertTrue(repo.inspectAudioVideoDurationSync(ep.id).size <= 1)
    }

    @Test
    fun exportAudiobook_webVtt_srtReimport_htmlStoryboard_publishKit_andResumeState() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("暗夜行者", DramaGenre.CYBER_SCI_FI, "赛博都市潜行反击", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode("ep_out", project.id, 1, "霓虹雨夜", "潜入行动开始", hookEnding = "下一秒警报骤响")
        db.dramaDao().upsertEpisode(ep.toEntity())

        val kf = File(testRootDir, "kf1.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)) }
        val wav1 = writeValidWavFile(File(testRootDir, "ab_1.wav"), 1500L)
        val wav2 = writeValidWavFile(File(testRootDir, "ab_2.wav"), 1500L)
        val s1 = StoryboardShot("sh_out_1", ep.id, project.id, 1, visualPrompt = "雨夜街角", narration = "雨越下越大", dialogue = "行动开始", durationSeconds = 4, keyframeLocalPath = kf.absolutePath, localAudioPath = wav1.absolutePath, audioDurationMs = 1500L)
        val s2 = StoryboardShot("sh_out_2", ep.id, project.id, 2, visualPrompt = "潜入大厅", dialogue = "别出声", durationSeconds = 5, localAudioPath = wav2.absolutePath, audioDurationMs = 1500L)
        db.dramaDao().upsertShots(listOf(s1, s2).map { it.toEntity() })

        val (abWav, abLrc) = repo.exportEpisodeAudiobook(ep.id).getOrThrow()
        assertTrue(abWav.exists() && abWav.length() > 44L)
        assertTrue(abLrc.exists() && abLrc.readText().isNotBlank())

        val vttFile = repo.exportEpisodeWebVtt(ep.id).getOrThrow()
        assertTrue(vttFile.exists() && vttFile.readText().startsWith("WEBVTT"))

        val htmlFile = repo.exportStoryboardHtml(ep.id).getOrThrow()
        val htmlContent = htmlFile.readText()
        assertTrue(htmlContent.contains("@media print"))
        assertTrue(htmlContent.contains("data:image/png;base64,"))
        assertTrue(htmlContent.contains("雨夜街角"))

        val editedSrt = """
            1
            00:00:00,000 --> 00:00:04,000
            【旁白】暴雨倾盆而下
            全员就位！

            2
            00:00:04,000 --> 00:00:09,000
            保持绝对静默！
        """.trimIndent()
        val importedCount = repo.importEditedSrtToEpisode(ep.id, editedSrt).getOrThrow()
        assertEquals(2, importedCount)
        assertEquals("暴雨倾盆而下", db.dramaDao().getShot(s1.id)!!.narration)
        assertEquals("全员就位！", db.dramaDao().getShot(s1.id)!!.dialogue)
        assertEquals("保持绝对静默！", db.dramaDao().getShot(s2.id)!!.dialogue)

        val multiZip = repo.exportMultiChapterJianyingDraft(project.id, listOf(ep.id)).getOrThrow()
        assertTrue(multiZip.exists() && multiZip.length() > 0L)

        val customCover = repo.generateCustomLongFilmCover(project.id, "暗夜行者·典藏版", "全集连播高燃剪辑", "4K 精制").getOrThrow()
        assertTrue(customCover.exists() && customCover.length() > 0L)

        repo.saveLastActiveEpisodeId(project.id, ep.id)
        assertEquals(ep.id, repo.getLastActiveEpisodeId(project.id))

        val publishKit = repo.buildPublishMetadataKit(project.id).getOrThrow()
        assertTrue(publishKit.contains("备选爆款标题"))
        assertTrue(publishKit.contains("00:00"))
        assertTrue(publishKit.contains("AI 创作声明"))

        assertTrue(repo.checkAvailableDiskSpaceBytes() >= 0L)
    }

    @Test
    fun connectivityProbes_logStats_profilePreset_concurrency_andConfigJsonRoundTrip() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
        server.start()
        try {
            val repo = buildRepository()

            val videoProbe = repo.probeVideoConnectivity().getOrThrow()
            assertTrue(videoProbe.contains("本地演练"))

            repo.saveLipSyncConfig(LipSyncModelConfig(providerType = LipSyncProviderType.DISABLED))
            val disabledLipProbe = repo.probeLipSyncConnectivity().getOrThrow()
            assertTrue(disabledLipProbe.contains("关闭"))

            repo.saveLipSyncConfig(
                LipSyncModelConfig(
                    providerType = LipSyncProviderType.MUSETALK_COMPAT,
                    baseUrl = server.url("/health").toString(),
                    apiKey = ""
                )
            )
            val liveLipProbe = repo.probeLipSyncConnectivity().getOrThrow()
            assertTrue(liveLipProbe.contains("连通正常"))

            db.dramaDao().insertTaskLog(
                TaskLogEntry("l1", System.currentTimeMillis(), "Seedance", "s1", "SUBMIT", 200, true, "OK 200ms").toEntity()
            )
            db.dramaDao().insertTaskLog(
                TaskLogEntry("l2", System.currentTimeMillis(), "Seedance", "s2", "SUBMIT", 500, false, "Timeout 400ms").toEntity()
            )
            val stats = repo.summarizeModelCallLogs()
            assertEquals(2, stats.totalCalls)
            assertEquals(1, stats.successCount)
            assertEquals(1, stats.failureCount)
            assertEquals(50, stats.successRatePercent)
            assertEquals(300L, stats.avgDurationMs)
            assertEquals(2, stats.byCategory["SUBMIT"])

            val draftMsg = repo.applyProductionProfilePreset(ProductionProfilePreset.DRAFT_LOW_COST).getOrThrow()
            assertTrue(draftMsg.contains("720p"))
            assertEquals(1, repo.getMaxVideoConcurrency())

            val cinemaMsg = repo.applyProductionProfilePreset(ProductionProfilePreset.CINEMA_PRODUCTION).getOrThrow()
            assertTrue(cinemaMsg.contains("1080p"))
            assertEquals(3, repo.getMaxVideoConcurrency())

            repo.setMaxVideoConcurrency(2)
            assertEquals(2, repo.getMaxVideoConcurrency())
            repo.setMaxVideoConcurrency(99)
            assertEquals(3, repo.getMaxVideoConcurrency())

            val exportedJson = repo.exportSanitizedEngineConfigJson(includeSecrets = false)
            assertTrue(exportedJson.contains("schemaVersion"))
            val importedItems = repo.importEngineConfigJson(exportedJson).getOrThrow()
            assertTrue(importedItems > 0)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun episodeExportsShareBookendsShotStartsAndLoopBounds() = runTest {
        val repo = buildRepository()
        val ep = insertExportTimelineFixture(repo)

        val srt = repo.exportEpisodeSrt(ep.id).getOrThrow().readText()
        assertEquals(
            listOf(Triple(1_250L, 6_750L, "保持无线电静默。"), Triple(6_750L, 8_750L, "安全抵达。")),
            SrtSubtitleExporter.parseSrtEntries(srt).map { Triple(it.startMs, it.endMs, it.text) }
        )

        val ass = repo.exportEpisodeAssSubtitles(ep.projectId, ep.id, File(testRootDir, "timeline.ass"))
        assertEquals(
            listOf(
                Triple("0:00:01.25", "0:00:06.75", "保持无线电静默。"),
                Triple("0:00:06.75", "0:00:08.75", "安全抵达。")
            ),
            ass.readLines()
                .filter { it.startsWith("Dialogue: ") }
                .map { it.split(',', limit = 10) }
                .filter { it[3] == "Dialogue" }
                .map { Triple(it[1], it[2], it[9]) }
        )

        val jianyingDir = File(repo.exportJianyingDraft(ep.id).getOrThrow())
        assertJianyingTimeline(File(jianyingDir, "draft_content.json").readText())
        ZipFile(repo.exportJianyingDraftZip(ep.id).getOrThrow()).use { zip ->
            assertJianyingTimeline(zip.readTimelineEntry("draft_content.json"))
            assertEquals(4, zip.entries().asSequence().count { it.name.endsWith(".mp4") })
        }

        val fcp = repo.exportEpisodeFcpXmlBundle(ep.projectId, ep.id, File(testRootDir, "timeline.fcpxml"))
        assertEquals(2, fcp.shotCount)
        assertEquals(0, fcp.missingMediaCount)
        assertFcpTimeline(fcp.xmlFile.readText())
        ZipFile(repo.exportEpisodeFcpXmlZip(ep.id).getOrThrow()).use { zip ->
            assertFcpTimeline(zip.readTimelineEntry(".fcpxml"))
            assertEquals(4, zip.entries().asSequence().count { it.name.endsWith(".mp4") })
        }
    }

    @Test
    fun batchArchiveRequiresExactSelectionAndNeverReturnsPartialZip() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("归档", DramaGenre.CYBER_SCI_FI, "故事", "写实", VideoProviderType.LOCAL_DEMO.id)
        val first = Episode("ready", project.id, 1, "已合成", "故事",
            exportedVideoPath = localTimelineVideo("first", 2000L).absolutePath)
        val second = Episode("pending", project.id, 2, "待合成", "故事")
        repo.dao.upsertEpisodes(listOf(first.toEntity(), second.toEntity()))
        val out = File(testRootDir, "batch")
        val partial = repo.batchArchiveAssembledEpisodes(project.id, listOf(first.id, second.id, "deleted"), out).getOrThrow()
        assertEquals(listOf(first.id), partial.succeededEpisodes.map { it.episodeId })
        assertTrue(second.id in partial.failedEpisodes)
        assertEquals(listOf("deleted"), partial.missingEpisodeIds)
        assertTrue(partial.archiveZipPath.isBlank())
        assertTrue(out.listFiles().orEmpty().none { it.extension == "zip" })
        assertTrue(repo.batchArchiveAssembledEpisodes(project.id, emptyList(), out).isFailure)
        assertTrue(repo.batchArchiveAssembledEpisodes(project.id, listOf("deleted"), out).isFailure)
        repo.dao.upsertEpisode(second.copy(exportedVideoPath = localTimelineVideo("second", 2000L).absolutePath).toEntity())
        val full = repo.batchArchiveAssembledEpisodes(project.id, listOf(first.id, second.id), out).getOrThrow()
        ZipFile(full.archiveZipPath).use { zip ->
            assertEquals(2, zip.size())
            assertEquals(setOf("first", "second"), zip.entries().asSequence().map {
                zip.getInputStream(it).bufferedReader().use { reader -> reader.readText() }
            }.toSet())
        }
    }

    @Test
    fun coversAreScopedToStableEpisodeAndAspect() {
        val root = File(testRootDir, "covers").apply { mkdirs() }
        for (ep in listOf("ep1", "ep10", "ep2")) {
            episodeCoverFile(root, "project", ep, "9:16").writeText(ep)
        }
        assertEquals("ep1", episodeCoverFile(root, "project", "ep1", "9:16").readText())
        assertFalse(episodeCoverFile(root, "project", "ep1", "16:9").exists())
        assertFalse(episodeCoverFile(root, "other", "ep1", "9:16").exists())
    }

    @Test
    fun draftsKeepAllShotsAndFilmSubtitlesSurviveMissingMiddleSource() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("全镜", DramaGenre.CYBER_SCI_FI, "故事", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode("all_shots", project.id, 1, "全镜", "故事")
        val dao = db.dramaDao()
        dao.upsertEpisode(ep.toEntity())
        val shots = (1..3).map { index ->
            StoryboardShot("scope_$index", ep.id, project.id, index, visualPrompt = "画面", dialogue = "对白$index",
                status = ShotStatus.COMPLETED, localVideoPath = localTimelineVideo("scope_$index", 2000L).absolutePath)
        }
        for (count in listOf(0, 1, 3)) {
            dao.upsertShots(shots.mapIndexed { i, shot -> (if (i < count) shot else shot.copy(localVideoPath = "")).toEntity() })
            val file = repo.exportEpisodeSrt(ep.id).getOrThrow()
            assertEquals("drafts", file.parentFile!!.name)
            assertEquals(shots.map { it.dialogue }, SrtSubtitleExporter.parseSrtEntries(file.readText()).map { it.text })
        }
        val film = localTimelineVideo("scope_film", 6000L)
        dao.upsertEpisode(ep.copy(exportedVideoPath = film.absolutePath, exportedAt = System.currentTimeMillis()).toEntity())
        val silent = shots.map { it.copy(dialogue = "", narration = "", localVideoPath = "") }
        val silentMerge = repo.buildEpisodeTimeline(ep.id, silent, merging = true)
        assertFalse(silentMerge.isDraft)
        assertTrue(silentMerge.entries.isEmpty())
        val legacy = repo.exportEpisodeSrt(ep.id).getOrThrow().readText()
        val time = repo.persistFilmTimeline(ep.id, film, shots, ProjectGlossaryConfig(), emptyMap())
        dao.upsertEpisode(ep.copy(exportedVideoPath = film.absolutePath, exportedAt = time).toEntity())
        val original = repo.exportEpisodeSrt(ep.id).getOrThrow().readText()
        assertEquals(legacy, original)
        val zip = repo.exportPortableProjectArchive(project.id, File(testRootDir, "scope.zip")).getOrThrow()
        val imported = repo.importPortableProjectArchive(zip).getOrThrow()
        val importedEp = dao.getProjectEpisodes(imported.id).single()
        val importedShot = dao.getEpisodeShots(importedEp.id)[1]
        assertTrue(File(importedShot.localVideoPath).delete())
        assertEquals(original, repo.exportEpisodeSrt(importedEp.id).getOrThrow().readText())
        assertTrue(File(shots[1].localVideoPath).delete())
        assertEquals(original, repo.exportEpisodeSrt(ep.id).getOrThrow().readText())
        assertTrue(repo.exportEpisodeFcpXmlZip(ep.id).exceptionOrNull()?.message.orEmpty().contains("2"))
        dao.upsertEpisode(ep.copy(exportedVideoPath = film.absolutePath, exportedAt = time - 1L).toEntity())
        assertTrue(repo.exportEpisodeSrt(ep.id).isFailure)
        dao.upsertEpisode(ep.copy(exportedVideoPath = film.absolutePath, exportedAt = time).toEntity())
        film.appendText("changed")
        assertTrue(repo.exportEpisodeSrt(ep.id).isFailure)
    }

    private suspend fun insertExportTimelineFixture(repo: DramaRepository): Episode {
        val project = repo.createProject("电台行动", DramaGenre.CYBER_SCI_FI, "夜间撤离", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode("ep_media_timeline", project.id, 1, "夜间撤离", "两人从西侧楼梯撤离")
        db.dramaDao().upsertEpisode(ep.toEntity())
        val intro = localTimelineVideo("intro", 1_250L)
        val outro = localTimelineVideo("outro", 750L)
        val loop = localTimelineVideo("loop", 3_500L)
        val finalClip = localTimelineVideo("final", 2_250L)
        val voice = writeValidWavFile(File(testRootDir, "voice.wav"), 5_000L)
        repo.saveProjectGlossary(project.id, ProjectGlossaryConfig(
            introVideoPath = intro.absolutePath,
            outroVideoPath = outro.absolutePath
        ))

        db.dramaDao().upsertShots(listOf(
            StoryboardShot(
                "timeline_loop", ep.id, project.id, 1, visualPrompt = "队员按住耳麦", dialogue = "保持无线电静默。",
                status = ShotStatus.COMPLETED, durationSeconds = 4, localVideoPath = loop.absolutePath,
                trimStartMs = 500L, trimEndMs = 3_200L,
                localAudioPath = voice.absolutePath, audioDurationMs = 5_000L, audioOffsetMs = 250L
            ),
            StoryboardShot(
                "timeline_final", ep.id, project.id, 3, visualPrompt = "队员抵达出口", dialogue = "安全抵达。",
                status = ShotStatus.COMPLETED, durationSeconds = 6, localVideoPath = finalClip.absolutePath,
                trimStartMs = 250L, trimEndMs = 9_000L
            )
        ).map { it.toEntity() })
        return ep
    }

    private fun localTimelineVideo(name: String, durationMs: Long): File {
        // Robolectric supplies the container duration while the exporters copy the local payload.
        val file = File(testRootDir, "$name.mp4").apply { writeText(name) }
        ShadowMediaMetadataRetriever.addMetadata(
            file.absolutePath, MediaMetadataRetriever.METADATA_KEY_DURATION, durationMs.toString()
        )
        return file
    }

    private fun assertJianyingTimeline(content: String) {
        val draft = Json.parseToJsonElement(content).jsonObject
        assertEquals(9_500_000L, draft.getValue("duration").jsonPrimitive.long)
        val videoMaterials = draft.getValue("materials").jsonObject.getValue("videos").jsonArray
            .map { it.jsonObject }
            .associate { it.getValue("id").jsonPrimitive.content to it.getValue("duration").jsonPrimitive.long }
        assertEquals(mapOf(
            "boundary_vid_intro" to 1_250_000L,
            "vid_timeline_loop" to 3_500_000L,
            "vid_timeline_final" to 2_250_000L,
            "boundary_vid_outro" to 750_000L
        ), videoMaterials)

        val tracks = draft.getValue("tracks").jsonArray.map { it.jsonObject }
        val segments = tracks.single { it.getValue("type").jsonPrimitive.content == "video" }
            .getValue("segments").jsonArray.map { it.jsonObject }
        assertEquals(
            listOf("boundary_vid_intro", "vid_timeline_loop", "vid_timeline_loop", "vid_timeline_loop", "vid_timeline_final", "boundary_vid_outro"),
            segments.map { it.getValue("material_id").jsonPrimitive.content }
        )
        // The 5,250 ms of delayed voiceover plus 250 ms of tail padding yields a 5,500 ms shot.
        // Two full 2,700 ms loops would leave only 100 ms, so the last two clips use 2,600 and 200 ms.
        assertEquals(listOf(
            Triple(0L, 0L, 1_250_000L),
            Triple(1_250_000L, 500_000L, 2_700_000L),
            Triple(3_950_000L, 500_000L, 2_600_000L),
            Triple(6_550_000L, 500_000L, 200_000L),
            Triple(6_750_000L, 250_000L, 2_000_000L),
            Triple(8_750_000L, 0L, 750_000L)
        ), segments.map { segment ->
            val target = segment.getValue("target_timerange").jsonObject
            val source = segment.getValue("source_timerange").jsonObject
            val duration = target.getValue("duration").jsonPrimitive.long
            assertEquals(duration, source.getValue("duration").jsonPrimitive.long)
            Triple(target.getValue("start").jsonPrimitive.long, source.getValue("start").jsonPrimitive.long, duration)
        })

        val subtitles = tracks.single { it.getValue("type").jsonPrimitive.content == "text" }
            .getValue("segments").jsonArray.map { it.jsonObject }
        assertEquals(listOf(
            Triple("txt_timeline_loop", 1_250_000L, 5_500_000L),
            Triple("txt_timeline_final", 6_750_000L, 2_000_000L)
        ), subtitles.map { segment ->
            val target = segment.getValue("target_timerange").jsonObject
            Triple(
                segment.getValue("material_id").jsonPrimitive.content,
                target.getValue("start").jsonPrimitive.long,
                target.getValue("duration").jsonPrimitive.long
            )
        })
    }

    private fun assertFcpTimeline(content: String) {
        val document = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }.newDocumentBuilder().parse(content.byteInputStream())
        val sequence = document.getElementsByTagName("sequence").item(0) as Element
        assertEquals("1/24s", (document.getElementsByTagName("format").item(0) as Element).getAttribute("frameDuration"))
        assertEquals(228L, readFcpFrames(sequence.getAttribute("duration")))
        val assets = document.getElementsByTagName("asset")
        val videoAssets = (0 until assets.length).map { assets.item(it) as Element }
            .filter { it.getAttribute("hasVideo") == "1" }
            .associateBy { it.getAttribute("id") }
        assertEquals(setOf("intro.mp4", "loop.mp4", "final.mp4", "outro.mp4"),
            videoAssets.values.map { it.getAttribute("name") }.toSet())
        val spine = sequence.getElementsByTagName("spine").item(0).childNodes
        val clips = (0 until spine.length).map { spine.item(it) }.filterIsInstance<Element>()
        assertTrue(clips.all { it.tagName == "asset-clip" })
        assertEquals(
            listOf("intro.mp4", "loop.mp4", "loop.mp4", "loop.mp4", "final.mp4", "outro.mp4"),
            clips.map { videoAssets.getValue(it.getAttribute("ref")).getAttribute("name") }
        )
        // FCPXML represents these source and target times in whole 24 fps frames.
        assertEquals(listOf(
            Triple(0L, 0L, 30L), Triple(30L, 12L, 65L), Triple(95L, 12L, 62L),
            Triple(157L, 12L, 5L), Triple(162L, 6L, 48L), Triple(210L, 0L, 18L)
        ), clips.map { clip ->
            val offset = readFcpFrames(clip.getAttribute("offset"))
            val start = readFcpFrames(clip.getAttribute("start"))
            val duration = readFcpFrames(clip.getAttribute("duration"))
            val asset = videoAssets.getValue(clip.getAttribute("ref"))
            assertTrue(start + duration <= readFcpFrames(asset.getAttribute("duration")))
            Triple(offset, start, duration)
        })
    }

    private fun readFcpFrames(time: String): Long {
        val parts = time.removeSuffix("s").split('/')
        return parts[0].toLong() * 24L / (parts.getOrNull(1)?.toLong() ?: 1L)
    }

    private fun ZipFile.readTimelineEntry(suffix: String): String {
        val entry = entries().asSequence().single { it.name.endsWith(suffix) }
        return getInputStream(entry).bufferedReader().use { it.readText() }
    }

    // ==================== R43：SRT 回导按时间线映射镜头 ====================

    @Test
    fun importEditedSrtMapsEntriesByTimelineInsteadOfEntryIndex() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("时间线回导", DramaGenre.CYBER_SCI_FI, "按时间线回写", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode("ep_tl", project.id, 1, "第一章", "时间线回导")
        db.dramaDao().upsertEpisode(ep.toEntity())

        val s1 = StoryboardShot("tl_1", ep.id, project.id, 1, visualPrompt = "镜头一", narration = "原旁白", dialogue = "原对白", durationSeconds = 4)
        val s2 = StoryboardShot("tl_2", ep.id, project.id, 2, visualPrompt = "镜头二", dialogue = "", durationSeconds = 5)
        val s3 = StoryboardShot("tl_3", ep.id, project.id, 3, visualPrompt = "镜头三", dialogue = "第三镜原对白", durationSeconds = 4)
        db.dramaDao().upsertShots(listOf(s1, s2, s3).map { it.toEntity() })

        // 镜头窗口：s1 [0,4000) s2 [4000,9000) s3 [9000,13000)
        val editedSrt = """
            1
            00:00:00,000 --> 00:00:02,000
            【旁白】旁白已改

            2
            00:00:02,000 --> 00:00:04,000
            对白已改

            3
            00:00:09,000 --> 00:00:13,000
            第三镜对白已改
        """.trimIndent()

        val importedCount = repo.importEditedSrtToEpisode(ep.id, editedSrt).getOrThrow()

        // 一镜多条字幕必须合并回同一镜头；无字幕的镜头不得被上一镜的条目污染
        assertEquals(2, importedCount)
        val shot1 = db.dramaDao().getShot(s1.id)!!
        assertEquals("旁白已改", shot1.narration)
        assertEquals("对白已改", shot1.dialogue)

        val shot2 = db.dramaDao().getShot(s2.id)!!
        assertEquals("", shot2.narration)
        assertEquals("", shot2.dialogue)

        val shot3 = db.dramaDao().getShot(s3.id)!!
        assertEquals("第三镜对白已改", shot3.dialogue)
    }

    @Test
    fun importEditedSrtRejectsEntriesOutsideTimeline() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("越界回导", DramaGenre.CYBER_SCI_FI, "越界条目", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode("ep_oor", project.id, 1, "第一章", "越界回导")
        db.dramaDao().upsertEpisode(ep.toEntity())

        val s1 = StoryboardShot("oor_1", ep.id, project.id, 1, visualPrompt = "镜头一", dialogue = "原对白", durationSeconds = 4)
        db.dramaDao().upsertShot(s1.toEntity())

        val editedSrt = """
            1
            00:00:00,000 --> 00:00:04,000
            正常对白

            2
            00:10:00,000 --> 00:10:05,000
            远超时间线的条目
        """.trimIndent()

        val result = repo.importEditedSrtToEpisode(ep.id, editedSrt)
        assertTrue(result.isFailure)
        // 整体拒绝：数据库保持原样
        assertEquals("原对白", db.dramaDao().getShot(s1.id)!!.dialogue)
    }

    @Test
    fun importEditedSrtRejectsCueCrossingCompletedShotBoundaryWithoutApplyingEarlierEdit() = runTest {
        val repo = buildRepository()
        val ep = insertExportTimelineFixture(repo)
        val originalShots = db.dramaDao().getEpisodeShots(ep.id)
        val editedSrt = """
            1
            00:00:01,250 --> 00:00:02,000
            第一镜的改动。

            2
            00:00:06,650 --> 00:00:06,850
            这句跨越两个镜头。
        """.trimIndent()

        assertTrue(repo.importEditedSrtToEpisode(ep.id, editedSrt).isFailure)
        assertEquals(originalShots, db.dramaDao().getEpisodeShots(ep.id))
    }

    @Test
    fun exportSrtThenReimportWithoutEditsKeepsNarrationAndDialogue() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("幂等回导", DramaGenre.CYBER_SCI_FI, "导出再回导", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode("ep_idem", project.id, 1, "第一章", "幂等回导")
        db.dramaDao().upsertEpisode(ep.toEntity())

        val speaker = CharacterAsset("idem_speaker", project.id, "林岚", "队长", "短发", "深色外套")
        db.dramaDao().upsertCharacter(speaker.toEntity())
        val s1 = StoryboardShot(
            "idem_1", ep.id, project.id, 1, visualPrompt = "镜头一", characterIds = listOf(speaker.id),
            narration = "【旁白】走廊灯灭了。\n只剩雨声……",
            dialogue = "「先别开大厅的灯！\n沿西侧楼梯撤离，别回头。」", durationSeconds = 8
        )
        val s2 = StoryboardShot("idem_2", ep.id, project.id, 2, visualPrompt = "无对白镜头", dialogue = "", durationSeconds = 5)
        val s3 = StoryboardShot("idem_3", ep.id, project.id, 3, visualPrompt = "镜头三", dialogue = "收到。", durationSeconds = 4)
        val originalShots = listOf(s1, s2, s3).map { it.toEntity() }
        db.dramaDao().upsertShots(originalShots)

        val srt = repo.exportEpisodeSrt(ep.id).getOrThrow().readText()
        val cues = SrtSubtitleExporter.parseSrtEntries(srt)
        assertTrue(cues.count { it.endMs <= 8_000L && it.text.startsWith("【林岚】") } >= 2)
        assertTrue(cues.any { it.text.startsWith("【旁白】") })
        assertEquals(13_000L, cues.last().startMs)
        assertEquals("收到。", cues.last().text)

        assertEquals(0, repo.importEditedSrtToEpisode(ep.id, srt).getOrThrow())
        assertEquals(originalShots, db.dramaDao().getEpisodeShots(ep.id))
        assertEquals(srt, repo.exportEpisodeSrt(ep.id).getOrThrow().readText())
    }

    // ==================== R02：跨章节分镜 ID 串号 ====================

    @Test
    fun markdownImportNeverReusesShotIdOwnedByAnotherEpisode() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("跨章导入", DramaGenre.CYBER_SCI_FI, "跨章串号", "写实", VideoProviderType.LOCAL_DEMO.id)
        val epA = Episode("ep_md_a", project.id, 1, "第一章", "章节A")
        val epB = Episode("ep_md_b", project.id, 2, "第二章", "章节B")
        db.dramaDao().upsertEpisodes(listOf(epA, epB).map { it.toEntity() })

        val shotA = StoryboardShot("shot_a1", epA.id, project.id, 1, visualPrompt = "A 的画面", dialogue = "A 的对白", durationSeconds = 5)
        val shotB = StoryboardShot("shot_b1", epB.id, project.id, 2, visualPrompt = "B 的画面", dialogue = "B 的对白", durationSeconds = 5)
        db.dramaDao().upsertShots(listOf(shotA, shotB).map { it.toEntity() })

        // Markdown 锚点引用了章节 A 的分镜 ID，且镜号在章节 B 中不存在
        val markdown = """
            <!-- ep:${epB.id} -->
            ## 第2章：第二章

            | 镜号 | 景别/运镜 | 角色 | 场景 | 情绪 | 画面描述 | 旁白 | 对白 | 时长 |
            | --- | --- | --- | --- | --- | --- | --- | --- | --- |
            | #3 <!-- shot:shot_a1 --> | 中景/推近 | - | - | 紧张 | 新画面 | - | 新对白 | 5s |
        """.trimIndent()

        repo.importStoryboardScriptMarkdown(project.id, epB.id, markdown).getOrThrow()

        // 章节 A 的分镜必须仍在章节 A
        val stillOwnedByA = db.dramaDao().getShot("shot_a1")
        assertNotNull(stillOwnedByA)
        assertEquals(epA.id, stillOwnedByA!!.episodeId)
        assertEquals("A 的对白", stillOwnedByA.dialogue)

        // 章节 B 不得出现 ID 为 shot_a1 的分镜
        val shotsB = db.dramaDao().getEpisodeShots(epB.id)
        assertTrue(shotsB.none { it.id == "shot_a1" })
        assertTrue(shotsB.any { it.visualPrompt == "新画面" && it.dialogue == "新对白" })
    }

    @Test
    fun restoreEpisodeSnapshotRejectsShotsOwnedByAnotherEpisode() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("快照冲突", DramaGenre.CYBER_SCI_FI, "快照串号", "写实", VideoProviderType.LOCAL_DEMO.id)
        val epA = Episode("ep_snap_a", project.id, 1, "第一章", "章节A")
        val epB = Episode("ep_snap_b", project.id, 2, "第二章", "章节B")
        db.dramaDao().upsertEpisodes(listOf(epA, epB).map { it.toEntity() })

        val shared = StoryboardShot("shot_shared", epA.id, project.id, 1, visualPrompt = "A 的画面", dialogue = "A 的对白", durationSeconds = 5)
        db.dramaDao().upsertShot(shared.toEntity())

        val snapshot = repo.saveEpisodeSnapshot(project.id, epA.id, "v1").getOrThrow()

        // 分镜 ID 被另一章节占用后，恢复快照必须整体拒绝
        db.dramaDao().deleteShotCascade("shot_shared")
        db.dramaDao().upsertShot(
            shared.copy(episodeId = epB.id, dialogue = "B 接管后的对白").toEntity()
        )
        val replacement = shared.copy(id = "shot_snapshot_target", dialogue = "恢复前的对白").toEntity()
        db.dramaDao().upsertShot(replacement)

        val result = repo.restoreEpisodeSnapshot(epA.id, snapshot.id)
        assertTrue(result.isFailure)

        val owner = db.dramaDao().getShot("shot_shared")
        assertNotNull(owner)
        assertEquals(epB.id, owner!!.episodeId)
        assertEquals("B 接管后的对白", owner.dialogue)
        assertEquals(listOf(replacement), db.dramaDao().getEpisodeShots(epA.id))
    }

    @Test
    fun creativeChangesInvalidateGenerationButKeepHistoricalTake() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("并发编辑", DramaGenre.CYBER_SCI_FI, "媒体写回", "写实", VideoProviderType.LOCAL_DEMO.id)
        val episode = Episode("ep_edit", project.id, 1, "第一章", "并发编辑")
        val dao = db.dramaDao()
        dao.upsertEpisode(episode.toEntity())
        val opened = StoryboardShot("edit_shot", episode.id, project.id, 1, visualPrompt = "旧画面", dialogue = "旧对白")
        dao.upsertShot(opened.toEntity())

        val videoFile = File(testRootDir, "editor_completion.mp4").apply {
            writeBytes(com.huangguo.drama.testutil.mp4HeaderFixture())
        }
        val take = ShotTake("edit_take", opened.id, project.id, VideoProviderType.WANX.id,
            localVideoPath = videoFile.absolutePath, isSelected = true)
        val completed = opened.copy(
            providerId = take.providerId,
            modelName = "wanx-fixture",
            remoteTaskId = "completed-task",
            status = ShotStatus.COMPLETED,
            progressPercent = 100,
            localVideoPath = videoFile.absolutePath,
            updatedAt = opened.updatedAt + 1L
        )
        dao.updateShotGeneration(completed.copy(status = ShotStatus.POLLING, progressPercent = 25).toEntity())
        val polling = checkNotNull(dao.getShot(opened.id)).toDomain()
        assertEquals(take.providerId, repo.saveShotEditableFields(polling.copy(providerId = VideoProviderType.LOCAL_DEMO.id))?.providerId)
        assertEquals(0, repo.batchUpdateShotsProvider(episode.id, listOf(opened.id), VideoProviderType.LOCAL_DEMO.id))
        assertEquals(completed.remoteTaskId, dao.getShot(opened.id)?.remoteTaskId)
        dao.updateShotGeneration(completed.toEntity(), take.toEntity())

        val edited = checkNotNull(repo.saveShotEditableFields(opened.copy(dialogue = "弹窗对白")))
        assertEquals("弹窗对白", edited.dialogue)
        assertEquals(ShotStatus.DRAFT, edited.status)
        assertEquals("", edited.remoteTaskId)
        assertEquals("", edited.localVideoPath)
        assertEquals(null, dao.updateShotGeneration(completed.toEntity(), take.toEntity()))
        assertEquals(edited, checkNotNull(dao.getShot(opened.id)).toDomain())
        val markdown = """
            | 镜号 | 景别/运镜 | 角色 | 场景 | 情绪 | 画面描述 | 旁白 | 对白 | 时长 |
            | --- | --- | --- | --- | --- | --- | --- | --- | --- |
            | #1 <!-- shot:${opened.id} --> | 中景/推近 | - | - | 紧张 | 新画面 | - | Markdown对白 | 5s |
        """.trimIndent()
        repo.importStoryboardScriptMarkdown(project.id, episode.id, markdown).getOrThrow()
        val imported = checkNotNull(dao.getShot(opened.id)).toDomain()
        assertEquals("Markdown对白", imported.dialogue)
        assertEquals(ShotStatus.DRAFT, imported.status)
        assertEquals("", imported.remoteTaskId)
        assertEquals("", imported.localVideoPath)
        assertEquals(listOf(take.toEntity()), dao.getShotTakes(opened.id))
        assertTrue(videoFile.isFile)
    }

    // ==================== R05：导入项目与原项目媒体互相隔离 ====================

    @Test
    fun importedBackupOwnsItsOwnMediaAndSurvivesProjectDeletion() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("备份隔离", DramaGenre.CYBER_SCI_FI, "媒体隔离", "写实", VideoProviderType.LOCAL_DEMO.id)
        val videoFile = File(testRootDir, "orig_video.mp4").apply { writeBytes(ByteArray(256) { 0x11 }) }
        val keyframeFile = File(testRootDir, "orig_keyframe.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)) }
        val audioFile = writeValidWavFile(File(testRootDir, "orig_audio.wav"), 1200L)
        val exportFile = File(testRootDir, "orig_episode.mp4").apply { videoFile.copyTo(this) }
        val ep = Episode("ep_bak", project.id, 1, "第一章", "备份隔离", exportedVideoPath = exportFile.absolutePath)
        val dao = db.dramaDao()
        dao.upsertEpisode(ep.toEntity())
        dao.upsertCharacter(CharacterAsset(
            "bak_character", project.id, "角色", "主角", "", "",
            referenceImageUrl = keyframeFile.absolutePath,
            voiceReferencePath = audioFile.absolutePath
        ).toEntity())
        dao.upsertScene(SceneAsset(
            "bak_scene", project.id, "场景", "", localImagePath = keyframeFile.absolutePath
        ).toEntity())

        val shot = StoryboardShot(
            "bak_shot",
            ep.id,
            project.id,
            1,
            visualPrompt = "备份镜头",
            dialogue = "备份对白",
            durationSeconds = 4,
            localVideoPath = videoFile.absolutePath,
            keyframeLocalPath = keyframeFile.absolutePath,
            localAudioPath = audioFile.absolutePath,
            audioDurationMs = 1200L
        )
        dao.upsertShot(shot.toEntity())
        dao.upsertShotTake(ShotTake(
            "bak_take", shot.id, project.id, VideoProviderType.LOCAL_DEMO.id,
            localVideoPath = videoFile.absolutePath
        ).toEntity())

        val summary = repo.exportProjectBackupJson(project.id, testRootDir).getOrThrow()
        val backupFile = File(summary.filePath)
        assertTrue(backupFile.exists())

        val importedProject = repo.importProjectBackupJson(backupFile).getOrThrow()
        assertNotEquals(project.id, importedProject.id)

        suspend fun mediaOf(projectId: String): List<File> {
            val importedShot = dao.getProjectShots(projectId).single()
            val character = dao.getCharacters(projectId).single()
            val scene = dao.getScenes(projectId).single()
            return listOf(
                importedShot.localVideoPath, importedShot.keyframeLocalPath, importedShot.localAudioPath,
                dao.getProjectEpisodes(projectId).single().exportedVideoPath,
                character.referenceImageUrl, character.voiceReferencePath, scene.localImagePath,
                dao.getProjectTakes(projectId).single().localVideoPath
            ).map(::File)
        }

        val originalMedia = mediaOf(project.id)
        val importedMedia = mediaOf(importedProject.id)
        originalMedia.zip(importedMedia).forEach { (original, imported) ->
            assertNotEquals(original.canonicalPath, imported.canonicalPath)
            assertTrue(original.readBytes().contentEquals(imported.readBytes()))
        }

        val copyToDelete = repo.importProjectBackupJson(backupFile).getOrThrow()
        val deletedCopyMedia = mediaOf(copyToDelete.id)
        repo.deleteProject(copyToDelete.id)
        assertTrue(deletedCopyMedia.none { it.exists() })
        assertTrue(originalMedia.all { it.isFile })

        repo.deleteProject(project.id)
        assertTrue(originalMedia.none { it.exists() })
        assertTrue(importedMedia.all { it.isFile })
        assertEquals(importedMedia, mediaOf(importedProject.id))

        // 旧备份仍可能与另一个项目引用同一文件。
        val secondProject = repo.createProject("第二个项目", DramaGenre.CYBER_SCI_FI, "引用同一文件", "写实", VideoProviderType.LOCAL_DEMO.id)
        val secondEp = Episode("ep_second", secondProject.id, 1, "第一章", "第二个项目")
        db.dramaDao().upsertEpisode(secondEp.toEntity())
        db.dramaDao().upsertShot(
            StoryboardShot(
                "second_shot",
                secondEp.id,
                secondProject.id,
                1,
                visualPrompt = "共享文件",
                dialogue = "",
                durationSeconds = 4,
                localVideoPath = importedMedia.first().absolutePath
            ).toEntity()
        )

        repo.deleteProject(importedProject.id)
        assertTrue("仍被其他项目引用的文件不得删除", importedMedia.first().isFile)
    }

}
