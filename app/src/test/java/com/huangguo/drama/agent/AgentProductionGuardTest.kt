package com.huangguo.drama.agent

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.projectLifecycleStore
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
        val adapters = VideoModelAdapterRegistry(emptyList())
        val client = OkHttpClient.Builder().addInterceptor { error("No remote calls expected") }.build()
        repo = DramaRepository(dao, config, adapters,
            VideoGenerationCoordinator(dao, config, adapters, client, files.newFolder("shots")),
            LlmScriptGenerator(HttpAdapterSupport(client)), LocalDramaVideoSynthesizer(), EpisodeVideoAssembler(context),
            files.newFolder("theater"), files.newFolder("exports"), roomDatabase = db)
        executor = RepositoryNovelToolExecutor(repo, AgentModelSlotStore(files.root), NovelAgentClient(client))
    }

    @After fun close() = db.close()

    @Test fun approvalReplayPreservesShotIdsAndRevisionOrMissingDialoguePreventsDispatch() = runTest {
        val project = repo.createProject("雨夜", DramaGenre.NOVEL_GENERAL, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val episode = Episode("ep", project.id, 1, "归途", "雨夜", sourceNovelText = "“等我回来。”")
        val shot = StoryboardShot("original", "ep", project.id, 1, visualPrompt = "雨夜", dialogue = "等我回来。")
        val dao = db.dramaDao()
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot.toEntity())
        val ctx = ToolExecutionContext("s", project.id, AgentApprovalPolicy(pauseAfterChapterStoryboard = true), 0.0)
        val args = """{"episode_id":"ep"}"""
        val first = executor.execute("adapt_chapter_storyboard", args, ctx)
        val review = requireNotNull(first.approvalRequest?.storyboard) { first.summary }
        val granted = ctx.copy(approvedStoryboards = mapOf("ep" to review.version()))
        val replay = executor.execute("adapt_chapter_storyboard", args, granted)
        assertTrue(replay.ok && replay.approvalRequest == null)
        assertEquals(listOf("original"), dao.getEpisodeShots("ep").map { it.id })
        dao.upsertShot(shot.copy(visualPrompt = "清晨").toEntity())
        val revised = executor.execute("generate_chapter_videos", args, granted)
        assertNotEquals(review.version(), requireNotNull(revised.approvalRequest?.storyboard).version())
        dao.upsertShot(shot.copy(dialogue = "").toEntity())
        val blocked = executor.execute("generate_chapter_keyframes", args, granted)
        assertFalse(blocked.ok)
        assertTrue(blocked.summary.contains("对白"))
        val lifecycle = repo.projectLifecycleStore(repo.primarySidecarStoreDir())
        lifecycle.softDeleteProject(project.id)
        try {
            assertFalse(executor.execute("get_project_status", "{}", ctx).ok)
        } finally {
            lifecycle.restoreProject(project.id)
        }
        assertTrue(executor.execute("get_project_status", "{}", ctx).ok)
    }

    @Test fun pendingReservationCountsTowardsBothHardCapsAndSessionApprovalWithoutBeingConsumed() = runTest {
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
                assertTrue(issues.any { it.code == "SESSION_CAP" })
                assertTrue(issues.any { it.code == "BUDGET_BLOCKED" && it.message.contains("本地") })
            }
            assertTrue(BudgetLedgerCoordinator.pendingReservations(repo.costLedgerFile).any { it.id == reservation.id })
        } finally {
            BudgetLedgerCoordinator.releaseReservation(reservation)
            config.saveCostGovernanceConfig(original)
        }
    }
}
