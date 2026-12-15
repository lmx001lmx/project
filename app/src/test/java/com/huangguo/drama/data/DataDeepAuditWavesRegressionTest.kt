package com.huangguo.drama.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaMetadataRetriever
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentSessionState
import com.huangguo.drama.agent.AgentSessionStore
import com.huangguo.drama.agent.AgentToolSpec
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.agent.NovelAgentCore
import com.huangguo.drama.agent.NovelToolExecutor
import com.huangguo.drama.agent.ToolExecutionContext
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicBibleStore
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicCharacterBibleEntry
import com.huangguo.drama.comic.ComicCharacterOutfit
import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicProductionSettings
import com.huangguo.drama.comic.ComicSceneBibleEntry
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.AcceptedVideoTaskRecord
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.remote.ChapterCheckpoint
import com.huangguo.drama.data.remote.ChapterCheckpoints
import com.huangguo.drama.data.remote.ChapterResponse
import com.huangguo.drama.data.remote.GeneratedStoryboardBundle
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.ImageHostUploader
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.LocalDemoVideoAdapter
import com.huangguo.drama.data.remote.ScriptCheckpointCommit
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.NovelChapterParser
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import com.huangguo.drama.work.BackgroundJobSpec
import com.huangguo.drama.work.BatchGenerationWorker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DataDeepAuditWavesRegressionTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = temp.newFolder("repo_root")
    }

    @After
    fun tearDown() {
        ShadowMediaMetadataRetriever.reset()
        db.close()
    }

    private fun buildRepository(): DramaRepository {
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val synthesizer = LocalDramaVideoSynthesizer()
        val registry = VideoModelAdapterRegistry(listOf(LocalDemoVideoAdapter(synthesizer, shotsDir)))
        val coordinator = VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = SecureConfigStore(context),
            adapterRegistry = registry,
            httpClient = okHttpClient,
            shotsDir = shotsDir
        )
        return DramaRepository(
            dao = db.dramaDao(),
            configStore = SecureConfigStore(context),
            adapterRegistry = registry,
            coordinator = coordinator,
            scriptGenerator = LlmScriptGenerator(httpSupport),
            synthesizer = synthesizer,
            episodeAssembler = EpisodeVideoAssembler(context),
            theaterCacheDir = theaterCacheDir,
            exportsDir = exportsDir,
            imageService = ImageGenerationService(httpSupport, keyframesDir),
            imageHostUploader = ImageHostUploader(okHttpClient),
            keyframesDir = keyframesDir,
            roomDatabase = db
        )
    }

    private fun writePng(file: File, color: Int = Color.rgb(180, 90, 45)): File {
        file.parentFile?.mkdirs()
        val bmp = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(color)
        FileOutputStream(file).use { out ->
            check(bmp.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
        bmp.recycle()
        return file
    }

    @Test
    fun durableAcceptedVideoTaskJournalPersistsRebindsAndClearsCleanly() = runTest {
        val ledger = temp.newFile("cost_ledger.jsonl")
        val record = AcceptedVideoTaskRecord(
            projectId = "proj_v",
            shotId = "shot_1",
            taskId = "remote_task_88",
            pollEndpointHint = "https://api.example/tasks/88",
            providerId = "kling",
            modelName = "kling-v2",
            inputDigest = "digest_abc"
        )
        BudgetLedgerCoordinator.recordAcceptedVideoTask(ledger, record)
        assertEquals(record, BudgetLedgerCoordinator.findAcceptedVideoTask(ledger, "proj_v", "shot_1"))
        assertNull(BudgetLedgerCoordinator.findAcceptedVideoTask(ledger, "other_proj", "shot_1"))

        // Clearing with mismatched expectedTaskId must not remove newer submission journal
        BudgetLedgerCoordinator.clearAcceptedVideoTask(ledger, "shot_1", expectedTaskId = "wrong_id")
        assertNotNull(BudgetLedgerCoordinator.findAcceptedVideoTask(ledger, "proj_v", "shot_1"))

        BudgetLedgerCoordinator.clearAcceptedVideoTask(ledger, "shot_1", expectedTaskId = "remote_task_88")
        assertNull(BudgetLedgerCoordinator.findAcceptedVideoTask(ledger, "proj_v", "shot_1"))
    }

    @Test
    fun comicBatchJobSpecPreservesAuthCapsAndRouteDigestAcrossWorkInfoTags() {
        val spec = BackgroundJobSpec(
            mode = BatchGenerationWorker.MODE_BATCH_COMIC,
            projectId = "proj_c",
            batchId = "a".repeat(32),
            maxBudgetCny = 12.0,
            comicManifestPath = "/tmp/m.json",
            comicRouteDigest = "digest_123",
            comicAuthOpCapCny = 4.5,
            comicAuthProjectCapCny = 20.0
        )
        val restored = BackgroundJobSpec.fromTags(spec.toTags())
        assertNotNull(restored)
        assertEquals(4.5, restored!!.comicAuthOpCapCny!!, 1e-9)
        assertEquals(20.0, restored.comicAuthProjectCapCny!!, 1e-9)
        assertEquals("digest_123", restored.comicRouteDigest)
    }

    @Test
    fun novelAgentRejectsSessionOrProjectMismatchBeforeMutatingState() = runTest {
        val slots = AgentModelSlotStore(temp.root)
        val client = NovelAgentClient(OkHttpClient.Builder().addInterceptor { error("offline") }.build())
        val executor = object : NovelToolExecutor {
            override fun toolSpecs() = emptyList<AgentToolSpec>()
            override suspend fun execute(toolName: String, argsJson: String, context: ToolExecutionContext) =
                error("offline")
        }
        val core = NovelAgentCore(
            slots,
            AgentSessionStore(temp.root),
            client,
            executor,
            initialSession = AgentSessionState(sessionId = "s_live", projectId = "p_live")
        )
        assertTrue(runCatching {
            core.sendUserMessage("hello", expectedSessionId = "s_other", expectedProjectId = "p_live")
        }.isFailure)
        assertTrue(runCatching {
            core.sendUserMessage("hello", expectedSessionId = "s_live", expectedProjectId = "p_other")
        }.isFailure)
        assertTrue(core.sessionState.value.messages.isEmpty())
    }

    @Test
    fun scriptCheckpointCommitDelaysDeletionUntilRoomCommitsAndClearProjectCleansBucket() = runTest {
        val budgetDir = temp.newFolder("script_budget")
        val checkpoints = ChapterCheckpoints()
        val commit = ScriptCheckpointCommit()
        val budget = ScriptRequestBudget(checkpointDir = budgetDir) { _, _, _, block -> block() }
        withContext(budget + commit) {
            checkpoints.resume("chapter", "proj_s", "ep_1", "digest_a") {
                val cp = kotlin.coroutines.coroutineContext[ChapterCheckpoint]!!
                cp.record("req_1", ChapterResponse(GeneratedStoryboardBundle(storyMemorySummary = "t1"), truncated = false))
                "done"
            }
            // Before commit completes, partitioned script_resume file remains on disk
            val resumeFiles = File(budgetDir, "script_resume").walkTopDown().filter { it.isFile && it.extension == "json" }.toList()
            assertEquals(1, resumeFiles.size)
            commit.markCommitted()
            val afterCommitFiles = File(budgetDir, "script_resume").walkTopDown().filter { it.isFile && it.extension == "json" }.toList()
            assertTrue(afterCommitFiles.isEmpty())
        }
        checkpoints.clearProject(budgetDir, "proj_s")
    }

    @Test
    fun ninthUncommittedChapterCannotEvictAnotherPaidDraftAndPurgeIsProjectScoped() = runTest {
        val root = temp.newFolder("script_partitions")
        val budget = ScriptRequestBudget(root) { _, _, _, send -> send() }
        val checkpoints = ChapterCheckpoints()
        withContext(budget + ScriptCheckpointCommit()) {
            for (project in listOf("book_a", "book_b")) {
                repeat(9) { part ->
                    checkpoints.resume("chapter", project, part.toString()) {
                        val current = checkNotNull(kotlin.coroutines.coroutineContext[ChapterCheckpoint])
                        current.record("req", ChapterResponse(GeneratedStoryboardBundle(storyMemorySummary = "$project:$part"), false))
                    }
                }
            }
        }
        fun drafts() = File(root, "script_resume").walkTopDown().filter { it.extension == "json" }.toList()
        assertEquals(18, drafts().size)
        val reopened = ChapterCheckpoints()
        reopened.clearProject(root, "book_b")
        assertEquals(9, drafts().size)
        withContext(budget) {
            reopened.resume("chapter", "book_a", "0") {
                val current = checkNotNull(kotlin.coroutines.coroutineContext[ChapterCheckpoint])
                assertEquals("book_a:0", current.responses["req"]?.bundle?.storyMemorySummary)
            }
        }
        assertEquals(8, drafts().size)
        // A response racing project deletion may neither recreate the directory nor stay in RAM.
        val late = runCatching {
            withContext(budget + ScriptCheckpointCommit()) {
                reopened.resume("chapter", "book_a", "late") {
                    val current = checkNotNull(kotlin.coroutines.coroutineContext[ChapterCheckpoint])
                    reopened.clearProject(root, "book_a")
                    current.record("req", ChapterResponse(GeneratedStoryboardBundle(storyMemorySummary = "late"), false))
                }
            }
        }
        assertTrue(late.isFailure)
        assertTrue(drafts().isEmpty())
        withContext(budget) {
            reopened.resume("chapter", "book_a", "late") {
                assertTrue(checkNotNull(kotlin.coroutines.coroutineContext[ChapterCheckpoint]).responses.isEmpty())
            }
        }
    }

    @Test
    fun assetDeletionKeepsAnotherProjectsInactiveOutfitAndAlternateSceneAngle() = runTest {
        val repo = buildRepository()
        val owner = DramaProject("owner", "原稿", DramaGenre.NOVEL_GENERAL, "雨夜")
        val other = owner.copy(id = "reader")
        repo.dao.upsertProject(owner.toEntity())
        repo.dao.upsertProject(other.toEntity())
        val portrait = writePng(File(repo.keyframesDir, "raincoat.png"))
        val angle = writePng(File(repo.keyframesDir, "alley.png"))
        val spare = writePng(File(repo.keyframesDir, "unused.png"))
        val lead = CharacterAsset("lead", owner.id, "甲", "主角", "短发", "雨衣", referenceImageUrl = portrait.path)
        val scene = SceneAsset("alley", owner.id, "巷子", "雨中", localImagePath = angle.path)
        repo.dao.upsertCharacter(lead.toEntity())
        repo.saveScene(scene)
        repo.saveScene(scene.copy(id = "unused", name = "旧景", localImagePath = spare.path))
        val outfit = ComicCharacterOutfit("rain", "雨衣", referenceImagePath = "file://${portrait.path}")
        val bible = ComicBibleStore(repo.primarySidecarStoreDir())
        bible.saveBible(ComicBibleState(other.id,
            characters = listOf(ComicCharacterBibleEntry("甲", activeOutfitId = "dry", outfits = listOf(
                ComicCharacterOutfit("dry", "常服"), outfit))),
            scenes = listOf(ComicSceneBibleEntry("巷子", alternateAnglePaths = listOf(angle.path)))))
        repo.deleteCharacter(lead.id)
        repo.deleteScene(scene.id)
        repo.deleteScene("unused")
        assertNull(repo.dao.getCharacter(lead.id))
        assertNull(repo.dao.getScene(scene.id))
        assertTrue(ComicExporter.isDecodableImage(portrait))
        assertTrue(ComicExporter.isDecodableImage(angle))
        assertFalse(spare.exists())
    }

    @Test
    fun portableZipRestoresPreferencesAloneWithoutCreatingJobsOrOverwritingTheSource() = runTest {
        val repo = buildRepository()
        val project = DramaProject("preferences", "制作模板", DramaGenre.NOVEL_GENERAL, "梗概")
        repo.dao.upsertProject(project.toEntity())
        val store = ComicBookStore(repo.primarySidecarStoreDir())
        val template = ComicProductionSettings(targetPanelCount = 12, maxBudgetCny = 19.5, draftOnly = true,
            selectedCharacterNames = emptyList(), splitUltraLongChapters = false, aspectOverride = null)
        val other = template.copy(selectedCharacterNames = null, aspectOverride = ComicPanelAspect.ULTRAWIDE_21_9)
        val originalZip = temp.newFile("preferences.zip")
        store.saveProductionSettings(project.id, template)
        repo.exportPortableProjectArchive(project.id, originalZip).getOrThrow()
        store.saveProductionSettings(project.id, other)
        val restored = repo.importPortableProjectArchive(originalZip).getOrThrow()
        assertTrue(restored.id != project.id)
        assertEquals(template, store.loadProductionSettings(restored.id))
        assertEquals(other, store.loadProductionSettings(project.id))
        assertTrue(store.archiveChapters(restored.id).isEmpty())
        assertTrue(File(repo.primarySidecarStoreDir(), "comic_batches").listFiles().isNullOrEmpty())
        val secondZip = temp.newFile("all_references.zip")
        repo.exportPortableProjectArchive(project.id, secondZip).getOrThrow()
        val second = repo.importPortableProjectArchive(secondZip).getOrThrow()
        assertEquals(other, store.loadProductionSettings(second.id))
        assertEquals(template, store.loadProductionSettings(restored.id))
    }

    @Test
    fun portableZipBackupPreservesAndValidatesComicBibleEvenWithoutChapters() {
        val srcDir = temp.newFolder("bible_backup_src")
        val dstExtractDir = temp.newFolder("bible_backup_extract")
        val installDir = temp.newFolder("bible_backup_install")
        val portrait = writePng(File(srcDir, "agent_comics/proj_old/bible_media/hero.png"))
        val bible = ComicBibleState(
            projectId = "proj_old",
            seriesSeed = 77L,
            characters = listOf(ComicCharacterBibleEntry("英雄", frontPortraitPath = portrait.path))
        )
        val project = DramaProject(
            id = "proj_old",
            title = "圣经迁移测试",
            genre = DramaGenre.XIANXIA_FANTASY,
            logline = "测试视觉圣经导入"
        )
        val zipFile = File(temp.root, "portable_bible.zip")
        ProjectBackupManager.exportPortableProjectArchive(
            project = project,
            characters = emptyList(),
            scenes = emptyList(),
            episodes = emptyList(),
            shots = emptyList(),
            outputZipFile = zipFile,
            sidecar = SidecarExportBundle(comicBible = bible)
        )

        val imported = ProjectBackupManager.importPortableProjectArchive(zipFile, dstExtractDir)
        val restoredBible = imported.sidecar.comicBible
        assertNotNull(restoredBible)
        assertEquals(imported.project.id, restoredBible!!.projectId)
        assertEquals(77L, restoredBible.seriesSeed)
        val restoredPortrait = File(restoredBible.characters.single().frontPortraitPath)
        assertTrue(ComicExporter.isDecodableImage(restoredPortrait))

        val store = ComicBookStore(installDir)
        store.installArchive(imported.project.id, imported.sidecar.comicChapters, dstExtractDir, restoredBible)
        val installedBible = ComicBibleStore(installDir).archiveBible(imported.project.id)
        assertNotNull(installedBible)
        assertTrue(ComicExporter.isDecodableImage(File(installedBible!!.characters.single().frontPortraitPath)))
    }

    @Test
    fun queueUsesProjectIdsForUnpublishedEpisodesAndReflectsRenamesAndDeletion() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()
        val source = Episode("ep_a", "project_a", 1, "初见", "")
        val other = source.copy(id = "ep_b", projectId = "project_b")
        dao.upsertEpisodes(listOf(source.toEntity(), other.toEntity()))
        assertEquals("第1集 初见", repo.queueEpisodeTitles.first()[source.id])
        dao.upsertEpisode(source.copy(title = "重逢", episodeNumber = 2).toEntity())
        val titles = repo.queueEpisodeTitles.first()
        assertEquals("第2集 重逢", titles[source.id])
        assertEquals("第1集 初见", titles[other.id])
        dao.deleteEpisode(source.id)
        assertNull(repo.queueEpisodeTitles.first()[source.id])
    }

    @Test
    fun publishEpisodeToTheaterRejectsCorruptCachedFileAndReorderEpisodesSyncsTheaterAndContinuity() = runTest {
        val repo = buildRepository()
        val dao = db.dramaDao()
        val project = repo.createProject("排序连贯剧", DramaGenre.GOD_OF_WAR, "测试", "写实", "local_demo")

        // D18: corrupt non-MP4 file must not be published or get synthetic 1000ms duration
        val corruptMp4 = File(testRootDir, "corrupt.mp4").apply { writeText("not_an_mp4_header") }
        val epBad = Episode("ep_bad", project.id, 1, "坏视频", "无配音", exportedVideoPath = corruptMp4.path, exportedAt = 100L)
        val ep2 = Episode("ep_two", project.id, 2, "第二集", "正常", exportedVideoPath = File(testRootDir, "ok2.mp4").apply {
            writeBytes(ByteArray(64).apply { "ftypisom".toByteArray().copyInto(this, 4) })
        }.path, exportedAt = 100L)
        ShadowMediaMetadataRetriever.addMetadata(ep2.exportedVideoPath, MediaMetadataRetriever.METADATA_KEY_DURATION, "4000")
        ShadowMediaMetadataRetriever.addMetadata(ep2.exportedVideoPath, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH, "720")
        ShadowMediaMetadataRetriever.addMetadata(ep2.exportedVideoPath, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT, "1280")

        dao.upsertEpisodes(listOf(epBad.toEntity(), ep2.toEntity()))
        val shotBad = StoryboardShot("s_bad", epBad.id, project.id, 1, visualPrompt = "雨夜", dialogue = "", updatedAt = 50L)
        dao.upsertShot(shotBad.toEntity())
        // Re-assembly fails because shotBad has no voiceover, confirming corrupt cached MP4 was rejected (never trusted!)
        assertTrue(repo.publishEpisodeToTheater(project.id, epBad.id).isFailure)
        assertNull(dao.getTheaterEpisode("te_user_${epBad.id}"))

        // Valid MP4 publishes cleanly and reorderEpisodes syncs Theater + Continuity indices
        corruptMp4.writeBytes(ByteArray(64).apply { "ftypisom".toByteArray().copyInto(this, 4) })
        ShadowMediaMetadataRetriever.addMetadata(corruptMp4.path, MediaMetadataRetriever.METADATA_KEY_DURATION, "3000")
        ShadowMediaMetadataRetriever.addMetadata(corruptMp4.path, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH, "720")
        ShadowMediaMetadataRetriever.addMetadata(corruptMp4.path, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT, "1280")
        assertTrue(repo.publishEpisodeToTheater(project.id, epBad.id).isSuccess)
        assertTrue(repo.publishEpisodeToTheater(project.id, ep2.id).isSuccess)

        val continuity = repo.continuityStateStore
        continuity.upsertEntriesBatch(
            listOf(
                ContinuityEntry(
                    id = "c1",
                    projectId = project.id,
                    category = ContinuityCategory.PROP,
                    subjectName = "玉佩",
                    description = "第1集出现",
                    startEpisodeIndex = 1,
                    endEpisodeIndex = 1
                )
            )
        )

        assertTrue(repo.reorderEpisodes(project.id, listOf(ep2.id, epBad.id)).isSuccess)
        assertEquals(2, dao.getEpisode(epBad.id)!!.episodeNumber)
        assertEquals(1, dao.getEpisode(ep2.id)!!.episodeNumber)
        assertEquals(2, dao.getTheaterEpisode("te_user_${epBad.id}")!!.episodeNumber)
        assertEquals(1, dao.getTheaterEpisode("te_user_${ep2.id}")!!.episodeNumber)
        val remappedEntry = continuity.listEntries(project.id).single { it.id == "c1" }
        assertEquals(2, remappedEntry.startEpisodeIndex)
        assertEquals(2, remappedEntry.endEpisodeIndex)
    }

    @Test
    fun novelChapterParserHardSplitPreservesSurrogatePairsAcrossLongParagraph() {
        val unit = "\uD83D\uDE80字" // 4-byte emoji surrogate pair + CJK char
        val giant = unit.repeat(1800) // ~5400 UTF-16 chars, zero sentence punctuation
        val book = NovelChapterParser.parsePlainText(giant)
        assertTrue(book.chapters.size >= 2)
        for (ch in book.chapters) {
            for (i in ch.content.indices) {
                val c = ch.content[i]
                if (c.isHighSurrogate()) {
                    assertTrue(i + 1 < ch.content.length && ch.content[i + 1].isLowSurrogate())
                }
                if (c.isLowSurrogate()) {
                    assertTrue(i > 0 && ch.content[i - 1].isHighSurrogate())
                }
            }
        }
    }
}
