package com.huangguo.drama.ui.workbench

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.ImageHostUploader
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.LocalDemoVideoAdapter
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import com.huangguo.drama.ui.queue.withResumeBudget
import com.huangguo.drama.work.BatchGenerationWorker
import com.huangguo.drama.work.WorkerCheckpoint
import com.huangguo.drama.work.WorkerCheckpointStore
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class Wave8MainActivityBridgeTest {

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "wave8_bridge_test_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
        File(context.filesDir, "queue_checkpoints").deleteRecursively()
    }

    @After
    fun tearDown() {
        db.close()
        testRootDir.deleteRecursively()
        File(context.filesDir, "queue_checkpoints").deleteRecursively()
    }

    private fun buildRepository(): DramaRepository {
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val synthesizer = LocalDramaVideoSynthesizer()
        val registry = VideoModelAdapterRegistry(
            listOf(LocalDemoVideoAdapter(synthesizer, shotsDir))
        )
        val configStore = SecureConfigStore(context)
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
            imageHostUploader = ImageHostUploader(okHttpClient),
            keyframesDir = keyframesDir
        )
    }

    @Test
    fun loadWorkerCheckpointUiItems_readsFromQueueCheckpointsStore() {
        val store = WorkerCheckpointStore(context)
        val checkpoint = WorkerCheckpoint(
            workName = "auto_produce_project_proj_42",
            mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
            projectId = "proj_42",
            episodeIds = listOf("ep_1", "ep_2", "ep_3"),
            completedEpisodeIds = listOf("ep_1"),
            progressPercent = 33,
            lastStage = "已完成第1集",
            accumulatedCostCny = 80.0,
            failedEpisodeMessages = mapOf("ep_2" to "缺少配音", "ep_3" to "视频未就绪"),
            paused = true
        )
        val savedFile = store.save(checkpoint)
        assertTrue(savedFile.parentFile?.name == "queue_checkpoints")

        val items = loadWorkerCheckpointUiItems(context)
        assertEquals(1, items.size)
        val item = items.first()
        assertEquals("auto_produce_project_proj_42", item.workName)
        assertEquals(BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT, item.mode)
        assertEquals("proj_42", item.projectId)
        assertEquals(1, item.completedCount)
        assertEquals(3, item.totalCount)
        assertEquals(33, item.progressPercent)
        assertEquals("已完成第1集", item.lastStage)
        assertEquals(80.0, item.accumulatedCostCny, 0.0)
        assertEquals(checkpoint.failedEpisodeMessages, item.failedEpisodeMessages)
        for (invalid in listOf("79.99", "80", "NaN", "Infinity")) assertNull(item.withResumeBudget(invalid))
        assertEquals(item.copy(budgetOverride = 80.01), item.withResumeBudget("80.01"))
        assertTrue(item.paused)
    }

    @Test
    fun discardWorkerCheckpoint_removesCheckpointFromQueueCheckpointsStore() = kotlinx.coroutines.test.runTest {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val store = WorkerCheckpointStore(context)
        val workName = "assemble_ep_ep_9"
        store.save(
            WorkerCheckpoint(
                workName = workName,
                mode = BatchGenerationWorker.MODE_ASSEMBLE_EPISODE,
                episodeId = "ep_9",
                progressPercent = 50,
                lastStage = "已手动暂停并保存断点",
                paused = true
            )
        )
        assertNotNull(store.load(workName))
        assertEquals(1, loadWorkerCheckpointUiItems(context).size)

        discardWorkerCheckpoint(context, workName)

        assertNull(store.load(workName))
        assertTrue(loadWorkerCheckpointUiItems(context).isEmpty())
    }

    @Test
    fun buildStudioWave8Actions_wiresNonNoopHandlers() {
        val repo = buildRepository()
        var globalSearchOpened = false
        var rewrittenShotId: String? = null
        var routedProjectId: String? = null

        val actions = buildStudioWave8Actions(
            context = context,
            repo = repo,
            allShotsProvider = { emptyList() },
            onOpenGlobalSearch = { globalSearchOpened = true },
            onOpenSingleShotRewrite = { rewrittenShotId = it },
            onOpenProjectModelRouting = { routedProjectId = it }
        )

        assertTrue(actions.hasAnyCustomHandler())
        assertFalse(StudioWave8Actions.noop().hasAnyCustomHandler())

        actions.onOpenGlobalSearch()
        actions.onOpenSingleShotRewrite("shot_101")
        actions.onOpenProjectModelRouting("proj_202")

        assertTrue(globalSearchOpened)
        assertEquals("shot_101", rewrittenShotId)
        assertEquals("proj_202", routedProjectId)
    }
}
