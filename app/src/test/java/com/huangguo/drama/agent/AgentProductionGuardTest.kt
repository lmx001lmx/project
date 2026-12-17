package com.huangguo.drama.agent

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.cleanupOrphanedStorage
import com.huangguo.drama.data.inspectOrphanedStorage
import com.huangguo.drama.data.OperationCosts
import com.huangguo.drama.data.ProjectStyleTemplate
import com.huangguo.drama.data.ProjectTemplateManager
import com.huangguo.drama.data.createProjectFromStyleTemplate
import com.huangguo.drama.data.exportCurrentProjectAsTemplate
import com.huangguo.drama.data.toProjectDraft
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.projectLifecycleStore
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.importNovelFileCreatingProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AgentProductionGuardTest {
    @get:Rule val files = TemporaryFolder()
    private lateinit var db: DramaDatabase
    private lateinit var repo: DramaRepository
    private lateinit var executor: RepositoryNovelToolExecutor

    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java).allowMainThreadQueries().build()
        val dao = db.dramaDao()
        val config = SecureConfigStore(context)
        val client = OkHttpClient.Builder().addInterceptor { error("No remote calls expected") }.build()
        repo = DramaRepository(dao, config,
                LlmScriptGenerator(HttpAdapterSupport(client)),
            files.newFolder("exports"), roomDatabase = db)
        executor = RepositoryNovelToolExecutor(repo, AgentModelSlotStore(files.root), NovelAgentClient(client))
    }

    @After fun close() = db.close()

    @Test fun tempCleanupProtectsActiveFilesReferencesAndBackupsAcrossBothEntryPoints() = runTest {
        val project = repo.createProject("测试", DramaGenre.NOVEL_GENERAL, "", "", "")
        fun oldFile(path: String) = files.root.resolve(path).apply {
            parentFile!!.mkdirs()
            writeText("image")
            assertTrue(setLastModified(1L))
        }
        val stale = oldFile("shots/stale.tmp")
        val orphan = oldFile("exports/.tmp_orphan")
        val recent = files.root.resolve("shots/recent.tmp").apply { writeText("new") }
        val resume = oldFile("shots/script_resume/part.tmp")
        val backup = oldFile("exports/backups/copy.tmp")
        val importId = "a".repeat(32)
        oldFile("shots/portable_imports/$importId.json")
        val pending = oldFile("shots/portable_assets_$importId/pending.tmp")
        val used = oldFile("shots/used.tmp")
        val episode = Episode("ep", project.id, 1, "归途", "雨夜")
        db.dramaDao().upsertEpisode(episode.toEntity())
        db.dramaDao().upsertShot(StoryboardShot(
            "original", episode.id, project.id, 1, visualPrompt = "雨夜", dialogue = "", keyframeLocalPath = used.absolutePath
        ).toEntity())

        assertEquals(5L, repo.cleanupCompletedEpisodeTempCache(project.id).getOrThrow())
        assertFalse(stale.exists())
        assertTrue(orphan.isFile)
        assertEquals(5L, repo.cleanupOrphanedTempFiles().getOrThrow())
        assertFalse(orphan.exists())
        listOf(recent, resume, backup, pending, used).forEach { assertTrue(it.path, it.isFile) }
    }

    @Test fun cleanupOnlyDeletesConfirmedImagesThatAreStillUnreferenced() = runTest {
        val chapter = files.root.resolve("agent_comics/p/ch")
        fun oldFile(path: String) = chapter.resolve(path).apply {
            parentFile!!.mkdirs()
            writeText("image")
            assertTrue(setLastModified(1L))
        }
        val current = oldFile("media/current.png")
        val history = oldFile("media/history.png")
        val reused = oldFile("media/reused.png")
        val unused = oldFile("media/unused.png")
        val exported = oldFile("exports/page.png")
        val recent = chapter.resolve("media/recent.png").apply { writeText("new") }
        val panel = ComicPanel("panel", 0, visualPrompt = "画面", imagePath = current.absolutePath,
            historyImagePaths = listOf(history.absolutePath))
        val saved = repo.comicBookStore.saveChapter(ComicChapter("ch", "p", 1, "测试", panels = listOf(panel)))
        val preview = repo.inspectOrphanedStorage()
        assertEquals(setOf(unused.absolutePath, reused.absolutePath), preview.orphanedFilePaths.toSet())

        val added = oldFile("media/added.png")
        repo.comicBookStore.saveChapter(saved.copy(panels = listOf(panel.copy(renderedPath = reused.absolutePath))))
        val result = repo.cleanupOrphanedStorage(preview).getOrThrow()
        assertEquals(1, result.deletedFileCount)
        assertEquals(5L, result.freedBytes)
        assertFalse(unused.exists())
        listOf(current, history, reused, exported, recent, added).forEach { assertTrue(it.isFile) }
    }

    @Test fun unreadableChapterStopsCleanupBeforeAnyDeletion() = runTest {
        val chapter = files.root.resolve("agent_comics/p/ch")
        val image = chapter.resolve("media/unused.png").apply {
            parentFile!!.mkdirs()
            writeText("image")
            assertTrue(setLastModified(1L))
        }
        val preview = repo.inspectOrphanedStorage()
        assertTrue(image.absolutePath in preview.orphanedFilePaths)
        chapter.resolve("chapter.json").writeText("{")
        assertTrue(repo.cleanupOrphanedStorage(preview).isFailure)
        assertTrue(image.isFile)
    }

    @Test fun comicCanvasSurvivesCreationAndTemplateRoundTrip() = runTest {
        val templates = files.newFolder("templates")
        val genre = DramaGenre.NOVEL_GENERAL
        assertEquals("3:4", repo.createProject("默认", genre, "", "", "").aspectRatio)
        assertEquals("3:4", repo.createProject("未知", genre, "", "", "", "invalid").aspectRatio)
        for (ratio in ComicAspectRatio.entries) {
            val created = repo.createProject("原作", genre, "", "", "", ratio.name)
            assertEquals(ratio.ratio, created.aspectRatio)
            assertEquals(ratio.ratio, db.dramaDao().getProject(created.id)?.aspectRatio)
            val file = repo.exportCurrentProjectAsTemplate(created.id, ratio.name, templates, files.root)
            val template = ProjectTemplateManager.loadTemplateFromFile(file)
            val restored = repo.createProjectFromStyleTemplate("副本", template, files.root)
            assertEquals(ratio.ratio, restored.aspectRatio)
            assertEquals(ratio.ratio, db.dramaDao().getProject(restored.id)?.aspectRatio)
        }
        val legacy = ProjectStyleTemplate(templateId = "wide", name = "横版", defaultPlatformName = "landscape")
        assertEquals("16:9", repo.createProjectFromStyleTemplate("", legacy, files.root).aspectRatio)
    }

    @Test fun templateDraftOverridesArePersistedOnCreation() = runTest {
        val template = ProjectStyleTemplate(
            templateId = "ink", name = "水墨", description = "古装权谋",
            visualStyleTag = "细腻线稿", defaultPlatformName = "COMIC_STRIP"
        )
        val defaults = template.toProjectDraft()
        assertEquals(ComicAspectRatio.PORTRAIT_9_16, defaults.aspectRatio)
        assertEquals(DramaGenre.HISTORICAL_EPIC, defaults.genre)
        val draft = defaults.copy(
            genre = DramaGenre.SUSPENSE_MYSTERY, logline = "  雨夜旧案  ", aspectRatio = ComicAspectRatio.SQUARE_1_1
        )
        val created = repo.createProjectFromStyleTemplate("归途", template, files.root, draft = draft)
        assertEquals(DramaGenre.SUSPENSE_MYSTERY, created.genre)
        assertEquals("雨夜旧案", created.logline)
        assertEquals(template.visualStyleTag, created.visualStyle)
        assertEquals("1:1", db.dramaDao().getProject(created.id)?.aspectRatio)
        val mismatch = runCatching {
            repo.createProjectFromStyleTemplate("归途", template, files.root, draft = draft.copy(templateId = "other"))
        }
        assertTrue(mismatch.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun novelImportsReturnTheStoredCanvasEvenWhenTitleDoesNotChange() = runTest {
        val markdown = repo.importNovelMarkdownAsProject(
            "# 雨夜\n\n## 第一章 归途\n\n雨停了，所有人都回来了。", "雨夜", aspectRatio = "4:3"
        ).getOrThrow()
        val file = files.newFile("归途.txt").apply { writeText("第一章 归途\n雨停了，所有人都回来了。") }
        val text = importNovelFileCreatingProject(repo, file, "归途", DramaGenre.NOVEL_GENERAL, "1:1", "").getOrThrow()
        assertEquals("归途", text.title)
        for ((project, ratio) in listOf(markdown to "4:3", text to "1:1")) {
            assertEquals(ratio, project.aspectRatio)
            assertEquals(ratio, db.dramaDao().getProject(project.id)?.aspectRatio)
            assertTrue(db.dramaDao().getProjectEpisodes(project.id).isNotEmpty())
        }
    }

    @Test fun missingDialoguePreventsDispatchAndSoftDeleteBlocksStatus() = runTest {
        val project = repo.createProject("雨夜", DramaGenre.NOVEL_GENERAL, "梗概", "写实", "comic_default")
        val episode = Episode("ep", project.id, 1, "归途", "雨夜", sourceNovelText = "“等我回来。”")
        val shot = StoryboardShot("original", "ep", project.id, 1, visualPrompt = "雨夜", dialogue = "等我回来。")
        val dao = db.dramaDao()
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot.toEntity())
        val ctx = ToolExecutionContext("s", project.id, AgentApprovalPolicy(pauseAfterChapterStoryboard = true), 0.0)
        val args = """{"episode_id":"ep"}"""
        val replay = executor.execute("adapt_chapter_storyboard", args, ctx)
        assertTrue(replay.ok && replay.approvalRequest == null)
        assertEquals(listOf("original"), dao.getEpisodeShots("ep").map { it.id })
        dao.upsertShot(shot.copy(dialogue = "").toEntity())
        val blocked = executor.execute("generate_chapter_keyframes", args, ctx)
        assertFalse(blocked.ok)
        val lifecycle = repo.projectLifecycleStore(repo.primarySidecarStoreDir())
        lifecycle.softDeleteProject(project.id)
        try {
            assertFalse(executor.execute("get_project_status", "{}", ctx).ok)
        } finally {
            lifecycle.restoreProject(project.id)
        }
        assertTrue(executor.execute("get_project_status", "{}", ctx).ok)
    }

    @Test fun importVerificationRollsBackNewProjectAndAppendedRowsTogether() = runTest {
        val dao = db.dramaDao()
        val project = repo.createProject("已存在", DramaGenre.NOVEL_GENERAL, "简介", "写实", "comic_default")
        val original = Episode("original", project.id, 1, "第一章", "简介", sourceNovelText = "旧稿").toEntity()
        dao.upsertEpisode(original)
        db.openHelper.writableDatabase.execSQL("""CREATE TRIGGER corrupt_import AFTER INSERT ON episodes BEGIN
            UPDATE episodes SET sourceNovelText = '损坏' WHERE id = NEW.id; END""")
        val ctx = ToolExecutionContext("session", project.id, AgentApprovalPolicy(), 0.0)
        for (id in listOf("", project.id)) {
            val result = executor.execute("import_novel_text", """{"project_id":"$id","title":"新稿","novel_text":"雨停了，所有人都回来了。"}""", ctx)
            assertFalse(result.ok)
            assertTrue(result.summary, result.summary.contains("校验失败"))
            assertEquals(listOf(project.id), dao.observeProjects().first().map { it.id })
            assertEquals(listOf(original), dao.getProjectEpisodes(project.id))
        }
    }

    @Test fun cancelledMediaBatchSettlesOnlyCommittedCallsBeforePropagatingCancellation() = runTest {
        val paid = mutableListOf<Pair<String, Double>>()
        val ctx = ToolExecutionContext("session", "book", AgentApprovalPolicy(budgetCapCny = 20.0), 0.0,
            onOperationSettled = { id, amount -> paid.add(id to amount) })
        var operation = ""
        val failure = runCatching {
            executor.runBudgeted("book", "episode", "generate_chapter_keyframes", "关键帧", 6.0, ctx) {
                val costs = checkNotNull(kotlinx.coroutines.currentCoroutineContext()[OperationCosts])
                operation = costs.id
                costs.record(1.25)
                throw kotlinx.coroutines.CancellationException("第二镜取消")
            }
        }.exceptionOrNull()
        assertTrue(failure is kotlinx.coroutines.CancellationException)
        assertTrue(operation.isNotEmpty())
        assertEquals(listOf(operation to 1.25), paid)
    }

    @Test fun pendingReservationsAreReportedWithoutBlockingProduction() = runTest {
        val config = repo.configStore
        val original = config.getCostGovernanceConfig()
        val session = AgentSessionState("s", projectId = "book", approvalPolicy = AgentApprovalPolicy(budgetCapCny = 1.0))
        val reservation = BudgetLedgerCoordinator.reserveBudget(repo.costLedgerFile, "book", 1.0, "test") {}
        try {
            for (cap in listOf(CostGovernanceConfig(monthlyBudgetCapCny = 1.0, hardStopEnabled = true),
                CostGovernanceConfig(projectBudgetCapCny = 1.0, hardStopEnabled = true))) {
                config.saveCostGovernanceConfig(cap)
                val issues = repo.inspectAgentBudget("book", session)
                assertTrue(issues.any { it.code == "PENDING_CHARGES" })
                assertTrue(issues.none { it.code == "SESSION_CAP" || it.code == "BUDGET_BLOCKED" })
                for (estimate in listOf(5.0, Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
                    repo.assertWithinBudget("book", estimate, "test")
                }
            }
            assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).any { it.id == reservation.id })
        } finally {
            BudgetLedgerCoordinator.releaseReservation(reservation)
            config.saveCostGovernanceConfig(original)
        }
    }
}
